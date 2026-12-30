package dev.folio.scanner.pdfanalysis

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.WorkManager
import dev.folio.scanner.backup.hashFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object LayoutModel {
    const val PATH = "models/layout/PP-DocLayoutV3.onnx"
    const val SIZE = 130_502_049L
    const val SHA256 = "d24809294b2f9f1a9a2767043a64df2714b66e5be056887be2233d1117d784f6"
    const val SOURCE = "https://huggingface.co/alex-dinh/PP-DocLayoutV3-ONNX/resolve/" +
        "7952bce3e684c7aa90aa7bf47798e8efae3c0921/PP-DocLayoutV3.onnx"

    fun file(context: Context) = File(context.noBackupFilesDir, PATH)
    fun valid(file: File) = file.length() == SIZE && hashFile(file) == SHA256

    // Only the main app process owns downloads. Both startup and the installer
    // pass this barrier so a delayed startup task cannot delete a new transfer.
    private var checkedStaging = false

    @Synchronized fun cleanInterruptedDownload(context: Context) {
        if (checkedStaging) return
        File(file(context).path + ".writing").delete()
        checkedStaging = true
    }

    // Never expose partial or unverified bytes to the separate PDF inference process.
    fun install(input: InputStream, target: File, size: Long, sha256: String, progress: (Int) -> Unit) {
        val temp = File(target.path + ".writing")
        val digest = MessageDigest.getInstance("SHA-256")
        try {
            temp.outputStream().use { out ->
                val buffer = ByteArray(65536)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= size)
                    out.write(buffer, 0, n)
                    digest.update(buffer, 0, n)
                    progress((total * 100 / size).toInt())
                }
                require(total == size && digest.digest().joinToString("") { "%02x".format(it) } == sha256)
                out.fd.sync()
            }
            progress(100)
            if (!temp.renameTo(target)) throw IOException("Unable to install model")
        } finally {
            temp.delete()
        }
    }
}

internal sealed interface LayoutStatus {
    data object Checking : LayoutStatus
    data object Missing : LayoutStatus
    data object Ready : LayoutStatus
    data class Downloading(val percent: Int) : LayoutStatus
    data class Failed(val message: String) : LayoutStatus
}

/** Owned by the application-scoped PdfUtility. Only explicit user actions start a transfer. */
internal class LayoutModelStore(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val target by lazy { LayoutModel.file(context) }
    private val status = MutableStateFlow<LayoutStatus>(LayoutStatus.Checking)
    val state = status.asStateFlow()
    private var transfer: Job? = null
    private var connection: HttpsURLConnection? = null
    private val removalError = MutableStateFlow<String?>(null)
    val error = removalError.asStateFlow()
    val metered get() = context.getSystemService(ConnectivityManager::class.java).let {
        it.activeNetwork != null && it.isActiveNetworkMetered
    }

    init {
        scope.launch {
            // Earlier releases extracted their bundled copy to this same no-backup path.
            LayoutModel.cleanInterruptedDownload(context)
            status.value = try {
                when {
                    LayoutModel.valid(target) -> LayoutStatus.Ready
                    target.exists() -> {
                        target.delete()
                        LayoutStatus.Failed("The saved model is damaged. Download it again.")
                    }
                    else -> LayoutStatus.Missing
                }
            } catch (_: IOException) {
                LayoutStatus.Failed("Could not verify the saved model. Check storage and retry.")
            }
        }
    }

    @Synchronized fun download() {
        if (status.value != LayoutStatus.Missing && status.value !is LayoutStatus.Failed) return
        status.value = LayoutStatus.Downloading(0)
        try {
            context.startForegroundService(android.content.Intent(context, LayoutDownloadService::class.java))
        } catch (_: RuntimeException) {
            startFailed()
        }
    }

    @Synchronized fun startFailed() {
        if (transfer == null && status.value is LayoutStatus.Downloading)
            status.value = LayoutStatus.Failed("Android could not start the download. Reopen Folio and retry.")
    }

    @Synchronized fun beginTransfer(): Job? {
        if (status.value !is LayoutStatus.Downloading) return null
        transfer?.let { return it }
        val work = scope.launch {
            val result = try {
                target.parentFile!!.mkdirs()
                if (target.parentFile!!.usableSpace < LayoutModel.SIZE + 8L * 1024 * 1024) {
                    LayoutStatus.Failed("Free at least 140 MB of internal storage and retry.")
                } else {
                    val http = URL(LayoutModel.SOURCE).openConnection() as HttpsURLConnection
                    synchronized(this@LayoutModelStore) { connection = http }
                    try {
                        ensureActive()
                        http.connectTimeout = 15000
                        http.readTimeout = 20000
                        http.useCaches = false
                        http.setRequestProperty("Accept-Encoding", "identity")
                        if (http.responseCode != 200 || http.url.protocol != "https") throw IOException()
                        require(http.contentLengthLong == -1L || http.contentLengthLong == LayoutModel.SIZE)
                        http.inputStream.use { input ->
                            LayoutModel.install(input, target, LayoutModel.SIZE, LayoutModel.SHA256) {
                                ensureActive()
                                status.value = LayoutStatus.Downloading(it)
                            }
                        }
                        LayoutStatus.Ready
                    } finally {
                        http.disconnect()
                    }
                }
            } catch (_: CancellationException) {
                LayoutStatus.Missing
            } catch (_: IllegalArgumentException) {
                LayoutStatus.Failed("The model failed verification. Please retry the download.")
            } catch (_: Exception) {
                LayoutStatus.Failed("Download interrupted. Check your connection and storage, then retry.")
            }
            synchronized(this@LayoutModelStore) {
                connection = null
                transfer = null
                status.value = if (!isActive && result != LayoutStatus.Ready) LayoutStatus.Missing else result
            }
        }
        transfer = work
        return work
    }

    @Synchronized fun cancel() {
        val job = transfer
        if (job == null) {
            if (status.value is LayoutStatus.Downloading) status.value = LayoutStatus.Missing
            return
        }
        // A queued coroutine may be cancelled before its body gets to run.
        job.invokeOnCompletion {
            synchronized(this) {
                if (transfer === job) {
                    transfer = null
                    status.value = LayoutStatus.Missing
                }
            }
        }
        job.cancel()
        connection?.let { scope.launch { it.disconnect() } }
    }

    fun remove() {
        if (!status.compareAndSet(LayoutStatus.Ready, LayoutStatus.Checking)) return
        removalError.value = null
        scope.launch {
            try {
                val jobs = WorkManager.getInstance(context).getWorkInfosByTag("pdf-analysis").get()
                when {
                    jobs.any { !it.state.isFinished } -> removalError.value = "Wait for PDF analysis to finish, then retry."
                    target.exists() && !target.delete() -> removalError.value = "Could not remove the model. Please retry."
                    else -> status.value = LayoutStatus.Missing
                }
            } catch (_: Exception) {
                removalError.value = "Could not check active PDF jobs. Please retry."
            } finally {
                status.compareAndSet(LayoutStatus.Checking, LayoutStatus.Ready)
            }
        }
    }
}
