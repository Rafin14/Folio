@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.folio.scanner.ui

import android.graphics.Bitmap
import android.util.LruCache
import android.content.Intent
import android.content.ClipData
import android.print.PrintManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.folio.scanner.pdf.FolioPrintAdapter
import dev.folio.scanner.pdf.printAttributes
import dev.folio.scanner.pdf.pdfFileStem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.outlined.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.folio.scanner.pdf.UtilityPage
import dev.folio.scanner.data.Page
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private data class PdfPreviewKey(val session: String, val page: UtilityPage)
private val pdfPreviews = object : LruCache<PdfPreviewKey, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: PdfPreviewKey, value: Bitmap) = value.allocationByteCount
}

internal fun cachedPdfGalleryPreview(session: String, page: UtilityPage): Bitmap? =
    pdfPreviews.get(PdfPreviewKey(session, page))

/** Browse the existing temporary PDF copy, without creating Room documents or pages. */
@Composable
internal fun PdfPageGallery(id:String,pages:List<UtilityPage>,title:String,managed:Boolean,
    model:LibraryViewModel,selectedPage:Int,back:()->Unit,saveToFolio:(()->Unit)?=null,saving:Boolean=false,importSaved:Boolean=false,reordered:(List<UtilityPage>)->Unit={},searchMatch:Boolean=false,sourcePages:List<Page> = emptyList(),galleryReady:()->Unit = {},openPage:(Int)->Unit) {
    val context=LocalContext.current
    val preferences=remember { context.getSharedPreferences("appearance",0) }
    var grid by rememberSaveable { mutableStateOf(preferences.getBoolean("pdfGalleryGrid",true)) }
    var selectedIds by rememberSaveable(id) {mutableStateOf(emptyList<String>())}
    var menu by remember {mutableStateOf(false)}
    var pageMenu by remember(id) { mutableStateOf<String?>(null) }
    var filterIds by rememberSaveable(id) { mutableStateOf<List<String>?>(null) }
    var keepSelected by rememberSaveable(id) { mutableStateOf(false) }
    var movingPage by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var exportIds by rememberSaveable {mutableStateOf(emptyList<String>())}
    var message by remember {mutableStateOf("")}
    val busy by model.busy.collectAsStateWithLifecycle()
    val available = remember(pages) { pages.mapTo(HashSet<String>(pages.size)) { it.id } }
    val selection = remember(available, selectedIds) {
        selectedIds.filterTo(linkedSetOf()) { it in available }
    }
    fun toggle(key: String) {
        selectedIds = if (key in selection) selection.toList() - key else selection.toList() + key
    }
    val destination=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) {uri ->if(uri!=null) model.run {
        val file=model.utility.snapshotEdited(id,exportIds.takeIf {it.isNotEmpty()}?.toSet())
        try {withContext(Dispatchers.IO) {model.utility.publishOutput(file,uri)};message="PDF export verified"} finally {file.delete()}
    }}
    fun output(print:Boolean) {val ids=selection.takeIf {it.isNotEmpty()};model.run {
        val file=model.utility.snapshotEdited(id,ids)
        var handedOff=false
        try {
            if(print) context.getSystemService(PrintManager::class.java).print(title,FolioPrintAdapter(file,title),printAttributes(file))
            else {val uri=FileProvider.getUriForFile(context,"${context.packageName}.files",file,pdfFileStem(title)+".pdf")
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM,uri).apply {clipData=ClipData.newRawUri("Folio PDF",uri)}.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),"Share PDF"))}
            handedOff=true
        } finally {if(!handedOff) file.delete()}
    }}
    val rendering=remember(id) {Mutex()}
    var ordered by remember(id,pages) {mutableStateOf(pages)}
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = selectedPage.coerceAtLeast(0))
    val activePage = pages.getOrNull(selectedPage)?.id
    val originalOrder = remember(ordered) { ordered.sortedBy(UtilityPage::source) }
    fun updateOrder(newOrder: List<UtilityPage>) {
        model.run {
            withContext(Dispatchers.IO) { model.utility.updatePages(id, newOrder) }
            ordered = newOrder
            reordered(newOrder)
        }
    }
    // UtilityPage.source is one-based and stable across reordering. A changed
    // page must go through the editor renderer so ink and replacements survive.
    fun stored(page: UtilityPage): Page? =
        if (page.unchangedSource) sourcePages.getOrNull(page.source - 1) else null

    fun cached(page: UtilityPage): Bitmap? = cachedPdfGalleryPreview(id, page)
        ?: stored(page)?.let { ThumbnailCache.peek(it.thumbnailUri) }

    suspend fun load(page: UtilityPage): Bitmap? {
        cached(page)?.let { return it }
        val key = PdfPreviewKey(id, page)
        return try {
            stored(page)?.let { source ->
                ThumbnailCache.load(source, model.repository)?.let { return it }
            }
            rendering.withLock {
                pdfPreviews.get(key) ?: model.utility.galleryPreview(id, page).also { pdfPreviews.put(key, it) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { null }
    }
    val window = previewWindow(grid, minCell = 150, gap = 12, listHeight = 148)
    val firstPreviews = initialViewportPreviews(id, ordered, window,
        target = { items ->
            if (searchMatch || selectedPage > 0) items.indexOfFirst { it.id == activePage }
            else gridState.firstVisibleItemIndex
        },
        layoutReady = { gridState.layoutInfo.visibleItemsInfo.isNotEmpty() },
        beforeLoad = { if (it >= 0 && (searchMatch || selectedPage > 0) && gridState.firstVisibleItemIndex != it) gridState.requestScrollToItem(it) },
        cached = ::cached,
        load = ::load)
    if (firstPreviews.ready) SideEffect { galleryReady() }
    filterIds?.let { ids ->
        PdfFilters(id, ordered, ids.toSet(), model.utility, { filterIds = null }) { result ->
            filterIds = null
            if (result != ordered) updateOrder(result)
            selectedIds = emptyList()
        }
    }
    if (keepSelected) FolioDialog(
        onDismissRequest = { keepSelected = false },
        title = { Text("Keep only selected pages?") },
        text = { Text("Import ${selection.size} of ${ordered.size} pages. Your original PDF stays unchanged.") },
        confirmButton = { Button(onClick = {
            keepSelected = false
            updateOrder(ordered.filter { it.id in selection })
            selectedIds = emptyList()
        }, enabled = !busy && selection.isNotEmpty()) { Text("Keep selected") } },
        dismissButton = { TextButton({ keepSelected = false }) { Text("Cancel") } }
    )
    movingPage?.let { key ->
        val index = ordered.indexOfFirst { it.id == key }
        if (index >= 0) MovePageDialog(index + 1, ordered.size, { movingPage = null }) { destination ->
            val moves = ordered.toMutableList()
            moves.add(destination - 1, moves.removeAt(index))
            movingPage = null
            updateOrder(moves)
        }
    }
    BackHandler {if(selection.isNotEmpty()) selectedIds=emptyList() else if(!busy && !saving) back()}
    val backdrop = rememberGalleryBackdrop(gridState)
    val importing = saveToFolio != null
    val pageDetails = (if (pages.size == 1) "1 page" else "${pages.size} pages") +
        " · " + when {
            importing -> "Import PDF"
            managed -> "Folio PDF"
            else -> "Device PDF"
        }
    Scaffold(topBar = {
        DocumentGlassHeader(backdrop) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                Column {
                    FolioTopBar(title = {
                        DocumentBarTitle(title, if (selection.isEmpty()) null else "${selection.size} selected")
                    }, expandedHeight = documentBarHeight(), transparent = true, navigationIcon = {
                        IconButton(onClick = { if (selection.isNotEmpty()) selectedIds = emptyList() else back() },
                            enabled = !saving && !busy) {
                            Icon(if (selection.isEmpty()) Icons.AutoMirrored.Filled.ArrowBack else Icons.Outlined.Close,
                                if (selection.isEmpty()) "Back" else "Clear PDF selection")
                        }
                    }, actions = {
                        IconButton(onClick = { grid = !grid; preferences.edit { putBoolean("pdfGalleryGrid", grid) } },
                            enabled = !busy) {
                            Icon(if (grid) Icons.AutoMirrored.Filled.List else Icons.Outlined.GridView, if (grid) "List view" else "Grid view")
                        }
                        FolioOverflowButton("PDF gallery menu", { menu = true }, enabled = !busy)
                    })
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(pageDetails, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (importSaved) Text("Saved to Folio", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary)
                        else if (importing && selection.isEmpty() && LocalDensity.current.fontScale < 1.4f) Text("Tap a page to edit", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        FolioOverflowMenu(menu,{menu=false},"PDF pages") {
            if (selection.isEmpty() && ordered != originalOrder) {
                FolioMenuItem("Reset to original page order", enabled = !busy && !saving, onClick = {
                    updateOrder(originalOrder)
                    menu = false
                })
                MenuSeparator()
            }
            if (!importing) FolioMenuItem("Filters", enabled = !busy, onClick = {
                menu = false
                filterIds = selection.toList()
            })
            FolioMenuItem(label="Select all pages",onClick={selectedIds=pages.map {it.id};menu=false})
            FolioMenuItem(label="Clear selection",enabled=selection.isNotEmpty(),onClick={selectedIds=emptyList();menu=false})
        }
    },bottomBar={FolioActionTray(Modifier.navigationBarsPadding(), backdrop) {
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(message.isNotEmpty()) Text(message,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.primary)
        if (importing) {
            val active = !busy && !saving
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { filterIds = selection.toList() }, enabled = active,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp), contentPadding = PaddingValues(8.dp)) {
                    Icon(Icons.Outlined.Tune, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Filters")
                }
                if (selection.isEmpty()) {
                    Button(onClick = { saveToFolio?.invoke() }, enabled = active,
                        modifier = Modifier.weight(1.5f).heightIn(min = 48.dp), contentPadding = PaddingValues(8.dp)) {
                        Text(if (saving) "Saving…" else "Save to Folio")
                    }
                } else {
                    FilledTonalButton(onClick = {
                        updateOrder(ordered.map { if (it.id in selection) it.rotated() else it })
                        selectedIds = emptyList()
                    }, enabled = active, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(6.dp)) { Text("Rotate") }
                    if (selection.size < pages.size) FilledTonalButton(onClick = { keepSelected = true },
                        enabled = active, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(6.dp)) { Text("Keep only") }
                    else TextButton({ selectedIds = emptyList() }, enabled = active, modifier = Modifier.weight(1f)) { Text("Done") }
                }
            }
        } else BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val columns = when {
                maxWidth >= 270.dp * fontScale -> 3
                maxWidth >= 160.dp * fontScale -> 2
                else -> 1
            }
            val padding = PaddingValues(horizontal = 6.dp, vertical = 5.dp)
            val secondary = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = .88f),
                contentColor = MaterialTheme.colorScheme.onSurface
            )
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                FilledTonalButton(onClick={output(true)},enabled=!busy && !saving,
                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=padding) {
                    Icon(Icons.Outlined.Print,null,Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Print")
                }
                OutlinedButton(onClick={output(false)},enabled=!busy && !saving,
                    modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=padding,colors=secondary) {
                    Icon(Icons.Outlined.Share,null,Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Share")
                }
                OutlinedButton(onClick={message="";exportIds=selection.toList();destination.launch(pdfFileStem(title)+if(selection.isEmpty()) ".pdf" else " selected.pdf")},
                    enabled=!busy && !saving,modifier=Modifier.weight(1f).heightIn(min=48.dp),contentPadding=padding,colors=secondary) {
                    Icon(Icons.Outlined.SaveAlt,null,Modifier.size(18.dp)); Spacer(Modifier.width(5.dp)); Text("Export")
                }
            }
        }
    }}) {padding ->
        if (searchMatch && !firstPreviews.ready) DestinationLoading("Loading PDF pages", Modifier.fillMaxSize().padding(padding))
        else ReorderablePageGrid(
            gridState, remember(ordered) { ordered.map { it.id } }, padding.calculateBottomPadding(),
            Modifier.fillMaxSize().dockContentPadding(padding, true, underHeader = true)
                .then(backdrop?.source ?: Modifier).padding(horizontal = 16.dp),
            enabled = selection.isEmpty() && !busy,
            topOverlay = padding.calculateTopPadding(),
            drop = { order ->
                updateOrder(order.map { key -> ordered.first { it.id == key } })
            },
            preview = { key ->
                ordered.firstOrNull { it.id == key }?.let { page ->
                    val bitmap by produceState(cached(page), id, page) {
                        if (value == null) value = load(page)
                    }
                    bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize()) }
                }
            }
        ) { dragging, target ->
            LazyVerticalGrid(if(grid) GridCells.Adaptive(150.dp) else GridCells.Fixed(1), Modifier.fillMaxSize().semantics { contentDescription="PDF page gallery" }, state=gridState,
                contentPadding=PaddingValues(top=padding.calculateTopPadding()+16.dp,bottom=padding.calculateBottomPadding()+12.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                itemsIndexed(ordered,key={_,page -> page.id}) {index,page ->
                var failed by remember(id,page) {mutableStateOf(false)}
                val prepared = firstPreviews.bitmaps?.get(page) ?: if (firstPreviews.ready) cached(page) else null
                val loaded by key(id, page) {
                    produceState<Bitmap?>(prepared, firstPreviews.ready) {
                        if (firstPreviews.ready && value == null) {
                            value = prepared ?: if (firstPreviews.bitmaps?.containsKey(page) == true) null
                                else load(page)
                            failed = value == null
                        }
                    }
                }
                val image = prepared ?: loaded
                val checked=page.id in selection
                val selected=checked || searchMatch && selection.isEmpty() && page.id==activePage
                val matched = searchMatch && page.id == activePage
                val caption=if(dragging!=null && target==page.id && dragging!=page.id) "Move to position ${index+1}" else "Page ${index+1}"
                @Composable fun PageMenu() {
                    FolioOverflowButton("Actions for PDF page ${index + 1}", { pageMenu = page.id },
                        enabled = !busy && !saving && selection.isEmpty())
                    FolioOverflowMenu(pageMenu == page.id, { pageMenu = null }, "Page ${index + 1}") {
                        FolioMenuItem("Filters", onClick = { pageMenu = null; filterIds = listOf(page.id) })
                        FolioMenuItem("Move page to...", onClick = { pageMenu = null; movingPage = page.id },
                            enabled = ordered.size > 1 && !busy && !saving)
                    }
                }
                Column(Modifier.animateItem().graphicsLayer { alpha = if (dragging == page.id) .30f else 1f }) {
                    Surface(onClick={if(selection.isEmpty()) openPage(index) else toggle(page.id)},enabled=!busy,shape=MaterialTheme.shapes.medium,
                        color=if(selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                        border=BorderStroke(if(matched) 3.dp else if(selected || target==page.id) 2.dp else 1.dp,if(matched || selected || target==page.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
                        modifier=Modifier.semantics {contentDescription="Open PDF page ${index+1}";this.selected=selected;stateDescription=if(failed) "Preview unavailable" else if(image==null || firstPreviews.opacity.value < .99f) "Loading preview" else "Preview loaded"}) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                        Box((if(grid) Modifier.fillMaxWidth().aspectRatio(.75f) else Modifier.size(96.dp,128.dp)).padding(6.dp),contentAlignment=Alignment.Center) {
                            if (image != null) Image(image.asImageBitmap(), "PDF page ${index + 1} thumbnail",
                                Modifier.fillMaxSize().galleryPreviewAlpha(firstPreviews.opacity))
                            else if (failed) Text("Preview unavailable", style = MaterialTheme.typography.bodySmall)
                            if (matched) SearchMatchBadge(Modifier.align(Alignment.BottomCenter).padding(4.dp), compact = !grid)
                        }
                        if(!grid) {Checkbox(checked,{toggle(page.id)},enabled=!busy,modifier=Modifier.semantics {contentDescription="Select PDF page ${index+1}"});PageCaption(caption, Modifier.weight(1f).padding(horizontal = 8.dp), grid = false); PageMenu()}
                        }
                    }
                    if(grid) Row(verticalAlignment=Alignment.CenterVertically) {Checkbox(checked,{toggle(page.id)},enabled=!busy,modifier=Modifier.semantics {contentDescription="Select PDF page ${index+1}"});PageCaption(caption, Modifier.weight(1f), grid = true,
                        color = if (target == page.id) MaterialTheme.colorScheme.primary else LocalContentColor.current); PageMenu() }
                }
            }
        }
    }
}
}
