package dev.folio.scanner.pdf

import android.graphics.Bitmap
import android.net.Uri
import dev.folio.scanner.data.PageLayout
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Immutable snapshots live under a session. A row refers to a one-based PDF page. */
internal data class CompositionPage(val source: String, val page: Int, val label: String) {
    val key get() = "$source:$page"
    fun json() = JSONObject().put("source",source).put("page",page).put("label",label)
    fun file(dir: File): File {
        require(source == File(source).name && source.endsWith(".pdf"))
        return File(dir,source)
    }
}

internal fun JSONObject.composition(): List<CompositionPage> {
    val rows = optJSONArray("composition") ?: return emptyList()
    return List(rows.length()) { i ->
        val row = rows.getJSONObject(i)
        CompositionPage(row.getString("source"),row.getInt("page"),row.getString("label"))
    }
}

private fun JSONObject.replacePlan(rows: List<CompositionPage>): JSONObject {
    require(rows.size in 1..500 && rows.distinctBy { it.key }.size == rows.size) { "Choose 1 to 500 different pages." }
    require(rows.distinctBy { it.source }.size <= 50) { "Choose at most 50 inputs." }
    remove("compositionTarget")
    return put("composition",JSONArray(rows.map { it.json() })).put("dirty",true)
}

/** Commit only after all additions validate. A failed append never replaces the user's plan. */
internal suspend fun PdfUtility.addInputs(
    current: String, files: List<Uri> = emptyList(), pages: List<FolioPageChoice> = emptyList(),
    password: String = ""
): String = withContext(Dispatchers.IO) {
    require(files.isEmpty() != pages.isEmpty())
    val id = current.ifEmpty { UUID.randomUUID().toString() }
    val existing = if (current.isBlank()) JSONObject().put("kind","generate").put("state","editing")
        .put("quality",PdfQuality.ORIGINAL.name) else session(id)
    require(existing.optString("kind") == "generate" && existing.optString("state") != "complete")
    val previous = existing.composition()
    val groups = pages.groupBy { it.documentId }
    require(previous.distinctBy { it.source }.size + groups.size + files.size <= 50) { "Choose at most 50 inputs." }
    require(previous.size + pages.size + files.size <= 500 && pages.distinct().size == pages.size) { "Choose up to 500 different pages." }
    val dir = folder(id)
    val staged = mutableListOf<File>()
    fun allocate() = File(dir,"source-${UUID.randomUUID()}.pdf").also { staged += it }
    val added = mutableListOf<CompositionPage>()
    try {
        files.forEach { uri ->
            ensureActive()
            val label = runCatching { pdfFileStem(name(uri)) }.getOrDefault("Document")
                .takeUnless { it.toLongOrNull() != null || it.isBlank() } ?: "Images"
            val file = allocate()
            val input = File(dir, file.name + ".input")
            try {
                copy(uri,input)
                val header = input.inputStream().use { stream ->
                    val bytes = ByteArray(1024)
                    String(bytes,0,stream.read(bytes).coerceAtLeast(0),Charsets.ISO_8859_1)
                }
                if ("%PDF-" in header) {
                    val count = engine.count(input,password)
                    require(previous.size + added.size + count <= 500) { "Choose up to 500 pages." }
                    engine.read(input,password).use { pdf ->
                        require(pdf.reader.isOpenedWithFullPermission) { "Enter the PDF owner password." }
                        if (!pdf.reader.isEncrypted) check(input.renameTo(file))
                    }
                    if (!file.exists()) engine.combine(listOf(PdfSource(input,(1..count).toList(),password=password)),file,label) { _,_ -> ensureActive() }
                    (1..count).forEach { added += CompositionPage(file.name,it,label) }
                } else {
                    val jpg = File(dir,file.name+".jpg")
                    try {
                        val bitmap = pipeline.decode(input)
                        try { jpg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG,95,it)) } }
                        finally { bitmap.recycle() }
                        engine.generate(listOf(jpg),file,label)
                    } finally { jpg.delete() }
                    added += CompositionPage(file.name,1,label)
                }
            } finally { input.delete() }
        }
        val selected = mutableMapOf<String,CompositionPage>()
        for ((docId, choices) in groups) {
            ensureActive()
            val doc = requireNotNull(documents.dao.document(docId)) { "Document no longer exists." }
            require(!doc.deleting && doc.trashedAt == null) { "Select an available document." }
            val file = allocate()
            if (doc.importedPdf && doc.pdfRevision > 0) {
                val indices = documents.dao.pages(docId).mapIndexed { i,p -> p.id to i+1 }.toMap()
                require(documents.snapshotPdf(docId,file,engine) == doc && documents.dao.document(docId) == doc) { "Document changed. Reselect its pages." }
                choices.forEach {
                    selected[it.pageId] = CompositionPage(file.name,requireNotNull(indices[it.pageId]) { "Page changed. Reselect it." },doc.title)
                }
            } else {
                val temp = File(dir,file.name+".images")
                try {
                    val layouts = mutableListOf<PageLayout>()
                    val images = documents.snapshotImages(docId,temp,layouts=layouts,ordered=choices.map { it.pageId })
                    require(documents.dao.document(docId) == doc && images.size == choices.size) { "Document changed. Reselect its pages." }
                    engine.generate(images,file,doc.title,layouts=layouts,progress={ _,_-> ensureActive() })
                    choices.forEachIndexed { i,c -> selected[c.pageId] = CompositionPage(file.name,i+1,doc.title) }
                } finally { temp.deleteRecursively() }
            }
        }
        added += pages.map { selected.getValue(it.pageId) }
        ensureActive()
        synchronized(this@addInputs) {
            val latest = if (current.isBlank()) existing else {
                requireActiveSession(id)
                session(id).also { check(it.composition() == previous) { "Pages changed. Add your files again." } }
            }
            save(id,latest.replacePlan(previous+added).put("names",JSONArray((previous+added).map { it.label }.distinct())))
        }
        id
    } catch (failure: Throwable) {
        if (current.isBlank()) dir.deleteRecursively() else staged.forEach { it.delete() }
        throw failure
    }
}

internal suspend fun PdfUtility.updateComposition(
    id:String, expected:List<CompositionPage>, rows:List<CompositionPage>
) = withContext(Dispatchers.IO) {
    synchronized(this@updateComposition) {
        requireActiveSession(id)
        val draft = session(id)
        check(draft.composition() == expected) { "Pages changed. Try your edit again." }
        val original = expected.toSet()
        require(rows.all { it in original || it.file(folder(id,false)).isFile })
        save(id,draft.replacePlan(rows))
    }
}

internal fun PdfUtility.writeComposition(dir:File, draft:JSONObject, output:File, title:String,
                                         quality:PdfQuality, progress:(Int,Int)->Unit) {
    val rows = draft.composition()
    val sources = mutableListOf<PdfSource>()
    var start = 0
    while (start < rows.size) {
        var end = start+1
        while (end < rows.size && rows[end].source == rows[start].source) end++
        sources += PdfSource(rows[start].file(dir),rows.subList(start,end).map { it.page })
        start = end
    }
    engine.combine(sources,output,title,quality=quality,progress=progress)
    check(engine.count(output) == rows.size) { "Generated PDF did not pass page verification." }
}

internal suspend fun PdfUtility.compositionThumbnail(id: String, row: CompositionPage) =
    withContext(Dispatchers.IO) {
        // Release the session lock on the worker before resuming the caller on Main.
        withSessionResources(id) {
            engine.renderSourcePage(row.file(folder(id, false)), row.page, 320)
        }
    }
