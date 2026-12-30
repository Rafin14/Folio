package dev.folio.scanner.pdfanalysis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.MainActivity
import dev.folio.scanner.R
import dev.folio.scanner.pdf.PdfWorkerDependencies

/** Keeps the user-requested model transfer active when Android caches the activity. */
class LayoutDownloadService : Service() {
    private val store by lazy {
        EntryPointAccessors.fromApplication(applicationContext, PdfWorkerDependencies::class.java)
            .utility().layoutModel
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == CANCEL) {
            store.cancel()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW)
        )
        val cancel = PendingIntent.getService(this, 0,
            Intent(this, LayoutDownloadService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_folio)
            .setContentTitle("Downloading layout model")
            .setContentText("Folio · 130.5 MB")
            .setContentIntent(open)
            .setOngoing(true)
            .setProgress(0, 0, true)
            .addAction(0, "Cancel", cancel)
            .build()
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, 21601, notification, type)
        } catch (_: RuntimeException) {
            store.startFailed()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A cancellation may have arrived before Android started the service.
        val transfer = store.beginTransfer()
        if (transfer == null) stopSelf(startId)
        else transfer.invokeOnCompletion { stopSelf(startId) }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        store.cancel()
        stopSelf(startId)
    }

    private companion object {
        const val CHANNEL = "model-downloads"
        const val CANCEL = "dev.folio.scanner.CANCEL_LAYOUT_DOWNLOAD"
    }
}
