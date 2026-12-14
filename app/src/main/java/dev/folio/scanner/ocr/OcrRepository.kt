package dev.folio.scanner.ocr

import android.content.Context
import android.graphics.Matrix
import android.graphics.Bitmap
import androidx.room.withTransaction
import androidx.work.*
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.folio.scanner.data.*
import dev.folio.scanner.processing.ImagePipeline
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.combine
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

object OcrWork {
    fun enabled(context:Context)=context.getSharedPreferences("ocr-settings",0).getBoolean("automatic",true)
    const val AUTOMATIC_TAG = "folio-auto-ocr"
    const val MANUAL = "manual"
    fun enqueue(context:Context,page:Page,replace:Boolean=false, manual:Boolean=false) {
        if (!manual && !enabled(context)) return
        val request=OneTimeWorkRequestBuilder<OcrWorker>().setInputData(workDataOf("page" to page.id, MANUAL to manual))
            .apply { if (!manual) addTag(AUTOMATIC_TAG) }
            .addTag("ocr").addTag("ocr-${page.documentId}").addTag("ocr-page-${page.id}")
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,java.util.concurrent.TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("ocr-page-${page.id}",if(replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,request)
    }
}
@Singleton
class OcrRepository @Inject constructor(@ApplicationContext private val context:Context,private val db:FolioDatabase,private val documents:DocumentRepository,private val pipeline:ImagePipeline,private val engine:OcrEngine) {
    private val processing=Mutex()
    private val threadBudget = OcrThreadBudget()
    val automatic=kotlinx.coroutines.flow.MutableStateFlow(OcrWork.enabled(context))
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO+CoroutineExceptionHandler { _,_ -> })
    @OptIn(FlowPreview::class)
    fun start() { scope.launch {
        var previouslyPending = emptySet<String>()
        db.invalidationTracker.createFlow("ocr","pages","documents",emitInitialState=true).debounce(500)
            .combine(automatic) { _, enabled -> enabled }.collect { enabled ->
            if (!enabled) {
                previouslyPending = emptySet()
                return@collect
            }
            val dao=db.documents()
            dao.outdatedOcr(OCR_MODEL,OCR_PREPROCESS).forEach { p ->
                db.withTransaction { if(dao.page(p.id)==p) dao.save(OcrResult(p.id,"",System.currentTimeMillis(),status="queued")) }
            }
            // Recover outstanding work on startup and newly visible pages after restore.
            // A queued -> processing -> complete transition must not resubmit the whole backlog.
            val pending = dao.pendingOcr()
            pending.filterNot { it.id in previouslyPending }.forEach { OcrWork.enqueue(context, it) }
            previouslyPending = pending.mapTo(hashSetOf()) { it.id }
        }
    } }
    fun automatic(enabled:Boolean) {
        context.getSharedPreferences("ocr-settings",0).edit().putBoolean("automatic",enabled).apply()
        if (!enabled) WorkManager.getInstance(context).cancelAllWorkByTag(OcrWork.AUTOMATIC_TAG)
        automatic.value = enabled
    }
    suspend fun request(document:String,page:String?=null,force:Boolean=false) = withContext(Dispatchers.IO) {
        val dao=db.documents(); val doc=dao.document(document) ?: return@withContext
        require(doc.trashedAt==null && !doc.deleting)
        dao.pages(document).filter { page==null || it.id==page }.forEach { p ->
            val current=dao.ocr(p.id)
            if(!force && validOcr(current,p)) return@forEach
            if(!force && current?.status in listOf("queued","processing")) {
                OcrWork.enqueue(context, p, replace = !automatic.value, manual = true)
                return@forEach
            }
            db.withTransaction { if(dao.page(p.id)==p) dao.save(OcrResult(p.id,"",System.currentTimeMillis(),status="queued")) }
            OcrWork.enqueue(context,p,force, manual = true)
        }
    }
    suspend fun clear()=withContext(Dispatchers.IO) {
        automatic(false); WorkManager.getInstance(context).cancelAllWorkByTag("ocr").result.get()
        db.withTransaction { db.documents().allOcr().forEach { db.documents().clearOcr(it.pageId) } }
    }
    suspend fun retryFailed()=withContext(Dispatchers.IO) { db.documents().allOcr().filter { it.status=="failed" }.forEach { r -> db.documents().page(r.pageId)?.let { request(it.documentId,it.id,true) } } }
    suspend fun failedAfterRetries(id:String)=db.withTransaction {
        val dao=db.documents(); dao.ocr(id)?.takeIf { it.status=="queued" || it.status=="processing" }?.let { dao.save(it.copy(status="failed",error="OCR couldn't be completed. Retry when storage is available.")) }
    }
    suspend fun execute(pageId:String, manual:Boolean = true):Boolean=processing.withLock { withContext(Dispatchers.IO) {
        // Older persisted WorkRequests have no tag. Check again after waiting for the current page.
        if (!manual && !automatic.value) return@withContext true
        val dao=db.documents(); val page=dao.page(pageId) ?: return@withContext true
        val doc=dao.document(page.documentId) ?: return@withContext true
        if(page.trashedAt!=null || doc.deleting || doc.trashedAt!=null) return@withContext true
        val previous = dao.ocr(pageId) ?: return@withContext true
        if(validOcr(previous,page)) return@withContext true
        val job=currentCoroutineContext()
        fun checkActive() {
            job.ensureActive()
            if (!manual && !automatic.value) throw CancellationException("Automatic OCR paused")
        }
        val temp=File(context.cacheDir,"ocr-input-$pageId.source")
        var inFlight: OcrResult? = null
        try {
            val snapshot=documents.snapshotOcr(pageId,temp)
            if(!sameOcrPage(snapshot,page)) return@withContext true
            // Only count work that actually reached this page. Other workers may have been
            // waiting on the mutex when Android stopped the process. Explicit retries reset the marker.
            val attempts = if (previous.status == "processing")
                previous.diagnostics.removePrefix("attempt=").toIntOrNull() ?: 1 else 0
            val started = db.withTransaction {
                if (!sameOcrPage(dao.page(pageId), page) || dao.ocr(pageId) != previous) return@withTransaction false
                if (attempts >= 3) {
                    dao.save(previous.copy(status = "failed", error = "Text recognition was interrupted repeatedly. Retry when ready."))
                    return@withTransaction false
                }
                val marker = OcrResult(pageId, "", System.currentTimeMillis(), status = "processing",
                    diagnostics = "attempt=${attempts + 1}")
                inFlight = marker
                dao.save(marker)
                true
            }
            if (!started) return@withContext true
            val hash=dev.folio.scanner.backup.hashFile(temp, ::checkActive)
            val threads = threadBudget.nextPage(context)
            val result = if (needsOcrIsolation()) {
                recognizeInWorker(context, temp, page, threads)
            } else {
                recognizeSnapshot(pipeline, engine, temp, page.crop, page.rotation, page.layout(), threads, ::checkActive)
            }
            checkActive()
            val diagnostics = result.diagnostics
            if(dev.folio.scanner.BuildConfig.DEBUG) android.util.Log.d("FolioOCR",diagnostics)
            db.withTransaction {
                val current=dao.page(pageId); val document=dao.document(page.documentId)
                if(sameOcrPage(current,page) && document?.deleting==false && document.trashedAt==null && dao.ocr(pageId)==inFlight) {
                    dao.save(OcrResult(pageId,result.regions.joinToString("\n") { it.text },System.currentTimeMillis(),regionsJson(result.regions),"complete",ocrRevision(page,hash),hash,"en","PaddleOCR",OCR_MODEL,OCR_PREPROCESS,page.width,page.height,result.totalMs,diagnostics))
                }
            }; true
        } catch (cancel: CancellationException) {
            // Pausing is intentional, not a process crash. Restore only our own marker.
            if (!manual) inFlight?.let { marker ->
                withContext(NonCancellable) {
                    db.withTransaction {
                        if (dao.ocr(pageId) == marker) dao.save(previous)
                    }
                }
            }
            throw cancel
        } catch(e:Exception) {
            val retry=e is java.io.IOException
            // Avoid starting another crashing native process for every queued page.
            val lostWorker = e is OcrWorkerStopped && e.disconnected
            val failureMessage = if (lostWorker && !manual) "Automatic OCR paused after recognition stopped. Retry this page manually."
                else if (e is OcrWorkerStopped) "Text recognition stopped. Retry this page when ready."
                else "OCR couldn't be completed. Retry when storage is available."
            db.withTransaction { if(sameOcrPage(dao.page(pageId),page) && dao.ocr(pageId)==(inFlight ?: previous)) dao.save(OcrResult(pageId,"",System.currentTimeMillis(),status=if(retry) "queued" else "failed",error=failureMessage)) }
            if (lostWorker && !manual) automatic(false)
            if(dev.folio.scanner.BuildConfig.DEBUG) android.util.Log.w("FolioOCR","OCR failure: ${e.javaClass.simpleName}")
            !retry
        } finally { temp.delete() }
    } }
}

internal data class PageReading(val regions: List<TextRegion>, val totalMs: Long, val diagnostics: String)

internal fun recognizeSnapshot(
    pipeline: ImagePipeline, engine: OcrEngine, temp: File, crop: String, rotation: Int,
    layout: PageLayout, threads: Int, checkActive: () -> Unit
): PageReading {
    val corrected=pipeline.correct(temp,decodeCorners(crop),2048)
    val image=if(rotation==0) corrected else {
        val rotated=Bitmap.createBitmap(corrected,0,0,corrected.width,corrected.height,Matrix().apply { postRotate(rotation.toFloat()) },true)
        if(rotated!==corrected) corrected.recycle(); rotated
    }
    val paper = try { pipeline.pageCanvas(image, layout) } catch(failure:Throwable) { image.recycle(); throw failure }
    if(paper !== image) image.recycle()
    val inputSize="${paper.width}x${paper.height}"
    val result=try { engine.recognize(paper, checkActive, threads) } finally { paper.recycle() }
    checkActive()
    val confidence=result.regions.map { it.confidence }.average().takeIf { it.isFinite() } ?: 0.0
    val diagnostics="engine=PaddleOCR model=$OCR_MODEL preVersion=$OCR_PREPROCESS input=$inputSize detInput=${result.detectorWidth}x${result.detectorHeight} provider=${result.provider} detProvider=${result.detectionProvider} recProvider=${result.recognitionProvider} available=${result.availableProviders} fallbackReason=${result.fallbackReason} cpuFallback=${result.cpuFallback} threads=${result.threads} init=${result.initializationMs} pre=${result.preprocessMs} det=${result.detectionMs} rec=${result.recognitionMs} post=${result.postprocessMs} total=${result.totalMs} regions=${result.regions.size} meanConfidence=$confidence pssKb=${android.os.Debug.getPss()}"
    return PageReading(result.regions, result.totalMs, diagnostics)
}

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface OcrWorkerDependencies { fun ocr():OcrRepository }
class OcrWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val id=inputData.getString("page") ?: return Result.failure()
        val repo=dagger.hilt.android.EntryPointAccessors.fromApplication(applicationContext,OcrWorkerDependencies::class.java).ocr()
        val manual = inputData.getBoolean(OcrWork.MANUAL, false)
        if (!manual && !repo.automatic.value) return Result.success()
        return try { if(repo.execute(id, manual)) Result.success() else if(runAttemptCount<2) Result.retry() else { repo.failedAfterRetries(id); Result.failure() } }
        catch(cancel:CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!manual && !repo.automatic.value) return Result.success()
            throw cancel
        }
        catch(_:OutOfMemoryError) { repo.failedAfterRetries(id); Result.failure() }
        catch(_:Exception) { Result.failure() }
    }
}
