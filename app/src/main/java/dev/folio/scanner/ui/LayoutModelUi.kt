package dev.folio.scanner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewQuilt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.folio.scanner.pdfanalysis.LayoutModelStore
import dev.folio.scanner.pdfanalysis.LayoutStatus

@Composable
internal fun LayoutModelSettings(store: LayoutModelStore) {
    val status by store.state.collectAsStateWithLifecycle()
    val error by store.error.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    FolioPanel {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.AutoMirrored.Outlined.ViewQuilt, null, tint = MaterialTheme.colorScheme.primary)
                Text("Layout-aware OCR", style = MaterialTheme.typography.titleMedium)
            }
            Text("Detects page regions for PDF text, figure extraction and Word conversion.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (val current = status) {
                LayoutStatus.Ready -> {
                    Text("Installed · 130.5 MB", color = MaterialTheme.colorScheme.primary)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    OutlinedButton({ removing = true }) { Text("Remove model") }
                }
                LayoutStatus.Checking -> Text("Checking model…")
                is LayoutStatus.Downloading -> {
                    TransferProgress(current.percent)
                    TextButton(store::cancel) { Text("Cancel download") }
                }
                else -> {
                    if (current is LayoutStatus.Failed) Text(current.message, color = MaterialTheme.colorScheme.error)
                    FilledTonalButton({ prompt = true }) { Text("Download model · 130.5 MB") }
                }
            }
        }
    }
    if (prompt) LayoutDownloadDialog(store, { prompt = false }, { prompt = false })
    if (removing) FolioDialog(
        onDismissRequest = { removing = false },
        title = { Text("Remove layout model?") },
        text = { Text("Free 130.5 MB. Documents and recognized text stay on this device. You can download the model again anytime.") },
        confirmButton = { TextButton({ removing = false; store.remove() }) { Text("Remove") } },
        dismissButton = { TextButton({ removing = false }) { Text("Cancel") } }
    )
}

@Composable
private fun TransferProgress(percent: Int) {
    Text("Downloading · $percent%")
    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
}

@Composable
internal fun LayoutDownloadDialog(store: LayoutModelStore, dismiss: () -> Unit, ready: () -> Unit) {
    val status by store.state.collectAsStateWithLifecycle()
    val current = status
    var metered by remember(store, current is LayoutStatus.Failed) { mutableStateOf(store.metered) }
    if (current == LayoutStatus.Ready) {
        LaunchedEffect(Unit) { ready() }
        return
    }
    FolioDialog(
        onDismissRequest = dismiss,
        title = { Text("Layout-aware OCR") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (current) {
                    LayoutStatus.Checking -> Text("Checking model…")
                    is LayoutStatus.Downloading -> {
                        TransferProgress(current.percent)
                        Text("You can leave this screen. Follow the download in Settings → Text recognition.")
                    }
                    else -> {
                        Text("Download PP-DocLayoutV3 from Hugging Face (130.5 MB) for layout analysis, figures and Word conversion?")
                        Text("Your documents stay on this device. Scans and Full Page OCR work without this download.")
                        if (metered) Text("This connection may use mobile data.", color = MaterialTheme.colorScheme.primary)
                        if (current is LayoutStatus.Failed) Text(current.message, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            if (current is LayoutStatus.Downloading) {
                TextButton(dismiss) { Text("Hide") }
            } else if (current != LayoutStatus.Checking) {
                Button(onClick = {
                    // A switch from Wi-Fi while this dialog was open needs fresh consent.
                    if (!metered && store.metered) metered = true else store.download()
                }) { Text(if (current is LayoutStatus.Failed) "Retry" else "Download") }
            }
        },
        dismissButton = {
            TextButton({
                if (current is LayoutStatus.Downloading) store.cancel()
                dismiss()
            }) { Text(if (current is LayoutStatus.Downloading) "Cancel download" else "Cancel") }
        }
    )
}
