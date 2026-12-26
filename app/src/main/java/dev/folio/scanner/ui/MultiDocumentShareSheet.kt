@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.folio.scanner.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import dev.folio.scanner.data.Document
import dev.folio.scanner.pdf.PdfQuality

/** Uses the same durable PDF jobs and FileProvider as single-document sharing. */
@Composable
internal fun MultiDocumentShareSheet(documents:List<Document>,model:LibraryViewModel,dismiss:()->Unit) {
    val context=LocalContext.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val chooser = rememberShareChooser(sheet, dismiss)
    var preparation by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var combined by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable { mutableStateOf("Combined document") }
    var quality by rememberSaveable { mutableStateOf(PdfQuality.BALANCED) }
    var operations by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var error by remember { mutableStateOf("") }
    var handoffAttempt by remember { mutableIntStateOf(0) }
    val owner=documents.first()
    val jobs by remember(owner.id) { model.pdfs.jobs(owner.id) }.collectAsStateWithLifecycle(emptyList())
    // Separate files have separate owners; watch all workers without starting a second job system.
    val allJobs by remember { model.pdfs.work.getWorkInfosByTagFlow("folio-pdf-share") }.collectAsStateWithLifecycle(emptyList())
    val observed=jobs+allJobs
    val requested=operations.map { id -> observed.firstOrNull { "operation-$id" in it.tags } }
    val expected=if(combined) 1 else documents.size
    val busy by model.busy.collectAsStateWithLifecycle()
    fun cancel() { preparation?.cancel(); requested.filterNotNull().filter { !it.state.isFinished }.forEach { model.pdfs.work.cancelWorkById(it.id) }; dismiss() }
    LaunchedEffect(operations,observed,handoffAttempt) {
        if(operations.size!=expected || requested.any { it?.state!=WorkInfo.State.SUCCEEDED }) return@LaunchedEffect
        try {
            val assets=operations.flatMap { model.pdfs.results(it) }
            check(assets.size==expected)
            val intent = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pdfShareIntent(context, assets) }
            chooser(Intent.createChooser(intent, "Share Folio documents"))
            operations=emptyList()
        } catch(cancel:kotlinx.coroutines.CancellationException) { throw cancel }
        catch(failure:Exception) { error="Could not open sharing. Retry sharing the prepared PDFs." }
    }
    FolioSheet(onDismissRequest=::cancel, sheetState = sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            ShareSheetHeading("Share ${documents.size} documents", documents.joinToString(" → ") { it.title })
            if(operations.isEmpty()) {
                ShareSection("PDF files", Icons.Outlined.PictureAsPdf) {
                    FilterChip(!combined,{ combined=false },label={ Text("Share as multiple documents") })
                    FilterChip(combined,{ combined=true },label={ Text("Share as one document") })
                    Text(if (combined) "Combine documents in the order shown above." else "Share one PDF per document.",
                        style = MaterialTheme.typography.bodySmall)
                    androidx.compose.animation.AnimatedVisibility(combined) {
                        OutlinedTextField(title,{ title=it },label={ Text("PDF name") },singleLine=true,modifier=Modifier.fillMaxWidth())
                    }
                    Text("PDF quality", style = MaterialTheme.typography.labelLarge)
                    ShareQualityChoices(quality) { quality = it }
                }
            } else {
                val complete=requested.count { it?.state==WorkInfo.State.SUCCEEDED }
                Text("$complete of $expected PDFs prepared")
                requested.filterNotNull().filter { !it.state.isFinished }.forEach { work ->
                    val done=work.progress.getInt("done",0); val total=work.progress.getInt("total",0)
                    if(total>0) { LinearProgressIndicator(progress={ done.toFloat()/total },modifier=Modifier.fillMaxWidth()); Text("$done of $total pages") }
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                requested.filterNotNull().filter { it.state==WorkInfo.State.FAILED || it.state==WorkInfo.State.CANCELLED }.forEach { work ->
                    Text("PDF preparation failed or was cancelled.")
                    TextButton(onClick={ preparation = model.run { model.pdfs.retry(operations.first { "operation-$it" in work.tags }) } }) { Text("Retry PDF") }
                }
            }
            if(error.isNotEmpty()) { Text(error,color=MaterialTheme.colorScheme.error); TextButton(onClick={ error=""; handoffAttempt++ }) { Text("Retry sharing") } }
            if(documents.any { it.pageCount==0 }) Text("Choose documents containing pages.",color=MaterialTheme.colorScheme.error)
            if(operations.size<expected) Button(onClick={ preparation = model.run {
                if(combined) operations=listOf(model.pdfs.start(owner.id,"generate",title,quality=quality,sourceDocuments=documents.map { it.id }))
                else documents.drop(operations.size).forEach { doc -> operations=operations+model.pdfs.start(doc.id,"generate",doc.title,quality=quality) }
            } },enabled=!busy && documents.all { it.pageCount>0 } && (!combined || title.isNotBlank()),modifier=Modifier.fillMaxWidth()) { Text(if (busy) "Preparing PDFs…" else if(operations.isEmpty()) "Prepare and share" else "Continue preparation") }
            TextButton(onClick=::cancel) { Text(if(operations.isEmpty()) "Cancel" else "Cancel preparation") }
        }
    }
}
