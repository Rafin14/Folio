package dev.folio.scanner.data

import android.content.Context
import androidx.room.withTransaction
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.folio.scanner.processing.*
import android.graphics.Bitmap
import java.io.InputStream

fun validatedTitle(value: String): String = value.trim().also {
    require(it.isNotEmpty()) { "Enter a name." }
    require(it.length <= 120) { "Use a name with 120 characters or fewer." }
}

@Singleton
class DocumentRepository @Inject constructor(
    private val database: FolioDatabase,
    @ApplicationContext private val context: Context,
    private val pipeline: ImagePipeline = ImagePipeline(context)
) {
    val dao = database.documents()
    val documents = dao.observeDocuments()
    val trash = dao.observeTrash()
    val pageTrash = dao.observePageTrash()
    val folders = dao.observeFolders()
    // ponytail: one mutation lock; split by document only if measured throughput needs it.
    private val mutation = Mutex()
    private val activePdfImports=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    suspend fun snapshotOcr(id:String,target:File):Page=withContext(Dispatchers.IO) {
        val (page,input)=mutation.withLock {
            val p=requireNotNull(dao.page(id)); require(p.trashedAt==null); activeDocument(p.documentId)
            val file=File(p.originalImageUri).canonicalFile
            require(file.toPath().startsWith(directory(p.documentId).canonicalFile.toPath()))
            p to file.inputStream()
        }
        input.use { source -> target.outputStream().use { out -> source.copyTo(out,65536) } }; page
    }
    private suspend fun queueOcr(id:String) {
        if(!dev.folio.scanner.ocr.OcrWork.enabled(context)) return
        try { dao.page(id)?.let { page -> dao.save(OcrResult(id,"",System.currentTimeMillis(),status="queued")); dev.folio.scanner.ocr.OcrWork.enqueue(context,page,true) } }
        catch(_:Exception) { android.util.Log.w("FolioOCR","Could not enqueue optional OCR") }
    }
    suspend fun librarySnapshot(): LibrarySnapshot = database.withTransaction {
        val pages=dao.allPages()
        val pageIds = pages.mapTo(hashSetOf()) { it.id }
        LibrarySnapshot(dao.allFolders(), dao.allDocuments(), pages, dao.allOcr().filter { it.pageId in pageIds })
    }
    /** Open at most two immutable assets under the lock; copy outside it. Open descriptors survive unlink. */
    suspend fun pinBackup(target: File): Pair<LibrarySnapshot, LibrarySnapshot> = withContext(Dispatchers.IO) {
            val snapshot=mutation.withLock { librarySnapshot() }; target.mkdirs()
            var stagedBytes=0L
            val pinned=snapshot.pages.map { page ->
                fun open(path: String): java.io.FileInputStream {
                    val source=File(path).canonicalFile
                    require(source.toPath().startsWith(directory(page.documentId).canonicalFile.toPath()) && source.isFile) { "Missing local page asset." }
                    return source.inputStream()
                }
                val inputs=mutation.withLock {
                    if(dao.page(page.id)!=page) throw java.io.IOException("Library changed while preparing backup. Retry to capture the latest pages.")
                    val original=open(page.originalImageUri)
                    try { original to open(page.processedImageUri) } catch(e:Exception) { original.close(); throw e }
                }
                suspend fun pin(input:java.io.InputStream,suffix:String):String {
                    val destination=File(target,"${page.id}-$suffix")
                    input.use { source -> destination.outputStream().use { out ->
                        val buffer=ByteArray(65536); var total=0L
                        while(true) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); val n=source.read(buffer); if(n<0) break
                            total+=n; stagedBytes+=n
                            require(total<=dev.folio.scanner.backup.BackupManifest.MAX_ASSET_BYTES) { "Page asset exceeds 100 MB." }
                            require(stagedBytes<=10L*1024*1024*1024) { "Expanded page data exceeds the 10 GB backup limit." }; out.write(buffer,0,n) }
                    } }
                    return destination.path
                }
                try { page.copy(originalImageUri=pin(inputs.first,"original"),processedImageUri=pin(inputs.second,"processed"),thumbnailUri="") }
                finally { inputs.first.close(); inputs.second.close() }
            }
            snapshot.documents.filter { it.pdfHash.isNotEmpty() && it.pdfRevision>0 }.distinctBy { it.pdfHash }.forEach { doc ->
                val source=mutation.withLock {
                    require(dao.document(doc.id)?.pdfHash==doc.pdfHash) { "PDF changed while preparing backup. Retry." }
                    File(directory(doc.id),"pdf/${doc.pdfHash}.pdf").inputStream()
                }
                source.use { input -> File(target,doc.pdfHash).outputStream().use { out ->
                    val buffer=ByteArray(65536); var total=0L
                    while(true) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); val n=input.read(buffer); if(n<0) break
                        total+=n; stagedBytes+=n
                        require(total<=dev.folio.scanner.backup.BackupManifest.MAX_ASSET_BYTES && stagedBytes<=10L*1024*1024*1024) { "PDF data exceeds the backup size limit." }
                        out.write(buffer,0,n)
                    }
                } }
            }
            snapshot to snapshot.copy(pages=pinned,documents=snapshot.documents.map { if(it.pdfRevision==0L) it.copy(pdfHash="") else it })
    }
    /** Check before transferring files, then again under the publication lock. A committed
     * operation may resume to finish its Drive receipts without importing its own pages twice. */
    internal suspend fun preflightRestore(incoming: List<Document>, operation: String) {
        if (dao.backupRecord("restore:$operation")?.state == "complete") return
        val names = java.util.TreeSet(String.CASE_INSENSITIVE_ORDER)
        dao.allDocuments().filter { it.trashedAt == null && !it.deleting }.forEach { names.add(it.title.trim()) }
        val conflicts = incoming.filter { it.trashedAt == null && !names.add(it.title.trim()) }
        require(conflicts.isEmpty()) {
            val examples = conflicts.take(3).joinToString { "“${it.title}”" }
            val more = if (conflicts.size > 3) " and ${conflicts.size - 3} more" else ""
            "Document names already in use: $examples$more. Rename the existing document before restoring this backup."
        }
    }

    /** All assets and thumbnails must be validated before this bounded, atomic publication. */
    suspend fun mergeBackup(manifest: dev.folio.scanner.backup.BackupManifest, stage: File, operation: String,
                            remote: Boolean = true): Int = mutation.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            manifest.validate(remote); dev.folio.scanner.backup.BackupManifest.uuid(operation)
            val receipt="restore:$operation"
            dao.backupRecord(receipt)?.let { return@withContext it.bytes.toInt() }
            val journal=android.util.AtomicFile(File(stage,"merge.json"))
            val plan=if(journal.baseFile.exists() || File(stage,"merge.json.bak").exists()) org.json.JSONObject(String(journal.readFully())) else {
                val docs=org.json.JSONObject(); val pages=org.json.JSONObject(); val folders=org.json.JSONObject()
                fun alternate(id:String)=UUID.nameUUIDFromBytes("$operation/$id".toByteArray()).toString()
                manifest.documents.forEach { docs.put(it.id,if(dao.document(it.id)==null) it.id else alternate(it.id)) }
                manifest.pages.forEach { pages.put(it.page.id,if(dao.page(it.page.id)==null) it.page.id else alternate(it.page.id)) }
                manifest.folders.forEach { folder -> folders.put(folder.id,if(dao.folder(folder.id)?.let { it.name!=folder.name } == true) alternate(folder.id) else folder.id) }
                org.json.JSONObject().put("documents",docs).put("pages",pages).put("folders",folders).also { json ->
                    val out=journal.startWrite(); try { out.write(json.toString().toByteArray()); journal.finishWrite(out) } catch(e:Exception) { journal.failWrite(out); throw e }
                }
            }
            fun mapped(type:String,id:String)=plan.getJSONObject(type).getString(id).also { dev.folio.scanner.backup.BackupManifest.uuid(it) }
            preflightRestore(manifest.documents, operation)
            val documents=manifest.documents.map { doc ->
                val id=mapped("documents",doc.id)
                require(dao.document(id)==null) { "Restore destination changed. Retry with a new restore operation." }
                val dir=directory(id)
                if(dir.exists()) require(File(dir,"restore-owner").readText()==operation) { "Restore destination already contains local files." }
                else {
                    val ready=File(stage,"documents/${doc.id}")
                    require(File(ready,"restore-owner").readText()==operation) { "Restore files were not prepared." }
                    dir.parentFile!!.mkdirs(); check(ready.renameTo(dir)) { "Could not publish restored document files." }
                }
                doc.copy(id=id,folderId=doc.folderId?.let { mapped("folders",it) })
            }
            val pages=manifest.pages.map { entry ->
                val p=entry.page; val id=mapped("pages",p.id); val doc=mapped("documents",p.documentId)
                require(dao.page(id)==null) { "Restore page identifier conflicts with local data." }
                fun asset(name:String):String {
                    val target=File(directory(doc),name)
                    require(target.isFile) { "Prepared restore asset is missing." }
                    return target.path
                }
                val original=asset("originals/${p.id}.source")
                p.copy(id=id,documentId=doc,originalImageUri=original,
                    processedImageUri=if(entry.original==entry.processed) original else asset("processed/${p.id}.source"),thumbnailUri=asset("thumbnails/${p.id}.jpg"))
            }
            val pagesById = pages.associateBy { it.id }
            database.withTransaction {
                manifest.folders.forEach { folder -> val id=mapped("folders",folder.id); val existing=dao.folder(id)
                    require(existing==null || existing.name==folder.name) { "Restore folder conflicts with local data." }; if(existing==null) dao.save(folder.copy(id=id)) }
                documents.forEach { dao.save(it) }; pages.forEach { dao.save(it) }
                manifest.ocr.forEach { r -> val p=pagesById.getValue(mapped("pages",r.pageId))
                    dao.save(r.copy(pageId=p.id,status=if(dev.folio.scanner.ocr.validOcr(r,p)) "complete" else "outdated")) }
                dao.save(BackupRecord(receipt,manifest.id,"",documents.size.toLong(),System.currentTimeMillis(),"complete"))
            }
            documents.size
        }
    }
    internal suspend fun cleanLocalBackupStage(stage: File) = mutation.withLock {
        withContext(Dispatchers.IO + NonCancellable) {
            val operation = stage.name
            dev.folio.scanner.backup.BackupManifest.uuid(operation)
            val journal = android.util.AtomicFile(File(stage, "merge.json"))
            if (journal.baseFile.exists() || File(stage, "merge.json.bak").exists()) {
                val mapped = org.json.JSONObject(String(journal.readFully())).getJSONObject("documents")
                for (key in mapped.keys()) {
                    val id = mapped.getString(key)
                    val published = directory(id)
                    if (dao.document(id) == null && File(published, "restore-owner").takeIf { it.isFile }?.readText() == operation)
                        check(published.deleteRecursively()) { "Could not recover an interrupted backup import." }
                }
            }
            check(stage.deleteRecursively()) { "Could not clean local backup staging." }
        }
    }
    fun directory(id: String): File {
        require(UUID.fromString(id).toString() == id) { "Invalid document identifier." }
        return File(context.filesDir, "documents/$id")
    }
    /** Prepare immutable PDF and derived pages before publishing anything into the library. */
    suspend fun importPdf(source: File, title: String, engine: dev.folio.scanner.pdf.PdfEngine,
                          overwrite: String? = null, expectedHash: String? = null, expectedModifiedAt:Long?=null, newDocumentId:String?=null,
                          progress: (Int,Int)->Unit = { _,_ -> }): String = withContext(Dispatchers.IO) {
        val id=overwrite ?: newDocumentId ?: UUID.randomUUID().toString()
        require(UUID.fromString(id).toString()==id)
        val operation=UUID.randomUUID().toString()
        activePdfImports.add(operation)
        val stage=File(context.filesDir,"pdf-import/$operation").apply { mkdirs() }
        try {
            require(source.length() in 1..dev.folio.scanner.backup.BackupManifest.MAX_ASSET_BYTES) { "Managed PDFs must be smaller than 100 MB." }
            val hash=dev.folio.scanner.backup.hashFile(source)
            val count=engine.count(source)
            val native=File(stage,"pdf/$hash.pdf").apply { parentFile!!.mkdirs() }
            source.inputStream().use { input -> native.outputStream().use { input.copyTo(it,65536) } }
            check(dev.folio.scanner.backup.hashFile(native)==hash)
            val pages=(1..count).map { number ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive(); progress(number-1,count)
                val pageId=UUID.randomUUID().toString()
                val bitmap=engine.render(native,number,stage,edge=3000)
                try {
                    val image=File(stage,"originals/$pageId.png").apply { parentFile!!.mkdirs() }
                    image.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
                    val thumb=File(stage,"thumbnails/$pageId.jpg").apply { parentFile!!.mkdirs() }
                    writeThumbnail(bitmap,thumb)
                    engine.read(native).use { pdf ->
                        val size=pdf.getPage(number).pageSizeWithRotation
                        Page(pageId,id,number-1,image.path,image.path,thumb.path,bitmap.width,bitmap.height,
                            crop=encodeCorners(Geometry.full),pageSize="Custom",pageWidthMm=size.width*25.4/72,pageHeightMm=size.height*25.4/72)
                    }
                } finally { bitmap.recycle() }
            }
            mutation.withLock {
                if(newDocumentId!=null && dao.document(id)!=null) return@withLock
                val previous=overwrite?.let { activeDocument(it) }
                require(previous==null || previous.importedPdf && previous.pdfHash==expectedHash && (expectedModifiedAt==null || previous.modifiedAt==expectedModifiedAt)) { "The stored PDF changed. Reopen it before overwriting." }
                val name=uniqueTitle(title,overwrite)
                val destination=directory(id).apply { mkdirs() }
                val published=mutableListOf<File>()
                try {
                    val moves=stage.walkTopDown().filter {it.isFile}.map {file ->File(destination,file.relativeTo(stage).path)}.filter {!it.exists()}.toList()
                    dev.folio.scanner.backup.FolioBackupRepository.atomicWrite(File(stage,"publication.json"),org.json.JSONObject().put("document",id).put("files",org.json.JSONArray(moves.map {it.path})).toString().toByteArray())
                    stage.walkTopDown().filter { it.isFile }.forEach { file ->
                        if(file.name=="publication.json") return@forEach
                        val target=File(destination,file.relativeTo(stage).path).apply { parentFile!!.mkdirs() }
                        if(!target.exists()) { check(file.renameTo(target)); published+=target }
                    }
                    val now=System.currentTimeMillis()
                    val document=previous?.copy(title=name,pageCount=count,modifiedAt=now,pdfHash=hash,pdfRevision=now,importedPdf=true)
                        ?: Document(id,name,now,now,pageCount=count,pdfHash=hash,pdfRevision=now,importedPdf=true)
                    database.withTransaction {
                        if(previous!=null) {
                            dao.storedPages(id).forEach {page ->
                                val paths=org.json.JSONArray(listOf(page.originalImageUri,page.processedImageUri,page.thumbnailUri).distinct())
                                dao.save(BackupRecord("local:delete:page:${page.id}:$id","",page.id,0,now,"local-page-cleanup",paths.toString()))
                                dao.deletePage(page.id)
                            }
                            dao.pdfs(id).forEach { dao.deletePdf(it.id) }
                        }
                        dao.save(document)
                        pages.forEach { p ->
                            fun path(value:String)=File(destination,File(value).relativeTo(stage).path).path
                            dao.save(p.copy(originalImageUri=path(p.originalImageUri),processedImageUri=path(p.processedImageUri),thumbnailUri=path(p.thumbnailUri)))
                        }
                    }
                    withContext(kotlinx.coroutines.NonCancellable) {cleanDeletedPages()}
                } catch(t:Throwable) {
                    withContext(kotlinx.coroutines.NonCancellable) {
                        val committed=dao.document(id)
                        val referenced=dao.storedPages(id).flatMap { listOf(it.originalImageUri,it.processedImageUri,it.thumbnailUri) }.toSet()
                        published.filter { it.path !in referenced && it.name!="${committed?.pdfHash}.pdf" }.forEach { it.delete() }
                    }
                    throw t
                }
            }
            progress(count,count); id
        } finally { stage.deleteRecursively();activePdfImports.remove(operation) }
    }

    suspend fun snapshotPdf(id:String,target:File,engine:dev.folio.scanner.pdf.PdfEngine): Document = withContext(Dispatchers.IO) {
        val doc=mutation.withLock { activeDocument(id).also { require(it.importedPdf) { "Choose an imported PDF." } } }
        if(doc.pdfRevision>0) {
            val input=mutation.withLock {
                require(dao.document(id)==doc) { "Document changed. Retry." }
                File(directory(id),"pdf/${doc.pdfHash}.pdf").inputStream()
            }
            input.use { source -> target.outputStream().use { source.copyTo(it,65536) } }
            check(dev.folio.scanner.backup.hashFile(target)==doc.pdfHash)
        } else {
            val images=File(target.parentFile,"pdf-pages-${UUID.randomUUID()}")
            try {
                val layouts=mutableListOf<PageLayout>()
                engine.generate(snapshotImages(id,images,layouts=layouts),target,doc.title,layouts=layouts)
            } finally { images.deleteRecursively() }
        }
        doc
    }
    suspend fun create(title: String, folderId: String? = null): String = mutation.withLock {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        dao.save(Document(id, uniqueTitle(title), now, now, folderId))
        id
    }
    suspend fun rename(id: String, title: String) = mutation.withLock {
        dao.save(activeDocument(id).copy(title = uniqueTitle(title, id)))
    }
    private suspend fun uniqueTitle(title: String, except: String? = null): String = validatedTitle(title).also {
        val conflict=documentNameConflict(it, dao.allDocuments(), except)
        require(conflict == null) { conflict.orEmpty() }
    }
    private suspend fun activeDocument(id: String): Document = requireNotNull(dao.document(id)) { "Document no longer exists." }.also {
        require(!it.deleting && it.trashedAt == null) { "Restore this document from Recycle Bin first." }
    }
    suspend fun renamePage(id: String, name: String) = mutation.withLock {
        val page = requireNotNull(dao.page(id)); require(page.trashedAt==null); val doc = activeDocument(page.documentId)
        database.withTransaction {
            dao.save(page.copy(pageName = pageName(name)))
            dao.save(doc.copy(pdfRevision=0, modifiedAt = System.currentTimeMillis()))
        }
    }
    suspend fun favorite(id: String) = update(id) { it.copy(favorite = !it.favorite) }
    suspend fun move(id: String, folder: String?) = update(id) { it.copy(folderId = folder) }
    private suspend fun update(id: String, change: (Document) -> Document) = mutation.withLock {
        val doc = activeDocument(id)
        dao.save(change(doc).copy(modifiedAt = System.currentTimeMillis()))
    }
    suspend fun createFolder(name: String) = mutation.withLock {
        dao.save(Folder(UUID.randomUUID().toString(), validatedTitle(name)))
    }
    suspend fun renameFolder(folder: Folder, name: String) = mutation.withLock { dao.save(folder.copy(name = validatedTitle(name))) }
    suspend fun deleteFolder(id: String) = mutation.withLock { dao.deleteFolder(id) }
    suspend fun delete(id: String) = mutation.withLock {
        val doc = activeDocument(id)
        dao.save(doc.copy(trashedAt = System.currentTimeMillis()))
        withContext(Dispatchers.IO) { androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("pdf-$id").result.get() }
        androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("ocr-$id")
    }
    suspend fun restore(ids: Set<String>, names: Map<String,String> = emptyMap()) = mutation.withLock {
        require(ids.isNotEmpty())
        database.withTransaction {
            val active = dao.allDocuments().filter { it.trashedAt == null }.toMutableList()
            ids.forEach { id -> dao.document(id)?.let { doc ->
                val title=validatedTitle(names[id] ?: doc.title)
                require(documentNameConflict(title, active, id) == null) { documentNameConflict(title, active, id).orEmpty() }
                active += doc.copy(title=title,trashedAt = null)
            } }
            ids.forEach { id ->
                val doc = requireNotNull(dao.document(id))
                require(doc.trashedAt != null && !doc.deleting)
                val folder = doc.folderId?.takeIf { dao.folder(it) != null }
                dao.save(doc.copy(title=validatedTitle(names[id] ?: doc.title),trashedAt = null, folderId = folder))
            }
        }
    }
    /** Caller must obtain explicit confirmation; only already-trashed documents qualify. */
    suspend fun permanentlyDelete(ids: Set<String>, expiredBefore: Long? = null) = mutation.withLock {
        require(ids.isNotEmpty())
        val targets=database.withTransaction {
            val records=ids.mapNotNull { dao.document(it) }.filter { expiredBefore == null || trashExpired(it.trashedAt, expiredBefore) }
            records.forEach { doc ->
                require(doc.trashedAt != null) { "Only Recycle Bin documents can be permanently deleted." }
                dao.save(BackupRecord("local:delete:${doc.id}","",doc.id,0,System.currentTimeMillis(),"local-deleted"))
                dao.documentBackups(doc.id).forEach { record ->
                    queueDriveDeletion(dao,record.key.substringBefore(":association:").substringBefore(":document:"),doc.id,record.remoteId)
                }
                dao.save(doc.copy(deleting = true))
            }
            records.map { it.id }
        }
        withContext(Dispatchers.IO) { targets.forEach { id -> androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("pdf-$id").result.get(); purge(id) } }
    }
    suspend fun recoverDeletes() = mutation.withLock { dao.pendingDeletes().forEach { purge(it.id) }; cleanDeletedPages() }
    suspend fun cleanExpiredTrash(now: Long = System.currentTimeMillis()) {
        val ids = dao.allDocuments().filter { trashExpired(it.trashedAt, now) }.map { it.id }.toSet()
        if (ids.isNotEmpty()) permanentlyDelete(ids, now)
        val expired=dao.trashedPages().filter { trashExpired(it.trashedAt,now) && dao.document(it.documentId)?.trashedAt==null }.map { it.id }.toSet()
        if(expired.isNotEmpty()) permanentlyDeletePages(expired)
        recoverDeletes()
    }
    // Keep granted image URIs readable for a day; prune expired exports on launch/new share.
    suspend fun cleanShareCache(now: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        File(context.cacheDir,"shared-images").listFiles()?.filter { now-it.lastModified()>86_400_000L }?.forEach { check(it.deleteRecursively()) { "Could not clean expired exports." } }
    }
    suspend fun thumbnail(page: Page): String = mutation.withLock {
        withContext(Dispatchers.IO) {
            val current=dao.page(page.id) ?: return@withContext page.thumbnailUri
            val file=File(current.thumbnailUri)
            val bounds=android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds=true }
            android.graphics.BitmapFactory.decodeFile(file.path,bounds)
            if(maxOf(bounds.outWidth,bounds.outHeight)<minOf(768,maxOf(current.width,current.height))) {
                val source=pipeline.decode(File(current.processedImageUri),1536)
                val scale=minOf(1f,768f/maxOf(source.width,source.height))
                val image=Bitmap.createScaledBitmap(source,(source.width*scale).toInt().coerceAtLeast(1),(source.height*scale).toInt().coerceAtLeast(1),true)
                if(image!==source) source.recycle()
                val atomic=android.util.AtomicFile(file); val stream=atomic.startWrite()
                try { check(image.compress(Bitmap.CompressFormat.JPEG,95,stream)); atomic.finishWrite(stream) }
                catch(failure: Exception) { atomic.failWrite(stream); throw failure }
                finally { image.recycle() }
            }
            file.path
        }
    }
    suspend fun recoverCaptures() = withContext(Dispatchers.IO) {
        File(context.filesDir, "local-backup").listFiles().orEmpty().filter {
            it.isDirectory && !dev.folio.scanner.backup.LocalBackupArchive.isActive(it.name)
        }.forEach {
            cleanLocalBackupStage(it)
        }
        mutation.withLock {
            File(context.filesDir,"pdf-import").listFiles().orEmpty().filter {it.name !in activePdfImports}.forEach {stage ->
                val journal=File(stage,"publication.json")
                if(journal.isFile) {
                    val j=org.json.JSONObject(journal.readText());val id=j.getString("document");val root=directory(id).canonicalFile
                    val referenced=dao.storedPages(id).flatMap {listOf(it.originalImageUri,it.processedImageUri,it.thumbnailUri)}.map {File(it).canonicalPath}.toSet()
                    val native=dao.document(id)?.pdfHash?.takeIf {it.isNotBlank()}?.let {File(root,"pdf/$it.pdf").canonicalPath}
                    val files=j.getJSONArray("files")
                    repeat(files.length()) {i ->val file=File(files.getString(i)).canonicalFile
                        require(file.toPath().startsWith(root.toPath())) {"Invalid interrupted PDF import."}
                        if(file.path !in referenced && file.path!=native) check(!file.exists() || file.delete()) {"Could not recover interrupted PDF import."}
                    }
                }
                stage.deleteRecursively()
            }
        }
        val pending = File(context.filesDir, "pending-captures")
        pending.listFiles()?.filter { it.extension == "jpg" }?.forEach { file ->
            val id = file.name.substringBefore('_')
            val document = dao.document(id)
            if (document?.deleting == false && document.trashedAt == null) {
                val pageId = file.nameWithoutExtension.substringAfter('_')
                file.inputStream().use { stageScan(id, it, pageId) }
            }
            // A trashed document's pending capture is retained until restore or purge.
            if (document?.trashedAt == null) check(file.delete()) { "Could not clean an interrupted capture." }
        }
        pending.listFiles()?.filter { it.extension == "writing" }?.forEach { check(it.delete()) { "Could not clean incomplete camera output." } }
        File(context.filesDir, "scan-drafts").listFiles()?.filter { !File(it, "draft.json").exists() && !File(it,"draft.json.bak").exists() }?.forEach { it.deleteRecursively() }
    }
    private fun draftDirectory(id: String): File {
        require(UUID.fromString(id).toString() == id)
        return File(context.filesDir, "scan-drafts/$id")
    }
    private fun saveDraft(draft: ScanDraft) {
        val json = org.json.JSONObject().put("id", draft.id).put("document", draft.documentId).put("crop", draft.crop)
            .put("replacement", draft.replacement ?: "").put("detected", draft.detected)
        val atomic = android.util.AtomicFile(File(draftDirectory(draft.id), "draft.json")); val stream = atomic.startWrite()
        try { stream.write(json.toString().toByteArray()); atomic.finishWrite(stream) } catch (failure: Exception) { atomic.failWrite(stream); throw failure }
    }
    suspend fun draft(id: String): ScanDraft = withContext(Dispatchers.IO) {
        val dir = draftDirectory(id)
        val json = org.json.JSONObject(String(android.util.AtomicFile(File(dir, "draft.json")).readFully()))
        ScanDraft(id, json.getString("document"), File(dir, "original.source").path, json.getString("crop"), json.optString("replacement").takeIf { it.isNotEmpty() }, json.optBoolean("detected"))
    }
    suspend fun drafts(document: String): List<ScanDraft> = withContext(Dispatchers.IO) {
        File(context.filesDir, "scan-drafts").listFiles().orEmpty().mapNotNull { runCatching { draft(it.name) }.getOrNull() }.filter { it.documentId == document }
    }
    suspend fun stageScan(document: String, input: InputStream, id: String = UUID.randomUUID().toString(), replacement: String? = null): String = mutation.withLock {
        withContext(Dispatchers.IO) {
            activeDocument(document)
            replacement?.let { require(dao.page(it)?.documentId == document) }
            val dir = draftDirectory(id).apply { mkdirs() }
            if (File(dir, "draft.json").exists()) return@withContext id
            val source = File(dir, "original.source"); val writing = File(dir, "original.writing")
            try {
                writing.outputStream().use { out ->
                    val buffer = ByteArray(65536); var total = 0L
                    while (true) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); val count = input.read(buffer); if (count < 0) break
                        total += count; require(total <= 100L * 1024 * 1024) { "Choose an image smaller than 100 MB." }; out.write(buffer, 0, count) }
                }
                check(writing.renameTo(source)) { "Could not retain capture." }
                val initial = ScanDraft(id, document, source.path, encodeCorners(Geometry.full), replacement)
                saveDraft(initial)
                val image = pipeline.decode(source, 1600)
                val corners = try { pipeline.detect(image) } finally { image.recycle() }
                saveDraft(initial.copy(crop = encodeCorners(corners ?: Geometry.full), detected = corners != null))
                id
            } catch (error: Exception) {
                if (!File(dir, "draft.json").exists()) withContext(NonCancellable) { dir.deleteRecursively() }
                throw error
            }
        }
    }
    suspend fun cropDraft(id: String, corners: List<Corner>, detected: Boolean = false) = mutation.withLock {
        withContext(Dispatchers.IO) { val scan=draft(id); activeDocument(scan.documentId); require(Geometry.valid(corners)); saveDraft(scan.copy(crop = encodeCorners(corners), detected = detected)) }
    }
    suspend fun discardDraft(id: String) {
        val draft = draft(id)
        dao.page(id)?.let { deletePages(draft.documentId, setOf(id)); permanentlyDeletePages(setOf(id)) }
        mutation.withLock { withContext(Dispatchers.IO) { check(draftDirectory(id).deleteRecursively()) { "Could not remove unfinished scan." } } }
    }
    suspend fun acceptDraft(id: String, enhancement: Enhancement, rotation: Int, layout: PageLayout? = null): String = withContext(NonCancellable) {
        val draft = draft(id)
        val paper = layout ?: draft.replacement?.let { dao.page(it)?.layout() }
        val existing = mutation.withLock {
            withContext(Dispatchers.IO) {
                val page = dao.page(id)
                if (page == null) publishScan(draft, enhancement, rotation, paper ?: PageLayout())
                else require(page.documentId == draft.documentId)
                page != null
            }
        }
        // Recover an interrupted acceptance, including drafts created with the old two-step importer.
        if (existing) edit(id, decodeCorners(draft.crop), enhancement, rotation, enqueueOcr=false, layout=paper)
        draft.replacement?.takeIf { dao.page(it) != null }?.let { replacePage(it, id, inheritSize=false) }
        withContext(Dispatchers.IO) { check(draftDirectory(id).deleteRecursively()) { "Scan saved; temporary cleanup failed." } }
        queueOcr(id)
        id
    }
    /** Called under mutation. The durable draft remains the recovery copy until publication succeeds. */
    private suspend fun publishScan(draft: ScanDraft, enhancement: Enhancement, rotation: Int, paper: PageLayout) {
        val doc = activeDocument(draft.documentId)
        val original = File(directory(doc.id), "originals/${draft.id}.source")
        val files = mutableListOf(original)
        try {
            File(draft.original).copyTo(original, overwrite = true)
            val page = Page(draft.id, doc.id, dao.pages(doc.id).size, original.path, original.path,
                original.path, 0, 0, crop = draft.crop, originalPosition = dao.nextOriginalPosition(doc.id))
            val rendered = renderPageEdit(page, paper, enhancement = enhancement, rotation = rotation)
            files += File(rendered.processedImageUri)
            files += File(rendered.thumbnailUri)
            database.withTransaction {
                dao.save(rendered)
                dao.save(doc.copy(pdfRevision = 0, pageCount = rendered.position + 1, modifiedAt = System.currentTimeMillis()))
            }
        } catch (failure: Throwable) {
            discardUnreferenced(doc.id, files)
            throw failure
        }
    }

    private suspend fun purge(id: String) = withContext(Dispatchers.IO) {
        androidx.work.WorkManager.getInstance(context).cancelAllWorkByTag("ocr-$id").result.get()
        drafts(id).forEach { check(draftDirectory(it.id).deleteRecursively()) { "Could not remove unfinished scan." } }
        val dir = directory(id)
        check(!dir.exists() || dir.deleteRecursively()) { "Could not remove document files. Try again." }
        File(context.filesDir, "pending-captures").listFiles()?.filter { it.name.startsWith("${id}_") }?.forEach { check(it.delete()) { "Could not remove pending capture." } }
        val jobs = File(context.filesDir, "pdf-jobs").canonicalFile
        jobs.listFiles()?.filter { File(it, "document").takeIf { marker -> marker.isFile }?.readText() == id || File(it,"documents").takeIf { marker -> marker.isFile }?.readLines()?.contains(id)==true }?.forEach {
            require(it.canonicalFile.toPath().startsWith(jobs.toPath())); check(it.deleteRecursively()) { "Could not remove PDF job inputs." }
        }
        File(context.cacheDir,"shared-pdfs").listFiles()?.filter { File(it,"documents").takeIf { marker -> marker.isFile }?.readLines()?.contains(id)==true }?.forEach { check(it.deleteRecursively()) { "Could not remove prepared PDF exports." } }
        File(context.cacheDir, "shared-images").listFiles()?.filter { File(it, "document").takeIf { marker -> marker.isFile }?.readText() == id }?.forEach {
            check(it.deleteRecursively()) { "Could not remove exported images." }
        }
        dao.deleteDocument(id)
    }
    suspend fun duplicate(id: String, title: String? = null): String = mutation.withLock {
        withContext(Dispatchers.IO) {
            val original = activeDocument(id)
            val copyTitle = uniqueTitle(title ?: original.title.take(113) + " (copy)")
            val newId = UUID.randomUUID().toString()
            val from = directory(id)
            val to = directory(newId)
            try {
                if (from.exists()) from.copyRecursively(to, overwrite = false)
                database.withTransaction {
                    val now = System.currentTimeMillis()
                    dao.save(original.copy(id = newId, title = copyTitle, createdAt = now, modifiedAt = now))
                    dao.pages(id).forEach { page ->
                        val pageId = UUID.randomUUID().toString()
                        fun relocated(path: String): String = if (path.isEmpty()) path else {
                            val source = File(path).canonicalFile
                            require(source.toPath().startsWith(from.canonicalFile.toPath()))
                            File(to, source.relativeTo(from.canonicalFile).path).path
                        }
                        dao.save(page.copy(id = pageId, documentId = newId,
                            originalImageUri = relocated(page.originalImageUri), processedImageUri = relocated(page.processedImageUri), thumbnailUri = relocated(page.thumbnailUri)))
                        dao.ocr(page.id)?.let { dao.save(it.copy(pageId = pageId)) }
                        dao.annotations(page.id).forEach { dao.save(it.copy(id = UUID.randomUUID().toString(), pageId = pageId)) }
                    }
                    dao.pdfs(id).forEach { pdf ->
                        dao.save(pdf.copy(id = UUID.randomUUID().toString(), documentId = newId, operationId = UUID.randomUUID().toString(),
                            path = File(to, File(pdf.path).relativeTo(from).path).path))
                    }
                }
                newId
            } catch (error: Exception) {
                withContext(NonCancellable) { if (dao.document(newId) == null) to.deleteRecursively() }
                throw error
            }
        }
    }
    suspend fun reorder(documentId: String, ids: List<String>) = mutation.withLock {
        val doc = activeDocument(documentId)
        database.withTransaction {
            val existing = dao.pages(documentId)
            require(ids.size == existing.size && ids.toSet() == existing.map { it.id }.toSet()) { "Page order is invalid." }
            if (existing.map { it.id } != ids) publishPageOrder(doc, ids)
        }
    }

    suspend fun movePage(documentId: String, pageId: String, destination: Int) = mutation.withLock {
        val doc = activeDocument(documentId)
        database.withTransaction {
            val order = dao.pages(documentId).mapTo(mutableListOf()) { it.id }
            val index = order.indexOf(pageId)
            require(index >= 0) { "This page is no longer in the document." }
            require(destination in 1..order.size) { "Choose a position from 1 to ${order.size}." }
            if (index != destination - 1) {
                order.removeAt(index)
                order.add(destination - 1, pageId)
                publishPageOrder(doc, order)
            }
        }
    }

    suspend fun resetPageOrder(documentId: String) = mutation.withLock {
        val doc = activeDocument(documentId)
        database.withTransaction {
            val pages = dao.pages(documentId)
            val original = pages.inOriginalOrder()
            if (pages != original) publishPageOrder(doc, original.map { it.id })
        }
    }

    private suspend fun publishPageOrder(doc: Document, ids: List<String>) {
        ids.forEachIndexed { index, id -> dao.position(id, -index - 1) }
        ids.forEachIndexed { index, id -> dao.position(id, index) }
        dao.save(doc.copy(pdfRevision = 0, pageCount = ids.size, modifiedAt = System.currentTimeMillis()))
    }
    suspend fun importImage(documentId: String, input: InputStream, captureId: String? = null, detectDocument: Boolean = true): String = mutation.withLock {
        withContext(Dispatchers.IO) {
            val doc = requireNotNull(dao.document(documentId)) { "Document no longer exists." }
            require(!doc.deleting && doc.trashedAt == null)
            val pageId = captureId ?: UUID.randomUUID().toString()
            require(UUID.fromString(pageId).toString() == pageId)
            if (dao.page(pageId) != null) return@withContext pageId
            val dir = directory(documentId)
            val original = File(dir, "originals/$pageId.source").apply { parentFile!!.mkdirs() }
            val processed = File(dir, "processed/$pageId.jpg").apply { parentFile!!.mkdirs() }
            val thumbnail = File(dir, "thumbnails/$pageId.jpg").apply { parentFile!!.mkdirs() }
            val fallbackThumbnail = File(dir, "thumbnails/$pageId-original.jpg")
            var bitmap: Bitmap? = null
            var result: Bitmap? = null
            try {
                original.outputStream().use { out ->
                    val buffer = ByteArray(65536); var total = 0L
                    while (true) { val read = input.read(buffer); if (read < 0) break
                        total += read; require(total <= 100L * 1024 * 1024) { "Choose an image smaller than 100 MB." }; out.write(buffer, 0, read) }
                }
                bitmap = pipeline.decode(original)
                writeThumbnail(bitmap, fallbackThumbnail)
                val originalWidth=bitmap.width; val originalHeight=bitmap.height
                database.withTransaction {
                    val pages = dao.pages(documentId)
                    dao.save(Page(pageId, documentId, pages.size, original.path, original.path, fallbackThumbnail.path, originalWidth, originalHeight,
                        crop = encodeCorners(Geometry.full), originalPosition = dao.nextOriginalPosition(documentId)))
                    dao.save(doc.copy(pdfRevision=0, pageCount = pages.size + 1, modifiedAt = System.currentTimeMillis()))
                }
                val corners = if (detectDocument) pipeline.detect(bitmap) ?: Geometry.full else Geometry.full
                bitmap.recycle(); bitmap = null
                result = pipeline.correct(original, corners)
                writeJpeg(result, processed)
                writeThumbnail(result, thumbnail)
                database.withTransaction {
                    val page = requireNotNull(dao.page(pageId))
                    dao.save(page.copy(processedImageUri = processed.path, thumbnailUri = thumbnail.path, width = result.width, height = result.height, crop = encodeCorners(corners)))
                }
                discardUnreferenced(documentId, listOf(fallbackThumbnail))
                pageId
            } catch (failure: Exception) {
                discardUnreferenced(documentId, listOf(original, processed, thumbnail, fallbackThumbnail))
                throw failure
            } finally { bitmap?.recycle(); result?.recycle() }
        }
    }
    suspend fun crop(pageId: String, corners: List<Corner>) = edit(pageId, corners = corners)
    suspend fun edit(pageId: String, corners: List<Corner>? = null, enhancement: Enhancement? = null,
                     rotation: Int? = null, enqueueOcr: Boolean = true, layout: PageLayout? = null,
                     sameSizeForDocument: Boolean = false) = mutation.withLock {
        withContext(Dispatchers.IO) {
            val page = requireNotNull(dao.page(pageId)) { "Page no longer exists." }
            require(page.trashedAt == null) { "Restore this page from Recycle Bin first." }
            val doc = activeDocument(page.documentId)
            val paper = layout ?: page.layout()
            val others = if (sameSizeForDocument) {
                require(paper.dimensions != null) { "Choose a fixed page size." }
                dao.pages(doc.id).filter { it.id != pageId && it.layout() != paper }
            } else emptyList()
            publishPageEdits(doc, listOf(page) + others, enqueueOcr) { target ->
                if (target.id == pageId) renderPageEdit(target, paper, corners, enhancement, rotation)
                else renderPageEdit(target, paper)
            }
        }
    }

    suspend fun applyPageSize(documentId: String, ids: Set<String>?, layout: PageLayout) = mutation.withLock {
        withContext(Dispatchers.IO) {
            require(layout.dimensions != null) { "Choose a fixed page size." }
            val doc = activeDocument(documentId)
            val pages = dao.pages(documentId)
            val targets = if (ids == null) pages else pages.filter { it.id in ids }
            require(targets.isNotEmpty() && (ids == null || ids.size == targets.size)) { "Select existing pages." }
            publishPageEdits(doc, targets.filter { it.layout() != layout }, enqueueOcr = true) {
                renderPageEdit(it, layout)
            }
        }
    }

    suspend fun resetPageSizes(documentId: String) = mutation.withLock {
        withContext(Dispatchers.IO) {
            val doc = activeDocument(documentId)
            require(!doc.importedPdf) { "Only scanned page sizes can be reset." }
            val original = PageLayout()
            val targets = dao.pages(documentId).filter { it.pageSize != original.size }
            publishPageEdits(doc, targets, enqueueOcr = true) { renderPageEdit(it, original) }
        }
    }

    private suspend fun publishPageEdits(doc: Document, targets: List<Page>, enqueueOcr: Boolean,
                                         render: suspend (Page) -> Page) {
        if (targets.isEmpty()) return
        val results = mutableListOf<Page>()
        fun files(pages: List<Page>) = pages.flatMap { listOf(File(it.processedImageUri), File(it.thumbnailUri)) }
        try {
            for (page in targets) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                results += render(page)
            }
            database.withTransaction {
                results.forEach { dao.save(it); dao.clearOcr(it.id) }
                dao.save(doc.copy(pdfRevision = 0, modifiedAt = System.currentTimeMillis()))
            }
        } catch (failure: Throwable) {
            discardUnreferenced(doc.id, files(results))
            throw failure
        }
        discardUnreferenced(doc.id, files(targets))
        if (enqueueOcr) results.forEach { queueOcr(it.id) }
    }

    private suspend fun renderPageEdit(page: Page, paper: PageLayout, corners: List<Corner>? = null,
                                       enhancement: Enhancement? = null, rotation: Int? = null): Page {
        val crop = corners ?: decodeCorners(page.crop)
        val config = enhancement ?: Enhancement.decode(page.enhancement)
        val angle = rotation ?: page.rotation
        val corrected = pipeline.correct(File(page.originalImageUri), crop)
        val enhanced = try { pipeline.enhance(corrected, config, angle) } finally { corrected.recycle() }
        val result = try { pipeline.pageCanvas(enhanced, paper) } catch (failure: Throwable) {
            enhanced.recycle()
            throw failure
        }
        if (result !== enhanced) enhanced.recycle()
        val version = UUID.randomUUID().toString()
        val root = directory(page.documentId)
        val file = File(root, "processed/$version.jpg")
        val thumb = File(root, "thumbnails/$version.jpg")
        try {
            writeJpeg(result, file)
            writeThumbnail(result, thumb)
            return page.copy(processedImageUri = file.path, thumbnailUri = thumb.path, crop = encodeCorners(crop),
                width = result.width, height = result.height, rotation = angle, enhancement = config.encode(),
                pageSize = paper.size, pageFit = paper.fit, pageWidthMm = paper.widthMm, pageHeightMm = paper.heightMm)
        } catch (failure: Throwable) {
            discardUnreferenced(page.documentId, listOf(file, thumb))
            throw failure
        } finally { result.recycle() }
    }
    suspend fun deletePages(documentId: String, ids: Set<String>) = mutation.withLock {
        val doc=activeDocument(documentId)
        database.withTransaction {
            val pages=dao.pages(documentId)
            require(ids.isNotEmpty() && ids.all { id -> pages.any { it.id==id } }) { "Select existing pages." }
            var position=maxOf(1_000_000,dao.storedPages(documentId).maxOfOrNull { it.position } ?: 0)
            pages.filter { it.id in ids }.forEach { page ->
                dao.save(page.copy(position=++position,trashedAt=System.currentTimeMillis(),trashPosition=page.position,trashDocumentTitle=doc.title))
            }
            orderPages(documentId,pages.filter { it.id !in ids })
        }
        ids.forEach { androidx.work.WorkManager.getInstance(context).cancelUniqueWork("ocr-page-$it") }
    }
    private suspend fun orderPages(document:String,pages:List<Page>) {
        pages.forEachIndexed { i,p -> dao.position(p.id,-i-1) }
        pages.forEachIndexed { i,p -> dao.position(p.id,i) }
        dao.document(document)?.let { dao.save(it.copy(pdfRevision=0,pageCount=pages.size,modifiedAt=System.currentTimeMillis())) }
    }
    suspend fun restorePages(ids:Set<String>) = mutation.withLock {
        database.withTransaction {
            val restored=ids.map { requireNotNull(dao.page(it)) { "Page no longer exists." } }
            require(restored.all { it.trashedAt!=null }) { "Select Recycle Bin pages." }
            restored.groupBy { it.documentId }.forEach { (document,pages) ->
                activeDocument(document)
                val active=dao.pages(document).toMutableList()
                pages.sortedWith(compareBy({it.trashPosition},{it.trashedAt})).forEach { page ->
                    active.add((page.trashPosition ?: active.size).coerceIn(0,active.size),page)
                    dao.save(page.copy(trashedAt=null,trashPosition=null,trashDocumentTitle=null))
                }
                orderPages(document,active)
            }
        }
    }
    suspend fun permanentlyDeletePages(ids: Set<String>) = mutation.withLock {
        withContext(Dispatchers.IO) {
            val targets=ids.mapNotNull { dao.page(it) }
            require(ids.isNotEmpty() && targets.all { it.trashedAt!=null }) { "Only Recycle Bin pages can be permanently deleted." }
            targets.groupBy { it.documentId }.forEach { (documentId,removed) ->
            val pages=dao.storedPages(documentId)
            val pageIds=removed.map { it.id }.toSet()
            database.withTransaction {
                val associations=dao.documentBackups(documentId)
                removed.forEach { p ->
                    val paths=org.json.JSONArray(listOf(p.originalImageUri,p.processedImageUri,p.thumbnailUri).distinct())
                    dao.save(BackupRecord("local:delete:page:${p.id}:$documentId","",p.id,0,System.currentTimeMillis(),"local-page-cleanup",paths.toString()))
                    associations.forEach { record -> queueDrivePageDeletion(dao,record.key.substringBefore(":association:").substringBefore(":document:"),p.id,documentId,record.remoteId) }
                    dao.deletePage(p.id)
                }
                val remaining = pages.filter { it.id !in pageIds && it.trashedAt==null }
                remaining.forEachIndexed { i, p -> dao.position(p.id, -i - 1) }
                remaining.forEachIndexed { i, p -> dao.position(p.id, i) }
                val doc = requireNotNull(dao.document(documentId))
                dao.save(doc.copy(pdfHash="",pdfRevision=0, pageCount = remaining.size, modifiedAt = System.currentTimeMillis()))
            }
            }
            withContext(NonCancellable) { cleanDeletedPages() }
        }
    }
    private suspend fun cleanDeletedPages() = withContext(Dispatchers.IO) {
        dao.driveDeletions().filter { it.key.startsWith("local:delete:page:") && it.state=="local-page-cleanup" }.forEach { receipt ->
            val document=receipt.key.substringAfter("local:delete:page:").split(':')[1]
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("ocr-page-${receipt.hash}").result.get()
            val ocrInput=File(context.cacheDir,"ocr-input-${receipt.hash}.source")
            check(!ocrInput.exists() || ocrInput.delete()) { "Page removed; OCR input cleanup will retry on restart." }
            val paths=org.json.JSONArray(receipt.session)
            val referenced=dao.storedPages(document).flatMap { listOf(it.originalImageUri,it.processedImageUri,it.thumbnailUri) }.map { File(it).canonicalFile }.toSet()
            val currentHash=dao.document(document)?.pdfHash.orEmpty()
            File(directory(document),"pdf").listFiles().orEmpty().filter { it.name!="$currentHash.pdf" }.forEach { check(it.delete()) { "Removed page's native PDF cleanup will retry." } }
            repeat(paths.length()) { index ->
                val file=File(paths.getString(index)).canonicalFile
                require(file.toPath().startsWith(directory(document).canonicalFile.toPath()))
                if(file !in referenced) check(!file.exists() || file.delete()) { "Page removed; file cleanup will retry on restart." }
            }
            dao.save(receipt.copy(state="local-page-deleted",session=""))
        }
    }
    suspend fun duplicatePage(pageId: String): String = mutation.withLock {
        withContext(Dispatchers.IO) {
            val page = requireNotNull(dao.page(pageId)); require(page.trashedAt==null)
            activeDocument(page.documentId)
            val newId = UUID.randomUUID().toString()
            val dir = directory(page.documentId)
            val originals = File(dir, "originals/$newId.source")
            val processed = File(dir, "processed/$newId.jpg")
            val thumbnail = File(dir, "thumbnails/$newId.jpg")
            try {
                File(page.originalImageUri).copyTo(originals); File(page.processedImageUri).copyTo(processed); File(page.thumbnailUri).copyTo(thumbnail)
                database.withTransaction {
                    val pages = dao.pages(page.documentId)
                    dao.save(page.copy(id = newId, position = pages.size, originalImageUri = originals.path, processedImageUri = processed.path,
                        thumbnailUri = thumbnail.path, originalPosition = dao.nextOriginalPosition(page.documentId)))
                    dao.ocr(pageId)?.let { dao.save(it.copy(pageId = newId)) }
                    dao.annotations(pageId).forEach { dao.save(it.copy(id = UUID.randomUUID().toString(), pageId = newId)) }
                    val doc = requireNotNull(dao.document(page.documentId))
                    dao.save(doc.copy(pdfRevision=0, pageCount = pages.size + 1, modifiedAt = System.currentTimeMillis()))
                }
                newId
            } catch (failure: Exception) { discardUnreferenced(page.documentId, listOf(originals, processed, thumbnail)); throw failure }
        }
    }
    suspend fun replacePage(oldId: String, newId: String, inheritSize: Boolean = true) {
        if(inheritSize) {
            val paper=mutation.withLock { val old=requireNotNull(dao.page(oldId)); val replacement=requireNotNull(dao.page(newId)); require(old.documentId==replacement.documentId); activeDocument(old.documentId); old.layout() }
            if(dao.page(newId)?.layout()!=paper) edit(newId,layout=paper)
        }
        mutation.withLock {
        database.withTransaction {
            val old = requireNotNull(dao.page(oldId)); val replacement = requireNotNull(dao.page(newId))
            require(old.documentId == replacement.documentId && oldId != newId)
            dao.deletePage(oldId)
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("ocr-page-$oldId")
            dao.save(replacement.copy(position = old.position, pageName = old.pageName, originalPosition = old.originalPosition))
            val pages = dao.pages(old.documentId)
            pages.forEachIndexed { i, p -> dao.position(p.id, -i - 1) }
            pages.forEachIndexed { i, p -> dao.position(p.id, i) }
            val doc = requireNotNull(dao.document(old.documentId))
            dao.save(doc.copy(pdfRevision=0, pageCount = pages.size, modifiedAt = System.currentTimeMillis()))
        }
        // Retain superseded originals until document deletion; replacement never destroys source captures.
        }
    }
    private fun writeJpeg(bitmap: Bitmap, file: File) {
        file.parentFile!!.mkdirs()
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) { "Could not save image. Check available storage." } }
    }
    suspend fun snapshotImages(documentId: String, target: File, selected: Set<String>? = null, layouts: MutableList<PageLayout>? = null, ordered:List<String>?=null): List<File> = mutation.withLock {
        withContext(Dispatchers.IO) {
            activeDocument(documentId)
            val all = dao.pages(documentId)
            require(selected == null || selected.isNotEmpty() && selected.all { id -> all.any { it.id == id } }) { "Select existing pages." }
            require(ordered==null || ordered.isNotEmpty() && ordered.distinct().size==ordered.size && ordered.all { id -> all.any { it.id==id } }) { "Select existing pages once." }
            val pages = ordered?.map { id -> all.first { it.id==id } } ?: all.filter { selected == null || it.id in selected }; require(pages.size in 1..500) { "Add 1 to 500 pages." }
            layouts?.addAll(pages.map { it.layout() })
            target.mkdirs()
            if (target.canonicalFile.toPath().startsWith(File(context.cacheDir,"shared-images").canonicalFile.toPath())) File(target,"document").writeText(documentId)
            pages.mapIndexed { i, page ->
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val file = File(target, "$i.jpg")
                if (page.processedImageUri == page.originalImageUri) {
                    // An interrupted image import may still reference its EXIF-bearing original.
                    val bitmap = pipeline.decode(File(page.originalImageUri))
                    try { writeJpeg(bitmap, file) } finally { bitmap.recycle() }
                    file
                } else File(page.processedImageUri).copyTo(file, overwrite = true)
            }
        }
    }
    suspend fun snapshotPdf(id: String, target: File): PdfAsset = mutation.withLock {
        withContext(Dispatchers.IO) { val pdf = requireNotNull(dao.pdf(id)); activeDocument(pdf.documentId); File(pdf.path).copyTo(target, overwrite = true); pdf }
    }
    suspend fun publishPdfs(documentId: String, assets: List<PdfAsset>) = mutation.withLock {
        withContext(Dispatchers.IO) {
            activeDocument(documentId)
            val placed = mutableListOf<File>()
            try {
                val ready = assets.map { asset ->
                    val target = File(directory(documentId), "pdfs/${asset.id}.pdf").apply { parentFile!!.mkdirs() }
                    check(File(asset.path).renameTo(target)) { "Could not save PDF. Check storage." }; placed += target
                    asset.copy(path = target.path)
                }
                database.withTransaction { ready.forEach { dao.save(it) } }
            } catch (error: Exception) {
                withContext(NonCancellable) { placed.forEach { file -> if (assets.none { dao.pdf(it.id)?.path == file.path }) file.delete() } }
                throw error
            }
        }
    }
    suspend fun deletePdf(id: String) = mutation.withLock {
        withContext(Dispatchers.IO) {
            val pdf = requireNotNull(dao.pdf(id)); val file = File(pdf.path).canonicalFile
            require(file.toPath().startsWith(directory(pdf.documentId).canonicalFile.toPath()))
            check(!file.exists() || file.delete()) { "Could not delete PDF. Check storage." }; dao.deletePdf(id)
        }
    }
    private suspend fun discardUnreferenced(documentId: String, files: List<File>) = withContext(NonCancellable + Dispatchers.IO) {
        // A cancelled continuation may follow a committed transaction. Consult Room before removing files.
        val referenced = dao.storedPages(documentId).flatMap { listOf(it.originalImageUri, it.processedImageUri, it.thumbnailUri) }.map { File(it).canonicalPath }.toSet()
        val root = directory(documentId).canonicalFile.toPath()
        files.forEach { candidate ->
            val file = candidate.canonicalFile
            require(file.toPath().startsWith(root)) { "File does not belong to this document." }
            if (file.path !in referenced && file.exists()) check(file.delete()) { "Could not clean unused page files." }
        }
    }
    private fun writeThumbnail(bitmap: Bitmap, file: File) {
        val scale = minOf(1f, 768f / maxOf(bitmap.width, bitmap.height))
        val thumb = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt().coerceAtLeast(1), (bitmap.height * scale).toInt().coerceAtLeast(1), true)
        try { writeJpeg(thumb, file) } finally { if (thumb !== bitmap) thumb.recycle() }
    }
}

fun encodeCorners(points: List<Corner>): String = points.joinToString(";") { "${it.x},${it.y}" }
fun decodeCorners(value: String): List<Corner> = runCatching {
    value.split(';').map { val xy = it.split(','); Corner(xy[0].toDouble(), xy[1].toDouble()) }.also { require(Geometry.valid(it)) }
}.getOrDefault(Geometry.full)
