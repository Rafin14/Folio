package dev.folio.scanner.ocr

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.*
import dev.folio.scanner.data.Page
import dev.folio.scanner.data.PageLayout
import dev.folio.scanner.processing.ImagePipeline
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

// Some devices report the Samsung part number instead of the Exynos brand.
// Treat an unidentified Samsung SoC conservatively without changing known Qualcomm devices.
internal fun isolateOcr(manufacturer: String, socVendor: String, soc: String, hardware: String): Boolean {
    val platform = "$soc $hardware".lowercase()
    // Also isolate the emulator. ARM translation can fault during native library load.
    return hardware == "ranchu" || "exynos" in platform || "s5e" in platform ||
        "e9965" in platform || "e9955" in platform || socVendor.startsWith("Samsung", true) ||
        (manufacturer.equals("Samsung", true) && (socVendor.isBlank() || socVendor.equals("unknown", true))
            && listOf("qcom", "qualcomm", "snapdragon", "mediatek").none { it in platform })
}

internal fun needsOcrIsolation() = isolateOcr(
    Build.MANUFACTURER,
    if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER else "",
    if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else "",
    Build.HARDWARE
)

internal class OcrWorkerStopped(val disconnected: Boolean = false) : Exception("Text recognition process stopped")

/** Only the main process owns Room and WorkManager. Never put images or text in Binder messages. */
internal suspend fun recognizeInWorker(
    context: Context, source: File, page: Page, threads: Int = OcrThreadBudget().nextPage(context)
): PageReading =
    withContext(Dispatchers.IO) {
        val connected = CompletableDeferred<Messenger>()
        val done = CompletableDeferred<Unit>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(Messenger(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                connected.completeExceptionally(OcrWorkerStopped(true))
                done.completeExceptionally(OcrWorkerStopped(true))
            }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        val replies = Messenger(Handler(Looper.getMainLooper()) {
            if (it.what == 1) done.complete(Unit) else done.completeExceptionally(OcrWorkerStopped())
            true
        })
        val bound = context.bindService(Intent(context, PageOcrService::class.java), connection, Context.BIND_AUTO_CREATE)
        try {
            if (!bound) throw OcrWorkerStopped()
            val worker = withTimeoutOrNull(30_000) { connected.await() } ?: throw OcrWorkerStopped()
            val file = File.createTempFile("ocr-output-", ".tmp", context.cacheDir)
            try {
                file.inputStream().bufferedReader().use { input ->
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY).use { output ->
                        // Both ends now have a handle. Unlink before recognition so a
                        // process crash cannot leave extracted text on disk.
                        check(file.delete())
                        worker.send(Message.obtain(null, 1).apply {
                            replyTo = replies
                            data = Bundle().apply {
                                putInt("threads", threads)
                                putString("source", source.path)
                                putString("crop", page.crop)
                                putInt("rotation", page.rotation)
                                putString("size", page.pageSize)
                                putString("fit", page.pageFit)
                                putDouble("width", page.pageWidthMm)
                                putDouble("height", page.pageHeightMm)
                                putParcelable("output", output)
                            }
                        })
                    }
                    withTimeoutOrNull(240_000) { done.await() } ?: throw OcrWorkerStopped()
                    val result = JSONObject(input.readText())
                    PageReading(parseRegions(result.getString("regions")), result.getLong("ms"),
                        result.getString("diagnostics"))
                }
            } finally { file.delete() }
        } catch (_: RemoteException) {
            throw OcrWorkerStopped(true)
        } finally { runCatching { context.unbindService(connection) } }
    }

// Each page has its own binding. Retain at most one CPU engine between nearby
// bindings in this process only. Never keep a Service, page, bitmap or Binder alive.
private object WorkerSessions {
    private const val IDLE_MS = 5_000L
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var engine: OcrEngine? = null
    private var eviction: Job? = null

    private fun release() {
        val previous = engine
        engine = null
        previous?.close()
    }

    suspend fun <T> use(app: Context, work: (OcrEngine) -> T): T = lock.withLock {
        currentCoroutineContext().ensureActive()
        eviction?.cancel()
        eviction = null
        var retain = false
        try {
            val active = engine ?: OcrEngine(app).apply { forceCpu = true }.also { engine = it }
            // OcrEngine reconfigures both native sessions when the per-page
            // thread budget changes, even when this instance is reused.
            val result = work(active)
            currentCoroutineContext().ensureActive()
            val manager = app.getSystemService(ActivityManager::class.java)
            retain = manager != null && !manager.isLowRamDevice &&
                !ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }.lowMemory
            result
        } finally {
            if (!retain) release()
            else eviction = cleanup.launch {
                delay(IDLE_MS)
                lock.withLock {
                    ensureActive()
                    release()
                }
            }
        }
    }
}

/** One bound CPU job at a time, in the private :page_ocr process. */
class PageOcrService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
        val reply = message.replyTo
        val request = message.data
        scope.launch {
            val job = currentCoroutineContext()
            val success = runCatching {
                @Suppress("DEPRECATION")
                val output = requireNotNull(request.getParcelable<ParcelFileDescriptor>("output"))
                ParcelFileDescriptor.AutoCloseOutputStream(output).bufferedWriter().use { writer ->
                    val source = File(requireNotNull(request.getString("source"))).canonicalFile
                    require(source.parentFile == cacheDir.canonicalFile && source.isFile)
                    val layout = PageLayout(requireNotNull(request.getString("size")), requireNotNull(request.getString("fit")),
                        request.getDouble("width"), request.getDouble("height"))
                    WorkerSessions.use(applicationContext) { engine ->
                        ImagePipeline(applicationContext).use { pipeline ->
                            val result = recognizeSnapshot(pipeline, engine, source, request.getString("crop").orEmpty(),
                                request.getInt("rotation"), layout, request.getInt("threads", 2)) { job.ensureActive() }
                            writer.write(JSONObject().put("regions", regionsJson(result.regions))
                                .put("ms", result.totalMs).put("diagnostics", result.diagnostics).toString())
                        }
                    }
                }
            }.isSuccess
            runCatching { reply.send(Message.obtain(null, if (success) 1 else 0)) }
        }
        true
    })

    override fun onBind(intent: Intent) = inbox.binder
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
