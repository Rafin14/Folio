@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.folio.scanner.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import dev.folio.scanner.data.*
import dev.folio.scanner.pdf.PdfQuality
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

internal fun imageShareIntent(context: Context, files: List<File>, names: List<String>): Intent {
    require(files.isNotEmpty() && files.size == names.size)
    val root = File(context.cacheDir, "shared-images").canonicalFile.toPath()
    val uris = ArrayList(files.mapIndexed { i, file ->
        require(file.canonicalFile.toPath().startsWith(root) && file.isFile)
        FileProvider.getUriForFile(context, "${context.packageName}.files", file, names[i])
    })
    return Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg").apply {
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single()) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        clipData = ClipData.newRawUri("Document images", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal suspend fun exportImages(context: Context, files: List<File>, names: List<String>, tree: Uri) = withContext(Dispatchers.IO) {
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    files.forEachIndexed { i, file ->
        ensureActive()
        val uri = requireNotNull(DocumentsContract.createDocument(context.contentResolver, parent, "image/jpeg", names[i])) { "Could not create exported image." }
        try { context.contentResolver.openOutputStream(uri, "w")!!.use { out -> file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) { ensureActive(); val count = input.read(buffer); if (count < 0) break; out.write(buffer, 0, count) }
        } } } catch(failure: Throwable) {
            withContext(NonCancellable) { runCatching { DocumentsContract.deleteDocument(context.contentResolver,uri) } }
            throw failure
        }
    }
}

// Keep the sheet underneath Android's chooser. Removing it during launch flashes the gallery.
@Composable
internal fun rememberShareChooser(sheet: SheetState, dismiss: () -> Unit): (Intent) -> Unit {
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(dismiss)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        scope.launch {
            sheet.hide()
            if (!sheet.isVisible) close()
        }
    }
    return { launcher.launch(it) }
}

@Composable
internal fun DocumentShareSheet(doc: Document, initialPages: List<Page>, model: LibraryViewModel, pageOnly: Boolean = false, dismiss: () -> Unit) {
    val context = LocalContext.current
    val busy by model.busy.collectAsStateWithLifecycle()
    val jobs by remember(doc.id) { model.pdfs.jobs(doc.id) }.collectAsStateWithLifecycle(emptyList())
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val chooser = rememberShareChooser(sheet, dismiss)
    val focus = LocalFocusManager.current
    var wholeDocument by rememberSaveable(doc.id) { mutableStateOf(false) }
    val full = if (wholeDocument) {
        remember(doc.id) { model.repository.dao.observePages(doc.id) }.collectAsStateWithLifecycle(null).value
    } else null
    val pages = full ?: initialPages
    val pageOnlyMode = pageOnly && full == null
    var selected by rememberSaveable(doc.id) { mutableStateOf(pages.map { it.id }) }
    var initialized by rememberSaveable(doc.id) { mutableStateOf(pages.isNotEmpty()) }
    val pageIds = remember(pages) { pages.map { it.id }.toSet() }
    LaunchedEffect(pageIds, wholeDocument, full == null) {
        if (wholeDocument && full == null) return@LaunchedEffect
        if (!initialized && pageIds.isNotEmpty()) {
            selected = pageIds.toList()
            initialized = true
        } else selected = selected.filter { it in pageIds }
    }
    val checkedIds = remember(selected) { selected.toSet() }
    var quality by rememberSaveable { mutableStateOf(PdfQuality.BALANCED) }
    var password by remember(doc.id) { mutableStateOf("") }
    // Only the user's intent survives recreation. Never put a secret in the saved state.
    var protectionRequested by rememberSaveable(doc.id) { mutableStateOf(false) }
    var exportError by rememberSaveable(doc.id) { mutableStateOf<String?>(null) }
    var imageJob by remember { mutableStateOf<Job?>(null) }
    var operation by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("") }
    var destination by rememberSaveable { mutableStateOf("") }
    val job = jobs.firstOrNull { "operation-$operation" in it.tags }
    val waiting = operation.isNotEmpty() && job?.state?.isFinished != true
    var preparing by remember { mutableStateOf<Job?>(null) }
    fun generate(action: String) {
        if (protectionRequested && password.isEmpty()) return
        val secret = password
        focus.clearFocus()
        exportError = null
        destination = ""
        mode = action
        preparing = model.run {
            operation = model.pdfs.start(doc.id, "generate", doc.title, quality = quality,
                password = secret, selectedPages = checkedIds)
        }
    }
    fun images(tree: Uri? = null) { imageJob=model.run {
        model.repository.cleanShareCache()
        val folder = File(context.cacheDir, "shared-images/${UUID.randomUUID()}")
        var shared = false
        try {
            val files = model.repository.snapshotImages(doc.id, folder, selected.toSet())
            val title = doc.title.replace(Regex("[\\/:*?\"<>|]"), "_")
            val names = pages.filter { it.id in checkedIds }.map { "$title - ${it.label().replace(Regex("[\\/:*?\"<>|]"), "_")}.jpg" }
            if (tree == null) {
                val intent = withContext(Dispatchers.IO) { imageShareIntent(context, files, names) }
                chooser(Intent.createChooser(intent, "Share document images"))
                shared = true
            } else {
                exportImages(context, files, names, tree)
                dismiss()
            }
        } finally { if (!shared) withContext(NonCancellable + Dispatchers.IO) { folder.deleteRecursively() } }
    } }
    val exportPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri == null) {
            operation = ""
            mode = ""
        } else {
            destination = uri.toString()
        }
    }
    val exportTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION); images(it) }
    }
    LaunchedEffect(job?.state, operation, destination) {
        if (job?.state == WorkInfo.State.SUCCEEDED) {
            val completed = operation
            try {
                if (mode == "exporting") { operation = ""; dismiss() }
                else {
                    val asset = model.pdfs.results(completed).single()
                    check(asset.documentId == doc.id && asset.protected == protectionRequested)
                    if (mode == "share") {
                        val intent = withContext(Dispatchers.IO) { pdfShareIntent(context, asset) }
                        chooser(Intent.createChooser(intent, "Share document PDF"))
                        mode = "sent"
                        operation = ""
                    }
                    else if (mode == "export") {
                        // The picker may recreate this activity. Resume from the finished asset only.
                        mode = "picker"
                        exportPdf.launch(doc.title + ".pdf")
                    } else if (mode == "picker" && destination.isNotEmpty()) {
                        val target = Uri.parse(destination)
                        withContext(Dispatchers.IO) {
                            context.contentResolver.takePersistableUriPermission(target, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                        operation = model.pdfs.start(doc.id, "export", doc.title, listOf(asset.id), destination = destination)
                        mode = "exporting"
                    }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                android.util.Log.e("Folio sharing", "PDF handoff failed", failure)
                exportError = "Could not send the PDF. Check storage access and try again."
                operation = ""
                mode = ""
            }
        }
    }
    val handedOff = mode == "sent"
    val canEdit = !busy && !handedOff && operation.isEmpty() && initialized && (!wholeDocument || full != null)
    val canShare = canEdit && selected.isNotEmpty()
    val needsPassword = protectionRequested && password.isEmpty()
    val passwordValid = !needsPassword && (password.isEmpty() || password.length in 4..64)
    val density = LocalDensity.current
    var controlsHeight by remember(density) { mutableIntStateOf(0) }
    val starting = busy && preparing?.isActive == true
    val scope = rememberCoroutineScope()
    FolioSheet(onDismissRequest = {
        preparing?.cancel()
        imageJob?.cancel()
        dismiss()
    }, sheetState = sheet, gesturesEnabled = !busy) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                ShareSheetHeading("Share or export", if (pageOnlyMode) pages.firstOrNull()?.label() ?: doc.title else doc.title)
                Text(if (selected.size == 1) "1 page selected" else "${selected.size} pages selected",
                    modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                ShareSection("PDF", Icons.Outlined.PictureAsPdf) {
                    // Preserve the controls' footprint throughout preparation and handoff.
                    Crossfade(starting || operation.isNotEmpty() || handedOff, animationSpec = tween(150), label = "Share preparation") { running ->
                        if (running) {
                            Column(Modifier.fillMaxWidth().heightIn(min = with(density) { controlsHeight.toDp() }),
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                                Text(when (job?.state) {
                                    WorkInfo.State.FAILED -> "PDF operation failed. Retry in PDF workspace."
                                    WorkInfo.State.CANCELLED -> "PDF operation cancelled"
                                    else -> when (mode) {
                                        "sent" -> "Opening share sheet…"
                                        "exporting" -> "Exporting PDF"
                                        else -> "Preparing PDF"
                                    }
                                })
                                val done = job?.progress?.getInt("done", 0) ?: 0
                                val total = job?.progress?.getInt("total", 0) ?: 0
                                if (waiting || starting) {
                                    if (total > 0) {
                                        LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                                        Text("$done of $total")
                                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                                    TextButton(onClick = {
                                        if (starting) preparing?.cancel()
                                        else job?.let { model.pdfs.work.cancelWorkById(it.id) }
                                    }, enabled = starting || job != null) { Text("Cancel PDF") }
                                } else if (job?.state == WorkInfo.State.FAILED || job?.state == WorkInfo.State.CANCELLED) {
                                    TextButton(onClick = { operation = "" }) { Text("Choose another action") }
                                }
                            }
                        } else Column(Modifier.onSizeChanged { controlsHeight = it.height },
                            verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("PDF quality", style = MaterialTheme.typography.labelLarge)
                            ShareQualityChoices(quality) { quality = it }
                            OutlinedTextField(
                                password, { password = it; protectionRequested = it.isNotEmpty() }, label = { Text("PDF password (optional)") },
                                leadingIcon = { Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp)) },
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                singleLine = true, isError = !passwordValid, modifier = Modifier.fillMaxWidth(),
                                supportingText = when {
                                    needsPassword -> { { Text("Re-enter the PDF password to continue.") } }
                                    !passwordValid -> { { Text("Use 4–64 characters.") } }
                                    else -> null
                                }
                            )
                            if (needsPassword) TextButton(onClick = { protectionRequested = false }) {
                                Text("Remove password protection")
                            }
                            exportError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            ShareActions("Share as PDF", "Export PDF", canShare && passwordValid,
                                share = { generate("share") }, export = { generate("export") })
                        }
                    }
                }
            }
            item {
                ShareSection("JPEG images", Icons.Outlined.Image) {
                    if (busy && imageJob?.isActive == true) {
                        TextButton(onClick = { imageJob?.cancel() }) { Text("Cancel preparation") }
                    } else ShareActions("Share as Images", "Export Images", canShare,
                        share = { images() }, export = { exportTree.launch(null) })
                }
            }
            item { Text("Pages", style = MaterialTheme.typography.titleMedium) }
            items(pages, key = { it.id }) { page ->
                val checked = page.id in checkedIds
                val fill by animateColorAsState(
                    if (checked) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = .66f)
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                    tween(160), label = "Share page selection"
                )
                Row(
                    Modifier.fillMaxWidth()
                        .background(fill, MaterialTheme.shapes.medium)
                        .toggleable(checked, enabled = canEdit, role = Role.Checkbox) {
                            selected = if (it) selected + page.id else selected - page.id
                        }.padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked, onCheckedChange = null)
                    PageThumbnail(page, model, "Share preview ${page.label()}", Modifier.size(32.dp, 42.dp))
                    Text(page.label(), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (pageOnlyMode) item {
                TextButton(onClick = {
                    initialized = false
                    wholeDocument = true
                }, enabled = canEdit) { Text("Share whole document") }
            }
            item {
                TextButton(onClick = { scope.launch { sheet.hide(); if (!sheet.isVisible) dismiss() } },
                    enabled = !busy) { Text("Close") }
            }
        }
    }
}

@Composable
internal fun ShareSheetHeading(title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
            Icon(Icons.Outlined.Share, null, Modifier.padding(12.dp).size(22.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun ShareSection(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    FolioGlassSurface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, raised = false) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShareQualityChoices(quality: PdfQuality, choose: (PdfQuality) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PdfQuality.entries.forEach { value ->
            FilterChip(selected = quality == value, onClick = { choose(value) }, label = {
                Text(when (value) {
                    PdfQuality.ORIGINAL -> "Original"
                    PdfQuality.BALANCED -> "Balanced"
                    PdfQuality.SMALL -> "Small"
                })
            })
        }
    }
    Text(when (quality) {
        PdfQuality.ORIGINAL -> "Full resolution"
        PdfQuality.BALANCED -> "Up to 2400 px per page"
        PdfQuality.SMALL -> "Up to 1600 px per page"
    }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareActions(shareLabel: String, exportLabel: String, enabled: Boolean, share: () -> Unit, export: () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = share, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(Icons.Outlined.Share, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(shareLabel)
        }
        OutlinedButton(onClick = export, enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(Icons.Outlined.Download, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(exportLabel)
        }
    }
}
