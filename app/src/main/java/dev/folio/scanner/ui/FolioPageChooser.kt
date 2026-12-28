package dev.folio.scanner.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.folio.scanner.data.*
import dev.folio.scanner.pdf.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class FolioSource { ANY, PDF, SCANS }

private fun pageCountLabel(count: Int) = if (count == 1) "1 page" else "$count pages"

/** One compact read-only library browser, with single-page or ordered multi-page selection. */
@Composable
internal fun FolioPageChooser(model:LibraryViewModel,single:Boolean,dismiss:()->Unit,source: FolioSource = FolioSource.ANY,selectDocument:((String)->Unit)?=null,accept:(List<FolioPageChoice>)->Unit) {
    val choosingDocument=selectDocument!=null
    val library by model.state.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val pdfOnly = source == FolioSource.PDF
    val documents = remember(library.documents, source) {
        library.documents.filter { doc ->
            when (source) {
                FolioSource.PDF -> doc.importedPdf
                FolioSource.SCANS -> !doc.importedPdf && doc.pageCount > 0
                FolioSource.ANY -> doc.pageCount > 0
            }
        }
    }
    val allPages by produceState<List<Page>?>(null, documents, choosingDocument) {
        if (choosingDocument || documents.isEmpty()) {
            value = emptyList()
        } else {
            val ids = documents.mapTo(hashSetOf()) { it.id }
            value = withContext(Dispatchers.IO) {
                model.repository.dao.allPages().filter { it.trashedAt == null && it.documentId in ids }
            }
        }
    }
    val pages = allPages.orEmpty()
    val byDocument = remember(pages) { pages.groupBy { it.documentId } }
    val byId = remember(pages) { pages.associateBy { it.id } }
    var selectedDocument by rememberSaveable { mutableStateOf("") }
    var documentId by rememberSaveable { mutableStateOf("") }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val selected=selectedIds.mapNotNull { id -> byId[id]?.let { FolioPageChoice(it.documentId,id) } }
    val document=documents.find { it.id==documentId }
    val windowHeight=LocalWindowInfo.current.containerSize.height
    val maximumHeight=with(LocalDensity.current) { windowHeight.toDp()*.76f }
    // Back is dispatched to the dialog window before the activity. Keep selections
    // when stepping back to the document grid and reserve Close for exiting directly.
    Dialog(onDismissRequest = {
        if (!busy) {
            if (documentId.isNotEmpty()) documentId = "" else dismiss()
        }
    }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FolioWindowBlur()
        Surface(Modifier.widthIn(max=620.dp).fillMaxWidth(.90f).heightIn(max=maximumHeight),shape=MaterialTheme.shapes.large,
            color=MaterialTheme.colorScheme.surfaceContainer.copy(alpha=LocalFolioBlur.current.opacity(.97f,.85f)),
            border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=.65f)),tonalElevation=2.dp) {
            Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    if(documentId.isNotEmpty()) IconButton(onClick={ documentId="" }, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back to Folio documents") }
                    Text(document?.title ?: if(choosingDocument) (if(pdfOnly) "Folio PDFs" else "Folio Documents") else if(single) "Choose Folio page" else "Generate PDF",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
                    IconButton(onClick=dismiss,enabled=!busy) { Icon(Icons.Outlined.Close,"Close Folio selection") }
                }
                Text(if(choosingDocument) (if(pdfOnly) "Select a PDF to continue." else "Select a document to continue.") else if(single) "Choose one page. Folio keeps the original." else "Check a document for all pages, or open it to choose pages. Numbers show PDF order.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(allPages==null) LinearProgressIndicator(Modifier.fillMaxWidth())
                val visible = if (choosingDocument) documents else documents.filter { it.id in byDocument }
                LazyVerticalGrid(GridCells.Adaptive(120.dp),Modifier.weight(1f,fill=false),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    if(allPages!=null && visible.isEmpty()) item(span={ GridItemSpan(maxLineSpan) }) { Text(if(choosingDocument) (if(pdfOnly) "No PDFs available. Import a PDF from Home." else "No documents with pages available.") else if (source == FolioSource.SCANS) "No scans or images in Folio yet. Scan a page or select files from storage." else "No pages available",Modifier.padding(vertical=24.dp)) }
                    if(documentId.isEmpty()) items(visible,key={ it.id }) { doc ->
                        val docPages=byDocument[doc.id].orEmpty().sortedBy { it.position }
                        val count=docPages.count { it.id in selectedIds }; val whole=if(choosingDocument) selectedDocument==doc.id else count==docPages.size
                        Column(Modifier.semantics { this.selected=whole }) {
                            Surface(onClick={ if(choosingDocument) selectedDocument=doc.id else documentId=doc.id },shape=MaterialTheme.shapes.small,color=if(whole) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,border=BorderStroke(if(whole) 2.dp else 1.dp,if(whole) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),modifier=Modifier.semantics { contentDescription="Open Folio document ${doc.title}"; this.selected=whole }) {
                                Box {
                                    if(choosingDocument) DocumentCover(doc,model,Modifier.fillMaxWidth().aspectRatio(.78f).padding(4.dp))
                                    else PageThumbnail(docPages.first(),model,"Document cover ${doc.title}",Modifier.fillMaxWidth().aspectRatio(.78f).padding(4.dp))
                                    if(doc.importedPdf) PdfBadge(Modifier.align(Alignment.BottomStart).padding(8.dp))
                                    if(whole) Surface(Modifier.align(Alignment.TopEnd).padding(6.dp),shape=MaterialTheme.shapes.small,color=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary) {Text("✓",Modifier.padding(8.dp))}
                                }
                            }
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                if(!single && !choosingDocument) Checkbox(whole,{ checked -> selectedIds=if(checked) selectedIds+docPages.map { it.id }.filter { it !in selectedIds } else selectedIds-docPages.map { it.id }.toSet() },Modifier.semantics { contentDescription="Select whole document ${doc.title}" })
                                Column(Modifier.weight(1f)) { Text(doc.title,Modifier.clickable { if(choosingDocument) selectedDocument=doc.id else documentId=doc.id },style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis); Text(if(choosingDocument) pageCountLabel(doc.pageCount) else if(count==0 || docPages.size==1) pageCountLabel(docPages.size) else if(whole) "All ${docPages.size} pages" else pageCountLabel(count)+" selected",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                        }
                    } else items(byDocument[documentId].orEmpty().sortedBy { it.position },key={ it.id }) { page ->
                        val position=selected.indexOfFirst { it.pageId==page.id }; val checked=position>=0
                        Column(Modifier.semantics { this.selected=checked }) {
                            Surface(onClick={ selectedIds=togglePageChoice(selected,FolioPageChoice(page.documentId,page.id),single).map { it.pageId } },shape=MaterialTheme.shapes.small,color=if(checked) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,border=BorderStroke(if(checked) 2.dp else 1.dp,if(checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),modifier=Modifier.semantics { contentDescription="Choose Folio ${page.label()}"; this.selected=checked }) {
                                Box {
                                    PageThumbnail(page,model,"Folio thumbnail ${page.label()}",Modifier.fillMaxWidth().aspectRatio(.78f).padding(4.dp))
                                    if(checked) Surface(Modifier.align(Alignment.TopEnd).padding(6.dp).semantics { contentDescription="Selection order ${position+1}" },shape=MaterialTheme.shapes.small,color=MaterialTheme.colorScheme.primary,contentColor=MaterialTheme.colorScheme.onPrimary) { Text("${position+1}",Modifier.padding(horizontal=10.dp,vertical=6.dp),style=MaterialTheme.typography.labelLarge) }
                                }
                            }
                            Text(page.label(),Modifier.padding(top=6.dp),style=MaterialTheme.typography.titleSmall,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
                HorizontalDivider(color=MaterialTheme.colorScheme.outlineVariant.copy(alpha=.6f))
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(if(choosingDocument) (if(selectedDocument.isEmpty()) (if(pdfOnly) "Select a PDF" else "Select a document") else if(pdfOnly) "1 PDF selected" else "1 document selected") else pageCountLabel(selected.size)+" selected",Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
                    Button(onClick={ if(choosingDocument) selectDocument?.invoke(selectedDocument) else accept(selected) },enabled=!busy && (if(choosingDocument) visible.any { it.id == selectedDocument } else selected.isNotEmpty() && selected.size<=500),modifier=Modifier.heightIn(min=48.dp)) { Text(if(choosingDocument) (if(pdfOnly) "Open PDF" else "Use document") else if(single) "Use selected page" else "Continue") }
                }
                if(selected.size>500) Text("Select at most 500 pages.",color=MaterialTheme.colorScheme.error)
            }
        }
    }
}
