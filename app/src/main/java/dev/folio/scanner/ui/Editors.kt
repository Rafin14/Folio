@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.folio.scanner.ui

import androidx.compose.animation.togetherWith
import android.graphics.Bitmap
import androidx.compose.foundation.*
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.content.edit
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.automirrored.outlined.TextSnippet
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.folio.scanner.data.*
import dev.folio.scanner.processing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun DocumentEditor(doc: Document?, model: LibraryViewModel, back: () -> Unit, scan: () -> Unit, edit: (String) -> Unit, replace: (String) -> Unit, pdf: () -> Unit, resume: (String) -> Unit, matchPage: String = "", documentId:String=doc?.id.orEmpty(),
    pageStream: kotlinx.coroutines.flow.StateFlow<List<Page>?>? = null, galleryReady: () -> Unit = {}) {
    val observedPages by remember(documentId, pageStream) {
        pageStream ?: model.repository.dao.observePages(documentId)
    }.collectAsStateWithLifecycle(pageStream?.value ?: if (doc?.pageCount == 0) emptyList() else null)
    val pages=observedPages.orEmpty()
    var selected by rememberSaveable(documentId) { mutableStateOf(listOf<String>()) }
    var pageAction by remember { mutableStateOf<Page?>(null) }
    var renaming by remember { mutableStateOf<Page?>(null) }
    var movingPage by rememberSaveable(documentId) { mutableStateOf<String?>(null) }
    var highlighted by rememberSaveable(matchPage) { mutableStateOf(matchPage) }
    val context=LocalContext.current
    val preferences=remember { context.getSharedPreferences("appearance",0) }
    var grid by rememberSaveable { mutableStateOf(preferences.getBoolean("documentGalleryGrid",true)) }
    val initialPage = remember(documentId, matchPage) {
        if (matchPage.isBlank()) 0 else pages.indexOfFirst { it.id == matchPage }.coerceAtLeast(0)
    }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialPage)
    val viewport = previewWindow(grid, minCell = 156, gap = 16, listHeight = 132)
    val initialPreviews = initialViewportPreviews(documentId, observedPages, viewport,
        target = { items ->
            items.indexOfFirst { it.id == highlighted }.takeIf { it >= 0 } ?: gridState.firstVisibleItemIndex
        },
        layoutReady = { gridState.layoutInfo.visibleItemsInfo.isNotEmpty() },
        beforeLoad = { if (it >= 0 && highlighted.isNotEmpty() && it != gridState.firstVisibleItemIndex) gridState.requestScrollToItem(it) },
        cached = { ThumbnailCache.peek(it.thumbnailUri) },
        load = { ThumbnailCache.load(it, model.repository) })
    if (initialPreviews.ready) SideEffect { galleryReady() }
    var deleting by remember { mutableStateOf(false) }
    var filtering by remember { mutableStateOf(false) }
    var sizing by rememberSaveable { mutableStateOf(false) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var printing by rememberSaveable { mutableStateOf(false) }
    var documentMenu by remember { mutableStateOf(false) }
    var textScreen by rememberSaveable { mutableStateOf(false) }; var textPage by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(enabled=textScreen) { textScreen=false }
    if(textScreen && doc!=null) {
        Box(Modifier.fillMaxSize().then(folioSectionEntrance())) {
            ExtractedTextScreen(doc.id,textPage,model) { textScreen=false }
        }
        return
    }
    val busy by model.busy.collectAsStateWithLifecycle()
    val drafts by produceState(emptyList<ScanDraft>(), doc?.id, busy) { value = doc?.let { model.repository.drafts(it.id) }.orEmpty() }
    fun reorder(page: Page, delta: Int) {
        val index = pages.indexOfFirst { it.id == page.id }; val target = index + delta
        if (target in pages.indices) {
            val ids = pages.map { it.id }.toMutableList(); ids[index] = ids[target].also { ids[target] = ids[index] }
            model.run { model.repository.reorder(page.documentId, ids) }
        }
    }
    val selectedSet = remember(selected) { selected.toSet() }
    val scopedPages = remember(pages, selectedSet) {
        if (selectedSet.isEmpty()) pages else pages.filter { it.id in selectedSet }
    }
    LaunchedEffect(observedPages, selectedSet) {
        if (observedPages != null && selectedSet.isNotEmpty() && scopedPages.size != selectedSet.size) {
            selected = scopedPages.map { it.id }
        }
    }
    androidx.activity.compose.BackHandler(selected.isNotEmpty()) { selected=emptyList() }
    fun toggle(id:String) { selected=if(id in selectedSet) selected-id else selected+id }
    val orderChanged = remember(pages) { pages != pages.inOriginalOrder() }
    val sizesChanged = remember(pages) { pages.any { it.pageSize != "Original" } }
    val backdrop = rememberGalleryBackdrop(gridState)
    Scaffold(topBar = {
        DocumentGlassHeader(backdrop) {
            Column {
                FolioTopBar(title = { DocumentBarTitle(doc?.title ?: "Document", if (selected.isEmpty()) null else "${selected.size} selected") },
                expandedHeight = documentBarHeight(), transparent = true, navigationIcon={
                IconButton(onClick={ if(selected.isNotEmpty()) selected=emptyList() else back() }) { if(selected.isNotEmpty()) Icon(Icons.Outlined.Close,"Cancel selection") else Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back") }
            },actions={
                IconButton(onClick={ grid=!grid; preferences.edit { putBoolean("documentGalleryGrid",grid) } }) { Icon(if(grid) Icons.AutoMirrored.Filled.List else Icons.Outlined.GridView,if(grid) "List view" else "Grid view") }
                if(doc!=null) IconButton(onClick={ sharing=true },enabled=scopedPages.isNotEmpty()) { Icon(Icons.Outlined.Share,if(selected.isEmpty()) "Share document" else "Share selected pages") }
                if(selected.isNotEmpty()) IconButton(onClick={ deleting=true }) { Icon(Icons.Outlined.Delete,"Delete selected pages") }
                if(doc!=null) Box {
                    FolioOverflowButton("Document actions", { documentMenu = true })
                    FolioOverflowMenu(documentMenu,{ documentMenu=false },if(selected.isEmpty()) doc.title else "${selected.size} selected") {
                        if(selected.isEmpty()) {
                            FolioMenuItem(label="Export PDF",onClick={ documentMenu=false; sharing=true },enabled=pages.isNotEmpty())
                            MenuSeparator()
                            FolioMenuItem(label="Extract Text",onClick={ documentMenu=false; textPage=null; textScreen=true },enabled=pages.isNotEmpty())
                            MenuSeparator()
                            FolioMenuItem(label=if(doc.favorite) "Remove favorite" else "Favorite",onClick={ documentMenu=false; model.run { model.repository.favorite(doc.id) } })
                        } else {
                            FolioMenuItem(label="Apply filters",onClick={ documentMenu=false; filtering=true })
                        }
                        MenuSeparator()
                        FolioMenuItem(label="Make pages the same size", onClick={ documentMenu=false; sizing=true },
                            enabled=!busy && scopedPages.size > 1)
                        if (selected.isEmpty() && orderChanged) {
                            MenuSeparator()
                            FolioMenuItem("Reset to original page order", onClick = {
                                documentMenu = false
                                model.run { model.repository.resetPageOrder(doc.id) }
                            }, enabled = !busy)
                        }
                        if (selected.isEmpty() && !doc.importedPdf && sizesChanged) {
                            MenuSeparator()
                            FolioMenuItem("Reset to original page sizes", onClick = {
                                documentMenu = false
                                model.run { model.repository.resetPageSizes(doc.id) }
                            }, enabled = !busy)
                        }
                        MenuSeparator()
                        FolioMenuItem(label="Select all pages",onClick={ documentMenu=false; selected=pages.map { it.id } },enabled=pages.isNotEmpty())
                    }
                }
                })
                drafts.forEach { draft ->
                    TextButton(onClick = { resume(draft.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Continue unfinished scan")
                    }
                }
            }
        }
    },bottomBar={
        FolioActionTray(Modifier.navigationBarsPadding(), backdrop.takeIf { pages.isNotEmpty() }) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick={ printing=true },enabled=doc!=null && scopedPages.isNotEmpty(),modifier=Modifier.heightIn(min=56.dp).semantics { contentDescription="Print document" }) {
                Icon(Icons.Outlined.Print,null); Spacer(Modifier.width(8.dp)); Text("Print")
            }
            Spacer(Modifier.weight(1f))
            if(doc!=null && selected.isEmpty()) Button(onClick=scan,modifier=Modifier.heightIn(min=56.dp).semantics { contentDescription="Add pages" }) {
                Icon(Icons.Outlined.CameraAlt,null); Spacer(Modifier.width(8.dp)); Text("Add pages")
            }
        }
        }
    }) { padding ->
        val waitingForPosition = highlighted.isNotEmpty() && !initialPreviews.ready
        Column(Modifier.fillMaxSize().dockContentPadding(padding, pages.isNotEmpty(), underHeader = pages.isNotEmpty())
            .then(backdrop?.source ?: Modifier)) {
            if (observedPages == null || waitingForPosition) {
                DestinationLoading("Loading pages", Modifier.weight(1f).fillMaxWidth()
                    .padding(top = if (waitingForPosition && pages.isNotEmpty()) padding.calculateTopPadding() else 0.dp))
            } else if (pages.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Icon(Icons.Outlined.Description, null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(if (doc == null) "Document unavailable" else "A fresh start", style = MaterialTheme.typography.headlineMedium)
                    Text(if (doc == null) "Return to your library." else "Your document is saved. It has no pages yet.")
                }
            } else ReorderablePageGrid(
                gridState, remember(pages) { pages.map { it.id } }, padding.calculateBottomPadding(),
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), enabled = !busy,
                select = ::toggle, topOverlay = padding.calculateTopPadding(),
                drop = { ids -> model.run { model.repository.reorder(documentId, ids) } },
                preview = { id -> pages.firstOrNull { it.id == id }?.let { PageThumbnail(it, model, "Moving ${it.label()}", Modifier.fillMaxSize()) } }
            ) { draggedPage, dragTarget ->
                LazyVerticalGrid(if(grid) GridCells.Adaptive(156.dp) else GridCells.Fixed(1), Modifier.fillMaxSize(), state=gridState, horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp, bottom = padding.calculateBottomPadding() + 12.dp)) {
                items(pages, key = { it.id }) { page ->
                    val searchMatch = page.id == highlighted
                    val colors = MaterialTheme.colorScheme
                    @Composable fun pageActions(modifier:Modifier=Modifier) {
                        Row(modifier,verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(page.id in selectedSet,{ checked -> selected=if(checked) selected+page.id else selected-page.id },modifier=Modifier.semantics { contentDescription="Select ${if(page.pageName==null) "page ${page.position+1}" else page.label()}" })
                            PageCaption(page.label(), Modifier.weight(1f), grid)
                            FolioOverflowButton("Actions for ${if(page.pageName==null) "page ${page.position+1}" else page.label()}", { pageAction = page })
                        }
                    }
                    Column(Modifier.animateItem().graphicsLayer { alpha = if (draggedPage == page.id) .30f else 1f }
                        .clickable { highlighted=""; if(selected.isNotEmpty()) toggle(page.id) else edit(page.id) }
                        .then(if (searchMatch) Modifier.border(2.dp, colors.primary, MaterialTheme.shapes.medium)
                            .background(colors.primaryContainer, MaterialTheme.shapes.medium).padding(if (grid) 0.dp else 8.dp)
                        else if (grid) Modifier else Modifier.border(1.dp,if(page.id in selectedSet) colors.primary else colors.outlineVariant,MaterialTheme.shapes.medium).background(if(page.id in selectedSet) colors.primaryContainer else colors.surfaceContainerLow,MaterialTheme.shapes.medium).padding(8.dp))) {
                    val accent by androidx.compose.animation.animateColorAsState(if(page.id in selectedSet || page.id==highlighted || page.id==dragTarget) MaterialTheme.colorScheme.primary.copy(alpha=.6f) else MaterialTheme.colorScheme.outlineVariant,animationSpec=tween(140),label="Search match")
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Box((if(grid) Modifier.fillMaxWidth().aspectRatio(.78f) else Modifier.size(88.dp,116.dp)).border(if(page.id in selectedSet || dragTarget==page.id) 2.dp else 1.dp,accent,androidx.compose.foundation.shape.RoundedCornerShape(8.dp)).background(if(page.id in selectedSet) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow).semantics { this.selected=page.id in selectedSet }) {
                        PageThumbnail(page,model,"Preview ${if(page.pageName==null) "page ${page.position + 1}" else page.label()}",Modifier.fillMaxSize().padding(4.dp), fadeIn = false, prepared = initialPreviews.bitmaps?.get(page),
                            loadPreview = initialPreviews.ready, galleryOpacity = initialPreviews.opacity)
                        if(dragTarget==page.id) Surface(Modifier.align(Alignment.BottomStart).padding(6.dp),color=MaterialTheme.colorScheme.primaryContainer,shape=MaterialTheme.shapes.small) { Text(if(draggedPage==page.id) "Moving" else "Drop here",Modifier.padding(6.dp),style=MaterialTheme.typography.labelSmall) }

                        if(page.id in selectedSet) Icon(Icons.Outlined.CheckCircle,"Selected",tint=MaterialTheme.colorScheme.primary,modifier=Modifier.align(Alignment.TopEnd).padding(8.dp).background(MaterialTheme.colorScheme.primaryContainer,androidx.compose.foundation.shape.CircleShape))
                        if (searchMatch) SearchMatchBadge(Modifier.align(Alignment.BottomCenter).padding(6.dp), compact = !grid)
                    }
                    if(!grid) pageActions(Modifier.weight(1f))
                    }
                    if(grid) pageActions()
                } }
            }
        }
    }
    }
    if (sharing && doc != null) DocumentShareSheet(doc, scopedPages, model) { sharing = false }
    if (sizing && doc != null && scopedPages.size > 1) {
        PageSizeSheet(scopedPages.first().layout(), null, 0, dismiss = { sizing = false }, pageCount = scopedPages.size, references = pages) { paper ->
            val ids = selectedSet.takeIf { it.isNotEmpty() }
            sizing = false
            model.run { model.repository.applyPageSize(doc.id, ids, paper) }
        }
    }
    pageAction?.let { page -> FolioOverflowMenu(true,{pageAction=null},page.label()) {
        listOf("Edit", "Rename", "Extract Text", "Rotate", "Duplicate", "Move earlier", "Move later", "Move page to...", "Replace / retake", "Delete").forEachIndexed { index, action ->
            if(index>0) MenuSeparator()
            FolioMenuItem(action,onClick = {
                pageAction = null
                when (action) {
                    "Edit" -> edit(page.id)
                    "Rename" -> renaming=page
                    "Extract Text" -> { textPage=page.id; textScreen=true }
                    "Rotate" -> model.run { model.repository.edit(page.id, rotation = (page.rotation + 90) % 360) }
                    "Duplicate" -> model.run { model.repository.duplicatePage(page.id) }
                    "Move earlier" -> reorder(page, -1)
                    "Move later" -> reorder(page, 1)
                    "Move page to..." -> movingPage = page.id
                    "Replace / retake" -> replace(page.id)
                    "Delete" -> { selected = listOf(page.id); deleting = true }
                }
            }, enabled = when(action) { "Move earlier" -> page.position > 0; "Move later" -> page.position < pages.lastIndex; "Move page to..." -> !busy && pages.size > 1; else -> true })
        }
    } }
    movingPage?.let { id ->
        val position = pages.indexOfFirst { it.id == id }
        if (position >= 0) MovePageDialog(position + 1, pages.size, dismiss = { movingPage = null }) { destination ->
            movingPage = null
            model.run { model.repository.movePage(documentId, id, destination) }
        }
    }
    if(printing && doc!=null) DocumentPrintSheet(doc,scopedPages,model,selectionOnly=selected.isNotEmpty()) { printing=false }
    renaming?.let { page -> NameDialog("Rename page","Page name",page.pageName.orEmpty(),busy,{ renaming=null },optional=true) { name -> model.run { model.repository.renamePage(page.id,name); renaming=null } } }
    if (deleting && doc != null) FolioDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${selected.size} pages?") }, text = { Text("Selected pages will move to Recycle Bin. You can restore them to this document.") }, confirmButton = {
        TextButton(colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error),onClick = { model.run { model.repository.deletePages(doc.id, selectedSet); selected = emptyList(); deleting = false } }) { Text("Move to Recycle Bin") }
    }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    if (filtering) {
        val edits = rememberFilterEdits(documentId)
        FolioDialog(
            onDismissRequest = { if (!busy) filtering = false },
            title = { Text("Apply filters to ${selected.size} pages") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    FilterPicker(edits, enabled = !busy)
                    if (edits.settings.usesThreshold) CleanupControls(edits, enabled = !busy)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && selected.isNotEmpty(), onClick = {
                    val ids = selected
                    val settings = edits.settings
                    model.run {
                        ids.forEach { model.repository.edit(it, enhancement = settings) }
                        filtering = false
                        selected = emptyList()
                    }
                }) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { filtering = false }, enabled = !busy) { Text("Cancel") } }
        )
    }
}

@Composable
internal fun SearchMatchBadge(modifier: Modifier, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier.semantics { contentDescription = "Search match" },
        color = colors.primary, contentColor = colors.onPrimary, shape = CircleShape) {
        Row(Modifier.padding(horizontal = 7.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(Icons.Outlined.Search, null, Modifier.size(14.dp))
            Text(if (compact) "Match" else "Search match", style = MaterialTheme.typography.labelSmall)
        }
    }
}

private data class PageVisual(val image: Bitmap, val original: Boolean, val rotation: Int)

@Composable
fun PageEditor(initialPageId: String, model: LibraryViewModel, back: () -> Unit, crop: (String) -> Unit, draft: Boolean = false, retake: (() -> Unit)? = null, accepted: ((String) -> Unit)? = null) {
    var pageId by rememberSaveable(initialPageId) { mutableStateOf(initialPageId) }
    var swipeDirection by remember { mutableIntStateOf(1) }
    var sharing by rememberSaveable { mutableStateOf(false) }
    var sizeSheet by rememberSaveable { mutableStateOf(false) }
    var sameSize by rememberSaveable(pageId) { mutableStateOf(false) }
    var size by rememberSaveable(pageId) { mutableStateOf("Original") }
    var fitting by rememberSaveable(pageId) { mutableStateOf("Fit") }
    var paperWidth by rememberSaveable(pageId) { mutableDoubleStateOf(0.0) }
    var paperHeight by rememberSaveable(pageId) { mutableDoubleStateOf(0.0) }
    var paperLoaded by rememberSaveable(pageId) { mutableStateOf(false) }
    val layout=PageLayout(size,fitting,paperWidth,paperHeight)
    var editorPage by remember(pageId) { mutableStateOf<Page?>(null) }
    var adjustments by rememberSaveable { mutableStateOf(false) }
    var before by rememberSaveable { mutableStateOf(false) }
    var source by remember(pageId) { mutableStateOf<Bitmap?>(null) }
    var preview by remember(pageId) { mutableStateOf<Bitmap?>(null) }
    val filters = rememberFilterEdits(pageId, initial = "")
    val configValue = filters.value
    var rotation by rememberSaveable(pageId) { mutableIntStateOf(-1) }
    val config = filters.settings
    var failed by remember(pageId) { mutableStateOf(false) }
    var loadingSource by remember(pageId) { mutableStateOf(true) }
    var renderedInput by remember(pageId) { mutableStateOf<List<Any?>>(emptyList()) }
    val busy by model.busy.collectAsStateWithLifecycle()
    // Correction and enhancement both allocate full-sized native buffers. Share a
    // gate across page changes, and recycle only results never published to Compose.
    val rendering = remember { Mutex() }
    suspend fun render(block: suspend () -> Bitmap): Bitmap {
        var pending: Bitmap? = null
        try {
            withContext(Dispatchers.Default) {
                rendering.withLock {
                    ensureActive()
                    pending = block()
                    ensureActive()
                }
            }
            return requireNotNull(pending).also { pending = null }
        } finally { pending?.recycle() }
    }
    var correctedInput by remember(pageId) { mutableStateOf<Pair<String, String>?>(null) }
    var documentId by remember(initialPageId) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var hasResumed by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (hasResumed) { loadingSource = true; reload++ }
        hasResumed = true
    }
    LaunchedEffect(pageId, reload) {
        loadingSource=true; failed=false
        try {
            val scan = if (draft) model.repository.draft(pageId) else null
            val page = if (!draft) requireNotNull(model.repository.dao.page(pageId)) else null
            editorPage=page
            documentId = page?.documentId
            if(!paperLoaded) { val paper=page?.layout() ?: scan?.replacement?.let { model.repository.dao.page(it)?.layout() } ?: PageLayout(); size=paper.size; fitting=paper.fit; paperWidth=paper.widthMm; paperHeight=paper.heightMm; paperLoaded=true }
            filters.initialize(page?.enhancement ?: Enhancement().encode())
            if (rotation < 0) rotation = page?.rotation ?: 0
            // Originals have immutable paths. Returning from a chooser or print
            // preview needs a metadata check, not another full rectification.
            val input = (scan?.original ?: requireNotNull(page).originalImageUri) to
                (scan?.crop ?: requireNotNull(page).crop)
            if (correctedInput != input) {
                source = render { model.pipeline.correct(File(input.first), decodeCorners(input.second), 3200) }
                correctedInput = input
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: OutOfMemoryError) { failed = true; model.error.value = "Not enough memory to open this page. Close other apps and retry." }
        catch (failure: Exception) { android.util.Log.e("Folio editor", "Could not load page preview", failure); failed = true; model.error.value = "Could not open page. Return to the document and retry." }
        finally { loadingSource=false }
    }
    val previewInput=listOf(source,configValue,rotation,layout)
    LaunchedEffect(source, configValue, rotation, layout) {
        val bitmap = source ?: return@LaunchedEffect
        try {
            if (preview != null) delay(150)
            val angle = rotation.coerceAtLeast(0)
            preview = render {
                val enhanced = model.pipeline.enhance(bitmap, config, angle)
                val result = try {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    model.pipeline.pageCanvas(enhanced, layout)
                } catch (failure: Throwable) { enhanced.recycle(); throw failure }
                if (result !== enhanced) enhanced.recycle()
                result
            }
            renderedInput = previewInput
        }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: OutOfMemoryError) { model.error.value = "Not enough memory for this preview. Choose a smaller image." }
        catch (_: Exception) { model.error.value = "Preview failed. Choose another filter or reopen the page." }
    }
    suspend fun persistPage() {
        rendering.withLock {
            model.repository.edit(pageId, enhancement = config, rotation = rotation, layout = layout,
                sameSizeForDocument = sameSize)
        }
        sameSize = false
    }
    fun save() { model.run { if (draft) { val doc = model.repository.draft(pageId).documentId; model.repository.acceptDraft(pageId, config, rotation, layout); accepted?.invoke(doc) } else { persistPage(); back() } } }
    val canSave = source != null && !busy && !loadingSource && !failed && renderedInput==previewInput
    var editorPrinting by rememberSaveable(pageId) { mutableStateOf(false) }
    var confirmPrint by rememberSaveable(pageId) { mutableStateOf(false) }
    val printDocument by produceState<Document?>(null, documentId) { value=documentId?.let { model.repository.dao.document(it) } }
    val printPages by remember(documentId) { documentId?.let { model.repository.dao.observePages(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList<Page>()) }.collectAsStateWithLifecycle(emptyList())
    val pageIndex = remember(printPages, pageId) { printPages.indexOfFirst { it.id == pageId } }
    val canPrint = editorPage != null && paperLoaded && rotation >= 0 && !busy && !failed &&
        printDocument != null && pageIndex >= 0
    fun hasEdits(persisted: Page) = paperLoaded && rotation >= 0 && (sameSize ||
        Enhancement.decode(persisted.enhancement) != config || persisted.rotation != rotation || persisted.layout() != layout)
    fun requestPrint() {
        val page = editorPage ?: return
        if (hasEdits(page)) confirmPrint = true else editorPrinting = true
    }
    val unifiedScanTray = draft && !adjustments &&
        LocalConfiguration.current.orientation != android.content.res.Configuration.ORIENTATION_LANDSCAPE
    @Composable fun compare(expanded: Boolean = false) {
        val enabled = source != null && preview != null
        val colors = MaterialTheme.colorScheme
        FolioGlassSurface(shape = CircleShape, raised = false) {
            Row(Modifier.selectableGroup().padding(2.dp)) {
                for ((original, label) in listOf(true to "Before", false to "After")) {
                    val active = before == original
                    val textColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
                    Box(
                        Modifier.then(if (expanded) Modifier.weight(1f) else Modifier).clip(CircleShape)
                            .then(if (active) Modifier.background(colors.primaryContainer.copy(
                                alpha = if (enabled) 1f else .30f)) else Modifier)
                            .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { before = original }
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .padding(horizontal = if (draft) 3.dp else 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, style = if (draft) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                            maxLines = 1, softWrap = false,
                            color = textColor.copy(alpha = if (enabled) 1f else .38f))
                    }
                }
            }
        }
    }
    fun swipePage(direction:Int) {
        if (draft || pageIndex < 0 || busy || model.busy.value || adjustments || sizeSheet || sharing || editorPrinting || confirmPrint) return
        val persisted = editorPage ?: return
        // A thumbnail may be visible before the full preview is ready. Unchanged
        // pages can move on immediately. Edits use the original source.
        val changed = hasEdits(persisted)
        val target=printPages.getOrNull(pageIndex+direction) ?: return
        model.run {
            if (changed) persistPage()
            swipeDirection=direction
            pageId=target.id
        }
    }
    @Composable fun tools() {
        val actionScroll = rememberScrollState()
        Row(Modifier.filterScrollIndicator(actionScroll, horizontal = true).horizontalScroll(actionScroll).padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            @Composable fun tool(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean = !busy && rotation >= 0 && paperLoaded, onClick: () -> Unit) {
                TextButton(onClick = onClick, enabled = enabled, contentPadding = PaddingValues(horizontal = if (unifiedScanTray) 5.dp else 9.dp),
                    modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(icon, null, Modifier.size(22.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(label, maxLines = 1, softWrap = false)
                }
                if (unifiedScanTray) VerticalDivider(Modifier.height(17.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            retake?.let { tool("Retake", Icons.Outlined.CameraAlt, enabled = !busy, onClick = it) }
            tool("Crop", Icons.Outlined.Crop) { crop(pageId) }
            tool("Rotate", Icons.AutoMirrored.Outlined.RotateRight) { rotation = (rotation + 90) % 360 }
            tool("Page size", Icons.Outlined.AspectRatio) { sizeSheet = true }
            tool("Adjustments", Icons.Outlined.Tune) { adjustments = true }
            TextButton(onClick = { model.run { if (draft) { model.repository.cropDraft(pageId, Geometry.full); filters.apply(Enhancement()); rotation = 0; reload++ } else { model.repository.edit(pageId, corners = Geometry.full, enhancement = Enhancement(), rotation = 0); back() } } }, enabled = source != null && !busy) { Text("Restore original") }
        }
    }
    Scaffold(topBar = { FolioTopBar(title = { Column {
        Text(if(draft) "Edit scan" else "Edit page",maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if(!draft && pageIndex>=0) Text("${pageIndex+1} of ${printPages.size}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
    } }, navigationIcon = { IconButton(onClick = back, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Cancel editing") } }, actions = {
        if(!draft) IconButton(onClick={ model.run { persistPage(); editorPage=model.repository.dao.page(pageId); sharing=true } },enabled=canSave) { Icon(Icons.Outlined.Share,"Share page") }
        TextButton(onClick = { filters.apply(Enhancement()); rotation = 0 }, enabled = source != null && !busy) { Text("Reset") }
        if (!draft) FilledTonalButton(onClick = ::save, enabled = canSave) { Text("Save") }
    }) }, bottomBar = {
        FolioActionTray(Modifier.navigationBarsPadding(), horizontalPadding = if (draft) 6.dp else 12.dp) {
            if (unifiedScanTray) {
                FilterPicker(filters, enabled = source != null && !busy, showHistory = false, capsule = true)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
                tools()
                HorizontalDivider(Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                val compact = maxWidth < 324.dp * fontScale
                if (draft) {
                    // Keep the primary action at the trailing edge. At large text sizes give
                    // comparison its own line instead of letting a flow layout wrap the button.
                    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                    val density = androidx.compose.ui.platform.LocalDensity.current
                    val label = MaterialTheme.typography.labelMedium
                    val (comparisonWidth, acceptWidth) = remember(measurer, density, label) {
                        with(density) {
                            fun width(text: String) = measurer.measure(text, style = label, softWrap = false).size.width.toDp()
                            fun segment(text: String) = maxOf(48.dp, width(text) + 6.dp)
                            (segment("Before") + segment("After") + 4.dp) to width("Accept page")
                        }
                    }
                    val historyWidth = 101.dp // Two 48 dp targets, divider and 2 dp inset.
                    val free = maxWidth - comparisonWidth - historyWidth - acceptWidth - 6.dp
                    val separateCompare = free < 10.dp
                    val showCheck = if (separateCompare) maxWidth >= historyWidth + acceptWidth + 44.dp
                                    else free >= 38.dp
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (separateCompare) compare(expanded = true)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            if (!separateCompare) compare()
                            FilterHistoryControls(filters, enabled = source != null && !busy)
                            Button(onClick = ::save, enabled = canSave,
                                modifier = Modifier.widthIn(max = 128.dp * fontScale).heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = if (showCheck) 8.dp else 5.dp)) {
                                if (showCheck) {
                                    Icon(Icons.Outlined.Check, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text("Accept page", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                } else FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.align(Alignment.CenterVertically)) { compare() }
                    Box(Modifier.align(Alignment.CenterVertically)) {
                        FilterHistoryControls(filters, enabled = source != null && !busy)
                    }
                    if (compact) {
                        FilledTonalIconButton(
                            onClick = ::requestPrint, enabled = canPrint,
                            modifier = Modifier.align(Alignment.CenterVertically).size(48.dp)
                        ) { Icon(Icons.Outlined.Print, "Print document") }
                    } else {
                        FilledTonalButton(onClick = ::requestPrint,
                            enabled = canPrint,
                            modifier = Modifier.align(Alignment.CenterVertically).semantics { contentDescription = "Print document" }) {
                            Icon(Icons.Outlined.Print, null)
                            Spacer(Modifier.width(8.dp))
                            Text("Print")
                        }
                    }
                }
            }
        }
    }) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val panelWidth=(maxWidth*.38f).coerceAtMost(360.dp)
            val panelHeight=(maxHeight*.42f).coerceAtMost(360.dp)
            @Composable fun canvas(canvasModifier: Modifier) {
            Box(canvasModifier.contentOutline().background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
                val visible = if (before) source else preview ?: editorPage?.let { page ->
                    key(page.thumbnailUri) {
                        val cached by produceState(ThumbnailCache.peek(page.thumbnailUri)) {
                            if (value == null) value = ThumbnailCache.load(page, model.repository)
                        }
                        cached
                    }
                }
                androidx.compose.animation.AnimatedContent(pageId, modifier = Modifier.fillMaxSize(), transitionSpec = {
                    (FolioMotion.enter(swipeDirection) togetherWith FolioMotion.exit(-swipeDirection)).using(null)
                }, label = "Page navigation") { displayedId ->
                    var previous by remember(displayedId) { mutableStateOf<PageVisual?>(null) }
                    val current = displayedId == pageId
                    val live = visible?.let { PageVisual(it, before, if (before) rotation.coerceAtLeast(0) else 0) }
                    if (current && live != null) SideEffect { previous = live }
                    (if (current) live else previous)?.let { visual ->
                        key(displayedId, adjustments) {
                            DocumentCanvas(visual.image, if (visual.original) "Original page preview" else "Enhanced page preview",
                                Modifier.fillMaxSize(), visual.rotation, if (draft || !current || adjustments || pageIndex < 0) null else ::swipePage)
                        }
                    }
                }
                if (visible == null && !failed) DestinationLoading("Loading page", Modifier.fillMaxSize())
                if (failed) Text("Page unavailable")
            }
            }
            @Composable fun controls() {
            FolioActionTray {
                FilterPicker(filters, enabled = source != null && !busy, showHistory = false)
                tools()
            }
            }
            @Composable fun adjustmentPanel(panelModifier: Modifier) {
                FolioGlassSurface(panelModifier.padding(horizontal=12.dp, vertical=6.dp), raised = false) {
                Column(Modifier.fillMaxSize().padding(vertical=6.dp)) {
                    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("Adjustments", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        TextButton(onClick={ filters.commit(); adjustments=false }) { Text("Done") }
                    }
                    val adjustmentScroll = rememberScrollState()
                    val defaults = remember { Enhancement() }
                    Column(Modifier.weight(1f).filterScrollIndicator(adjustmentScroll).verticalScroll(adjustmentScroll).padding(horizontal=16.dp).semantics { contentDescription="Adjustment controls" },verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        if (config.usesThreshold) CleanupControls(filters, enabled = source != null && !busy)
                        Text("Light",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        FolioRulerDial("Brightness", config.brightness.toFloat(), -80f..80f, defaults.brightness.toFloat(),
                            change = { filters.preview(filters.settings.copy(brightness = it.toDouble())) }, finished = filters::commit)
                        FolioRulerDial("Contrast", config.contrast.toFloat(), .5f..2f, defaults.contrast.toFloat(),
                            change = { filters.preview(filters.settings.copy(contrast = it.toDouble())) }, finished = filters::commit)
                        Text("Color",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        FolioRulerDial("Saturation", config.saturation.toFloat(), 0f..2f, defaults.saturation.toFloat(),
                            change = { filters.preview(filters.settings.copy(saturation = it.toDouble())) }, finished = filters::commit)
                        Text("Detail",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        FolioRulerDial("Sharpness", config.sharpness.toFloat(), 0f..2f, defaults.sharpness.toFloat(),
                            change = { filters.preview(filters.settings.copy(sharpness = it.toDouble())) }, finished = filters::commit)
                        if (config.usesThreshold) FolioRulerDial("Threshold", config.threshold.toFloat(), 0f..30f, defaults.threshold.toFloat(),
                            change = { filters.preview(filters.settings.copy(threshold = it.toDouble())) }, finished = filters::commit)
                        Text("Document",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
                        FolioRulerDial("Shadow normalization", config.shadow.toFloat(), 0f..1f, defaults.shadow.toFloat(),
                            change = { filters.preview(filters.settings.copy(shadow = it.toDouble())) }, finished = filters::commit)
                        Spacer(Modifier.height(12.dp))
                    }
                }
                }
            }
            if(maxWidth>maxHeight && !unifiedScanTray) Row(Modifier.fillMaxSize()) {
                canvas(Modifier.weight(1f).fillMaxHeight())
                Box(Modifier.width(panelWidth).fillMaxHeight().then(folioSectionEntrance(adjustments, animateInitial = false))) {
                    if(adjustments) adjustmentPanel(Modifier.fillMaxSize())
                    else Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),contentAlignment=Alignment.BottomCenter) { controls() }
                }
            } else Column(Modifier.fillMaxSize()) {
                canvas(Modifier.weight(1f).fillMaxWidth())
                Box(Modifier.fillMaxWidth().animateContentSize(animationSpec=FolioMotion.enterLayerSize())) {
                    Box(Modifier.then(folioSectionEntrance(adjustments, animateInitial = false))) {
                        if(adjustments) adjustmentPanel(Modifier.fillMaxWidth().height(panelHeight))
                        else if (!unifiedScanTray) controls()
                    }
                }
            }
        }
    }

    if (sizeSheet) {
        fun pick(paper: PageLayout, all: Boolean) {
            size = paper.size; fitting = paper.fit; paperWidth = paper.widthMm; paperHeight = paper.heightMm
            sameSize = all; sizeSheet = false
        }
        PageSizeSheet(layout, source, rotation.coerceAtLeast(0), { sizeSheet = false },
            references = if (draft) emptyList() else printPages, currentId = pageId,
            applyToDocument = if (!draft && printPages.size > 1) ({ paper -> pick(paper, true) }) else null
        ) { paper -> pick(paper, false) }
    }
    if (confirmPrint) FolioDialog(
        onDismissRequest = { confirmPrint = false },
        title = { Text("Save before printing?") },
        text = { Text(if (sameSize) "Save your edits and apply the chosen size to all pages before printing this page."
            else "Save the current edits so they appear in the print preview.") },
        confirmButton = {
            TextButton(enabled = canPrint, onClick = {
                confirmPrint = false
                model.run {
                    persistPage()
                    editorPage = requireNotNull(model.repository.dao.page(pageId))
                    editorPrinting = true
                }
            }) { Text("Save and print") }
        },
        dismissButton = { TextButton(onClick = { confirmPrint = false }) { Text("Cancel") } }
    )
    if (editorPrinting && pageIndex >= 0) printDocument?.let { document ->
        DocumentPrintSheet(document, listOf(printPages[pageIndex]), model, selectionOnly = true) { editorPrinting = false }
    }
    if(sharing && !draft) editorPage?.let { page ->
        val document by produceState<Document?>(null,page.documentId) { value=model.repository.dao.document(page.documentId) }
        document?.let { DocumentShareSheet(it,listOf(page),model,pageOnly=true) { sharing=false } }
    }
}
