@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.folio.scanner.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkInfo
import dev.folio.scanner.pdf.*
import dev.folio.scanner.pdfanalysis.analyze
import dev.folio.scanner.pdfanalysis.OcrMode
import dev.folio.scanner.pdfanalysis.LayoutStatus
import dev.folio.scanner.data.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

@Composable
internal fun ManagedPdfDestination(
    id: String,
    title: String,
    match: String,
    model: LibraryViewModel,
    active: Boolean,
    sourcePages: List<Page>,
    ready: () -> Unit,
    back: () -> Unit
) {
    var session by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var index by rememberSaveable(id, match) { mutableIntStateOf(0) }
    var unavailable by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, match, active) {
        if (!active || session != null) return@LaunchedEffect
        var opened: String? = null
        try {
            if (match.isNotEmpty()) index = model.repository.dao.page(match)?.position ?: 0
            session = withContext(Dispatchers.IO) {
                model.utility.openManaged(id).also { opened = it }
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            opened?.let { workingCopy ->
                withContext(kotlinx.coroutines.NonCancellable) { model.utility.discard(workingCopy) }
            }
            throw cancel
        } catch (failure: Exception) {
            android.util.Log.w("Folio PDF", "Could not open saved PDF", failure)
            unavailable = true
        }
    }
    // A terminal error is ready to present immediately, with no thumbnails to await.
    if (unavailable) SideEffect { ready() }
    val initialized = session
    if (initialized != null) {
        PdfWorkspace(null, model, back, {}, initialSession = initialized, importIntoFolio = true,
            initialPage = index, initialSearchMatch = match.isNotEmpty(), openingTitle = title,
            sourcePages = sourcePages, galleryReady = ready)
    } else {
        Scaffold(topBar = { FolioTopBar(
            title = { DocumentBarTitle(title.ifBlank { "PDF document" }) },
            expandedHeight = documentBarHeight(), translucent = true,
            navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        ) }) { padding ->
            if (unavailable) Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("Could not open this PDF.")
            } else DestinationLoading("Opening PDF", Modifier.fillMaxSize().padding(padding))
        }
    }
}

private data class PdfWorkspaceSnapshot(
    val id: String,
    val metadata: org.json.JSONObject,
    val pages: List<UtilityPage>
)

@Composable
fun PdfWorkspace(documentId:String?,model:LibraryViewModel,back:()->Unit,open:(String)->Unit,initialSession:String="",importIntoFolio:Boolean=false,initialPage:Int=0,libraryDock:(()->Unit)?=null,dockLens:State<Float>?=null,motion:Modifier=Modifier,initialSearchMatch:Boolean=false,openingTitle:String="",
    sourcePages: List<Page> = emptyList(), galleryReady: () -> Unit = {}) {
    val utility=model.utility
    val library by model.state.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val jobs by remember { utility.work.getWorkInfosByTagFlow("pdf-utility") }.collectAsStateWithLifecycle(emptyList())
    var gallery by rememberSaveable {mutableStateOf(true)}
    var selectedPdfPage by rememberSaveable {mutableIntStateOf(initialPage)}
    var searchMatch by rememberSaveable(initialSession) { mutableStateOf(initialSearchMatch) }
    var sessionId by rememberSaveable { mutableStateOf(initialSession) }
    val workspaceScroll = rememberLazyListState()
    var analysisTool by rememberSaveable { mutableStateOf("") }
    var analysisSession by rememberSaveable { mutableStateOf("") }
    if (analysisTool.isNotEmpty() && analysisSession.isNotEmpty()) {
        Box(Modifier.fillMaxSize().then(folioSectionEntrance(analysisTool))) {
            PdfAnalysisScreen(model, analysisTool, analysisSession) { analysisTool = ""; analysisSession = "" }
        }
        return
    }
    var kind by rememberSaveable { mutableStateOf(if(initialSession.isEmpty()) "" else "edit") }
    var chooseSource by rememberSaveable { mutableStateOf(false) }
    var requestLayout by rememberSaveable { mutableStateOf(false) }
    var inputMode by rememberSaveable { mutableStateOf(OcrMode.FULL_PAGE) }
    val layoutStore by remember(utility) { lazy { utility.layoutModel } }
    fun selectAnalysis(key: String) {
        val installed = layoutStore.state.value == LayoutStatus.Ready
        // A background integrity check must not change the default between openings.
        inputMode = OcrMode.FULL_PAGE
        if (key == "ocr" || installed) chooseSource = true else requestLayout = true
    }
    var chooseManaged by rememberSaveable { mutableStateOf(false) }
    var savedFolio by rememberSaveable { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var password by remember { mutableStateOf("") }
    var passwordDialog by rememberSaveable { mutableStateOf(false) }
    var inputError by rememberSaveable { mutableStateOf("") }
    var needsPassword by rememberSaveable { mutableStateOf(false) }
    val saveState by model.compositionSave.collectAsStateWithLifecycle()
    val importing=saveState?.takeIf { it.session==sessionId }
    var libraryReceipt by rememberSaveable { mutableStateOf("") }
    var chooseDocs by rememberSaveable { mutableStateOf(false) }
    var addingMerge by rememberSaveable { mutableStateOf(false) }
    var changingFolder by rememberSaveable { mutableStateOf(false) }
    var folderRevision by remember { mutableIntStateOf(0) }
    var title by rememberSaveable { mutableStateOf("") }
    var splitEdited by rememberSaveable { mutableStateOf(false) }
    var ranges by rememberSaveable { mutableStateOf("") }
    var quality by rememberSaveable { mutableStateOf(PdfQuality.ORIGINAL) }
    var revision by remember { mutableIntStateOf(0) }
    var choosingExport by rememberSaveable { mutableStateOf(false) }
    var leaveAfterSave by rememberSaveable {mutableStateOf(false)}
    var unsaved by remember { mutableStateOf(false) }
    var cancelImport by remember {mutableStateOf(false)}
    var operationMenu by remember {mutableStateOf(false)}
    var licenses by remember { mutableStateOf(false) }
    var completed by remember { mutableStateOf(false) }
    var splitReceipt by remember { mutableStateOf<String?>(null) }
    val savedFolder by produceState<String?>(null, splitReceipt) {
        value = null
        val receipt = splitReceipt ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching {
                val folder = utility.session(receipt).optString("outputFolder")
                folder.takeIf { it.isNotBlank() }?.let { utility.name(Uri.parse(it)) }
            }.getOrNull()
        }
    }
    var leaving by remember {mutableStateOf(false)}
    var discarding by remember {mutableStateOf(false)}
    // Freeze the outgoing snapshot through disposal. A job update during discard must
    // not swap a closing document for an empty workspace or a one-frame spinner.
    val loadedSession by produceState<PdfWorkspaceSnapshot?>(null, sessionId, revision, jobs, leaving) {
        if (leaving) return@produceState
        val requested = sessionId
        value = if (requested.isBlank()) null else try {
            withContext(Dispatchers.IO) {
                val metadata = utility.session(requested)
                val pages = if (metadata.optString("state") != "complete" && metadata.optString("kind") == "edit") {
                    metadata.getJSONArray("pages").let { array ->
                        List(array.length()) { UtilityPage.from(array.getJSONObject(it)) }
                    }
                } else emptyList()
                PdfWorkspaceSnapshot(requested, metadata, pages)
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: org.json.JSONException) {
            if (sessionId == requested) {
                model.error.value="This draft is incomplete. Reopen the original document."
                sessionId=""
                if(initialSession.isNotEmpty()) back()
            }
            null
        } catch (_: java.io.FileNotFoundException) {
            if (sessionId == requested) sessionId = ""
            null
        }
    }
    val snapshot = loadedSession?.takeIf { it.id == sessionId }
    val session = snapshot?.metadata
    val initialTitle=session?.optJSONArray("names")?.optString(0)?.let(::pdfFileStem)
    LaunchedEffect(initialSession,initialTitle) {if(initialSession.isNotEmpty() && sessionId==initialSession && initialTitle!=null) title=initialTitle}
    val sessionJobs=jobs.filter { "utility-$sessionId" in it.tags }
    val active=if(session?.has("workId")==true) sessionJobs.firstOrNull { it.id.toString()==session.getString("workId") } else sessionJobs.firstOrNull { !it.state.isFinished } ?: sessionJobs.firstOrNull()
    val working=active?.state?.isFinished==false || (session?.optString("state")=="pending" && active==null)
    LaunchedEffect(active?.state,session?.optString("state"),leaving) { if (leaving) return@LaunchedEffect
        if(session?.optString("state")=="complete" || active?.state==WorkInfo.State.SUCCEEDED) {
            splitReceipt = sessionId.takeIf { kind == "split" }
            sessionId=""; choosingExport=false; completed=true; revision++;if(leaveAfterSave) {leaveAfterSave=false;if(initialSession.isNotEmpty()) back()} } else if(active?.state in listOf(WorkInfo.State.FAILED,WorkInfo.State.CANCELLED)) choosingExport=true }
    suspend fun leaveSession(id: String, cancelWork: Boolean = false) {
        leaving = true
        discarding = cancelWork
        try {
            if (cancelWork) utility.cancelAndDiscard(id)
            else utility.withSessionResources(id) { utility.discard(id) }
            unsaved = false
            cancelImport = false
            leaveAfterSave = false
            if (initialSession.isNotEmpty()) back()
            else {
                sessionId = ""
                choosingExport = false
                leaving = false
            }
        } catch (failure: Throwable) {
            leaving = false
            throw failure
        }
    }
    LaunchedEffect(importing?.receipt) {
        val saved=importing ?: return@LaunchedEffect
        if(saved.receipt.isNotBlank()) {
            libraryReceipt=saved.receipt
            model.run { leaveSession(saved.session); model.compositionSave.compareAndSet(saved,null) }
        }
    }
    suspend fun finishFolioSave(id: String) {
        savedFolio = true
        if (leaveAfterSave) leaveSession(id) else revision++
    }
    fun close() {
        if(busy || leaving) return
        if(kind=="edit" && choosingExport && leaveAfterSave) {choosingExport=false;leaveAfterSave=false;gallery=true;return}
        if(sessionId.isNotEmpty() && kind=="edit" && !gallery && !choosingExport) {gallery=true;return}
        if(sessionId.isEmpty()) { back(); return }
        if(working || (kind == "split" && splitEdited)) { unsaved=true; return }
        val id = sessionId
        model.run {
            // A gallery callback can outlive the metadata it was composed with.
            // Read both flags from the committed session after any pending save.
            val latest = withContext(Dispatchers.IO) { utility.session(id) }
            if (id != sessionId || leaving) return@run
            when {
                latest.has("initialImportDocument") &&
                    !latest.optBoolean("initialImportSaved") -> cancelImport = true
                latest.optBoolean("dirty") -> unsaved = true
                else -> leaveSession(id)
            }
        }
    }

    BackHandler { close() }
    if (leaving && discarding) {
        Scaffold { padding ->
            Column(Modifier.fillMaxSize().padding(padding), verticalArrangement=Arrangement.Center,
                horizontalAlignment=Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text("Cancelling safely…",Modifier.padding(16.dp))
            }
        }
        return
    }
    if (initialSession.isNotEmpty() && sessionId == initialSession && session == null) {
        Scaffold(topBar = { FolioTopBar(
            title = { DocumentBarTitle(openingTitle.ifBlank { "PDF document" }) },
            expandedHeight = documentBarHeight(), translucent = true,
            navigationIcon = { IconButton(onClick = ::close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        ) }) { padding ->
            DestinationLoading("Opening PDF", Modifier.fillMaxSize().padding(padding))
        }
        return
    }
    val destinationType=if(kind in listOf("split","raster")) "groups" else "pdf"
    val rememberedFolder by produceState<Uri?>(null,destinationType,folderRevision) { value=withContext(Dispatchers.IO) { utility.rememberedDestination(destinationType) } }
    val folderLabel by produceState("",rememberedFolder) { value=rememberedFolder?.let { withContext(Dispatchers.IO) { runCatching { utility.parentFolderName(it) }.getOrDefault("Selected folder") } }.orEmpty() }
    fun inputsReady() {
        val j=utility.session(sessionId); val names=j.getJSONArray("names")
        title=when(kind) { "merge" -> j.getJSONArray("order").let { order -> (0 until order.length()).joinToString(" ") { pdfFileStem(names.getString(order.getInt(it))) } }+" merged"; "edit" -> pdfFileStem(names.getString(0))+" edited"; else -> pdfFileStem(names.getString(0)) }
        if(!addingMerge) {
            splitEdited = false
            ranges = if (kind == "split") j.getJSONArray("counts").getInt(0).let { if (it == 1) "1" else "1-$it" } else ""
            quality = PdfQuality.ORIGINAL
        }
        if(kind=="edit") {gallery=true;selectedPdfPage=0}; addingMerge=false; passwordDialog=false; password=""; picked=emptyList(); revision++
    }
    val analysis = kind in listOf("ocr","figures","word")
    fun clearPicker() {
        passwordDialog=false
        inputError=""
        needsPassword=false
        password=""
        picked=emptyList()
    }
    suspend fun beginAnalysis(id:String) {
        val tool = kind
        withContext(Dispatchers.IO) {
            try {
                utility.save(id,utility.session(id).put("kind","analysis").put("analysisTool",tool))
                utility.analyze(id,mode=if (tool == "ocr") inputMode else OcrMode.LAYOUT_AWARE,replaceOcr=tool=="ocr")
            } catch (failure:Exception) {
                withContext(kotlinx.coroutines.NonCancellable) { utility.cancelAndDiscard(id) }
                throw failure
            }
        }
        analysisSession=id
        analysisTool=tool
    }
    suspend fun compositionReady(id:String) {
        if (sessionId.isBlank()) {
            val label=withContext(Dispatchers.IO) { utility.session(id).getJSONArray("names").getString(0) }
            title=if (label=="Images") "Photos " + java.time.LocalDate.now() else label
            quality=PdfQuality.ORIGINAL
        }
        sessionId=id
        kind="generate"
        chooseDocs=false
        revision++
    }
    fun acceptInput() {
        val inputs=picked.map(Uri::parse)
        val secret=password
        model.run {
            try {
                when {
                    analysis -> beginAnalysis(utility.open("analysis",inputs,secret))
                    kind=="generate" || kind=="images" -> compositionReady(utility.addInputs(sessionId,inputs,password=secret))
                    else -> {
                        if(addingMerge) utility.addMergeInputs(sessionId,inputs,secret)
                        else sessionId=utility.open(kind,inputs,secret)
                        inputsReady()
                    }
                }
                clearPicker()
            } catch (cancel:kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (failure:Exception) {
                needsPassword=generateSequence<Throwable>(failure) { it.cause }.any {
                    it.javaClass.simpleName.contains("BadPassword") || it.message?.contains("password",true)==true
                }
                inputError=when {
                    needsPassword -> if(secret.isBlank()) "This PDF needs its owner password." else "Incorrect password. Try again or choose a different file."
                    failure is SecurityException -> "Access expired. Choose the file again."
                    failure is IllegalArgumentException && failure.message?.startsWith("Choose") == true -> failure.message.orEmpty()
                    else -> "Unable to open the selected file. Check that it is readable and supported."
                }
                passwordDialog=true
            }
        }
    }
    fun acceptFolio(document:String) {
        model.run {
            chooseManaged=false
            if (analysis) beginAnalysis(utility.openFolioInput("analysis",document))
            else {
                if(kind=="edit") sessionId=utility.openManaged(document)
                else if(addingMerge) utility.addFolioMergeInput(sessionId,document)
                else sessionId=utility.openFolioInput(kind,document)
                inputsReady()
                savedFolio=false
            }
        }
    }
    fun pickedFiles(uris:List<Uri>) {
        if(uris.isEmpty()) return
        picked=uris.map { it.toString() }
        acceptInput()
    }
    val pdfInput=rememberLauncherForActivityResult(PdfInputPicker(),::pickedFiles)
    val mergeInput=rememberLauncherForActivityResult(PdfInputPicker(true),::pickedFiles)
    val imageInput=rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50),::pickedFiles)
    fun pickDevice() {
        chooseSource=false
        when {
            kind=="generate" || kind=="images" -> mergeInput.launch(arrayOf("application/pdf","image/*"))
            kind=="merge" && !addingMerge -> mergeInput.launch(arrayOf("application/pdf"))
            else -> pdfInput.launch(arrayOf("application/pdf"))
        }
    }
    fun exportFolder(folder:Uri) { val id=sessionId; val outputTitle=title; val outputRanges = if (kind == "split") {
            val count = session?.optJSONArray("counts")?.optInt(0) ?: return
            try { SplitPlan.parse(ranges, count).ranges }
            catch (error: RuntimeException) { model.error.value = error.message; return }
        } else ranges
        val tree=kind in listOf("split","raster"); model.run {
        val target=if(tree) folder else utility.destinationFile(folder,outputTitle)
        utility.enqueue(id,target,tree,outputTitle,outputRanges,quality.takeIf { kind == "split" }); choosingExport=false; unsaved=false; revision++
    } }
    val folderDestination=rememberLauncherForActivityResult(PdfDestinationPicker()) { uri -> if(uri!=null) { model.run { val retained=withContext(Dispatchers.IO) { utility.rememberDestination(destinationType,uri) }; if(!retained) model.error.value="This provider granted temporary access only. Choose a folder again for your next export."; folderRevision++ }; if(!changingFolder) exportFolder(uri) }; changingFolder=false }
    fun chooseDestination() { model.run { val folder=withContext(Dispatchers.IO) { utility.rememberedDestination(destinationType) }; if(folder!=null) exportFolder(folder) else { changingFolder=false; folderDestination.launch(documentsLocation) } } }
    // The worker replaces the draft with a small receipt after the last output.
    val splitCount = session?.takeIf {
        kind == "split" && it.optString("kind") == "split" && it.optString("state") != "complete"
    }?.optJSONArray("counts")?.optInt(0)?.takeIf { it in 1..500 }
    val splitResult = remember(splitCount, ranges) {
        splitCount?.let { runCatching { SplitPlan.parse(ranges, it) } }
    }
    val composition = remember(session) { session?.composition().orEmpty() }
    val rasterError = remember(kind,session,ranges) {
        if (kind=="raster" && session?.has("counts")==true)
            runCatching { pageSelection(ranges,session.getJSONArray("counts").getInt(0)) }.exceptionOrNull()?.message
        else null
    }
    val dockVisible = sessionId.isEmpty() && initialSession.isEmpty() && libraryDock != null
    val backdrop = rememberDockBackdrop(dockVisible)
    if(sessionId.isNotEmpty() && session?.getString("kind")=="edit" && session.optString("state")!="complete" && active?.state!=WorkInfo.State.SUCCEEDED && !choosingExport && !working) {
        val pageState = requireNotNull(snapshot).pages
        val storedPages = remember(sourcePages, session, library.documents) {
            val sourceHash = session.optString("sourcePdfHash")
            val documentId = session.optString("folioDocument")
            if (sourceHash.isNotBlank() && library.documents.any {
                    it.id == documentId && it.pdfHash == sourceHash && it.pdfRevision > 0
                }) sourcePages else emptyList()
        }
        Box(Modifier.fillMaxSize().then(folioSectionEntrance(gallery, animateInitial = false))) {
        val importing = session.has("initialImportDocument") && (!session.optBoolean("initialImportSaved") || session.optBoolean("dirty"))
        if(gallery) PdfPageGallery(sessionId, pageState, pdfFileStem(session.getJSONArray("names").getString(0)),
            session.has("folioDocument"), model, selectedPdfPage, { close() },
            saveToFolio = if (importing) { {
                val id = sessionId
                model.run {
                    utility.persistInitialImport(id)
                    savedFolio = true
                    revision++
                }
            } } else null,
            saving = busy, importSaved = !importing && session.optBoolean("initialImportSaved"), reordered = { ordered ->
                val activeId = pageState.getOrNull(selectedPdfPage)?.id
                selectedPdfPage = ordered.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
                revision++
            }, searchMatch = searchMatch, sourcePages = storedPages, galleryReady = galleryReady
        ) { index -> selectedPdfPage = index; searchMatch = false; gallery = false }
        else PdfUtilityEditor(sessionId, pageState, model, ::close, { choosingExport = true }, { revision++ },
            initialPage = selectedPdfPage, showGallery = { gallery = true }, pageSelected = { selectedPdfPage = it },
            importing = importing)
        }
    } else Scaffold(modifier=Modifier.workspaceSwipe(sessionId.isEmpty() && !busy && !chooseSource && !chooseManaged && !chooseDocs && !licenses,false,back),topBar={ Box(motion.fillMaxWidth()) { FolioTopBar(title={ Text(if (splitCount != null) "Split PDF" else "PDF workspace") },navigationIcon={ IconButton(onClick=::close,enabled=!busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack,"Back") } },actions={if(sessionId.isNotEmpty()) Box {
        FolioOverflowButton("PDF operation menu", { operationMenu = true })
        FolioOverflowMenu(operationMenu,{operationMenu=false},when(kind) {"merge" -> "Merge PDF"; "split" -> "Split PDF"; "raster" -> "PDF to Image"; "images" -> "Image to PDF"; "edit" -> "Edit PDF"; else -> "Generate PDF"}) {
            FolioMenuItem(label="Discard operation",enabled=!working && !busy,onClick={operationMenu=false;unsaved=true})
        }
    }}) } }, bottomBar = {
        if (dockVisible) {
            FolioDock(true, !busy, backdrop, dockLens, library = libraryDock, workspace = {})
        }
    }) { padding ->
        if (splitCount != null && !working) {
            val failed = active?.state in listOf(WorkInfo.State.FAILED, WorkInfo.State.CANCELLED)
            key(sessionId) {
                SplitEditor(
                    utility, sessionId, title, splitCount, ranges,
                    edit = { ranges = it; splitEdited = true },
                    plan = splitResult?.getOrNull(),
                    error = splitResult?.exceptionOrNull()?.message,
                    quality = quality,
                    changeQuality = { quality = it; splitEdited = true },
                    folder = rememberedFolder?.let { folderLabel.ifBlank { "Selected folder" } },
                    changeFolder = { changingFolder = true; folderDestination.launch(rememberedFolder) },
                    save = ::chooseDestination,
                    discard = { unsaved = true },
                    busy = busy,
                    failure = if (failed) (active?.outputData?.getString("error") ?: "Export interrupted.") +
                        " Save again to resume. Changing the split or quality starts a new set." else null,
                    modifier = Modifier.padding(padding).consumeWindowInsets(padding).then(motion)
                )
            }
            return@Scaffold
        }
        val bottom = if (dockVisible) padding.calculateBottomPadding() + 16.dp else 16.dp
        val toolsScroll = if (sessionId.isEmpty()) workspaceScroll else rememberLazyListState()
        var toolsViewport by remember { mutableStateOf(Rect.Zero) }
        LazyColumn(Modifier.fillMaxSize().dockContentPadding(padding, dockVisible).then(backdrop?.source ?: Modifier) .then(motion).onGloballyPositioned { toolsViewport = it.boundsInRoot() },
            state = toolsScroll, contentPadding=PaddingValues(start=16.dp,top=16.dp,end=16.dp,bottom=bottom),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(sessionId.isEmpty()) {
                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                if (libraryReceipt.isNotBlank()) item {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text("PDF saved in Folio",Modifier.weight(1f),color=MaterialTheme.colorScheme.primary)
                        TextButton({ open(libraryReceipt) }) { Text("Open") }
                    }
                }
                if(completed) item { Text(savedFolder?.let { "PDFs saved in $it" } ?: "Export verified in device storage",color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.titleSmall) }
                items(listOf("Split PDF" to "split","Merge PDF" to "merge","Image to PDF" to "images","PDF to Image" to "raster","Edit PDF" to "edit","Generate PDF" to "generate","OCR PDF" to "ocr","Extract Images and Figures" to "figures","PDF to Word" to "word")) { (label,key) ->
                    Surface(onClick={ completed=false; libraryReceipt=""; splitReceipt=null; kind=key; addingMerge=false; when(key) { "ocr","figures","word" -> selectAnalysis(key); "edit","split","merge","raster","generate" -> chooseSource=true; "images" -> imageInput.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)); else -> pdfInput.launch(arrayOf("application/pdf")) } },enabled=!busy,shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha=.94f),border=BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(18.dp),verticalAlignment=Alignment.CenterVertically) { Icon(when(key) { "edit" -> Icons.Outlined.Edit; "images" -> Icons.Outlined.PhotoLibrary; "raster" -> Icons.Outlined.Image; "generate" -> Icons.Outlined.Description; else -> Icons.Outlined.PictureAsPdf },null,tint=MaterialTheme.colorScheme.primary); Text(label,Modifier.weight(1f).padding(start=16.dp),style=MaterialTheme.typography.titleMedium); Icon(Icons.Outlined.ChevronRight,null) }
                    }
                }
                item { TextButton(onClick={ licenses=true }) { Text("PDF licenses and attribution") } }
            } else {
                item { Text(when(kind) { "split" -> "Split PDF"; "merge" -> "Merge PDF"; "raster" -> "PDF to Image"; "images" -> "Image to PDF"; "edit" -> "Export edited PDF"; else -> "Generate PDF" },style=MaterialTheme.typography.headlineSmall) }
                if(session==null || session.optString("state")=="complete") item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else if(working) item { val done=active?.progress?.getInt("done",0) ?: 0; val total=active?.progress?.getInt("total",0) ?: 0; Text("Exporting to device storage…"); if(total>0) { LinearProgressIndicator(progress={ done.toFloat()/total },modifier=Modifier.fillMaxWidth()); Text("$done of $total") } else LinearProgressIndicator(Modifier.fillMaxWidth()); OutlinedButton(onClick={ active?.let { utility.work.cancelWorkById(it.id) } }) { Text("Cancel export") } }
                else {
                    if(active?.state==WorkInfo.State.FAILED || active?.state==WorkInfo.State.CANCELLED) item { Text(active.outputData.getString("error") ?: "Export interrupted. Finished files remain at your destination; retry continues remaining work.",color=MaterialTheme.colorScheme.error); Button(onClick={ model.run { val j=utility.session(sessionId); utility.enqueue(sessionId,Uri.parse(j.getString("destination")),j.getBoolean("tree"),j.getString("title"),j.optString("selection")); choosingExport=false; revision++ } }) { Text("Retry export") } }
                    if (composition.isNotEmpty()) item {
                        PdfComposer(sessionId,composition,model,busy,{chooseSource=true}) { revision++ }
                    }
                    item { OutlinedTextField(title,{ title=it.take(180) },label={ Text(if(kind in listOf("split","raster")) "Output folder uses original PDF name" else "Output filename") },enabled=!busy && kind !in listOf("split","raster"),singleLine=true,modifier=Modifier.fillMaxWidth()) }
                    if(kind=="edit" && (importIntoFolio || session!!.has("folioDocument"))) item {
                        if(savedFolio) Text("PDF saved in Folio",color=MaterialTheme.colorScheme.primary)
                        if(session!!.has("folioDocument")) OutlinedButton(onClick={ model.run { val id=sessionId;utility.saveToFolio(id,title,true);finishFolioSave(id) } },enabled=!busy,modifier=Modifier.fillMaxWidth()) { Text("Overwrite Existing PDF in Folio") }
                        OutlinedButton(onClick={ model.run { val id=sessionId;if(importIntoFolio && session!!.has("initialImportDocument")) utility.persistInitialImport(id) else utility.saveToFolio(id,title);finishFolioSave(id) } },enabled=!busy,modifier=Modifier.fillMaxWidth()) { Text(if(importIntoFolio && !session!!.has("folioDocument")) "Import PDF into Folio" else "Save as New PDF in Folio") }
                    }
                    if(kind=="raster") item { OutlinedTextField(ranges,{ if(it.length<=5000) ranges=it },enabled=!busy,isError=rasterError!=null,supportingText={rasterError?.let { Text(it) }},label={ Text("Pages or ranges") },placeholder={ Text("All pages, or 1,3-5") },modifier=Modifier.fillMaxWidth()); Text("PNG images at up to 3000 px, grouped in a folder named after the source.",style=MaterialTheme.typography.bodySmall) }
                    if(kind=="merge" && session!=null) item {
                        val order=session!!.getJSONArray("order").let { a -> List(a.length()) { a.getInt(it) } }
                        Text("Drag to arrange merge order",style=MaterialTheme.typography.titleMedium)
                        OutlinedButton(onClick={ addingMerge=true; chooseSource=true },enabled=!busy) { Icon(Icons.Outlined.Add,null,Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Add PDF") }
                        if(order.size<2) Text("Add another PDF to merge.",style=MaterialTheme.typography.bodySmall)
                        ReorderList(order.map { it.toString() },{ key -> pdfFileStem(session!!.getJSONArray("names").getString(key.toInt()))+" - "+session!!.getJSONArray("counts").getInt(key.toInt())+" pages" }, toolsScroll, { toolsViewport }, trailing={ key ->
                            IconButton(onClick={ utility.removeMergeInput(sessionId,key.toInt()); val j=utility.session(sessionId); title=j.getJSONArray("order").let { list -> (0 until list.length()).joinToString(" ") { pdfFileStem(j.getJSONArray("names").getString(list.getInt(it))) } }+" merged"; revision++ },enabled=!busy) { Icon(Icons.Outlined.Close,"Remove PDF ${key.toInt()+1}") }
                        }) { ordered -> val j=utility.session(sessionId).put("order",JSONArray(ordered.map(String::toInt))); utility.save(sessionId,j); title=ordered.joinToString(" ") { pdfFileStem(j.getJSONArray("names").getString(it.toInt())) }+" merged"; revision++ }
                    }
                    item { if(rememberedFolder!=null) { Text("Destination: $folderLabel",style=MaterialTheme.typography.bodyMedium); OutlinedButton(onClick={ changingFolder=true; folderDestination.launch(rememberedFolder) },enabled=!busy) { Text("Change destination folder") } } }
                    if(kind !in listOf("raster","edit")) item { Text("PDF quality",style=MaterialTheme.typography.labelLarge); Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) { PdfQuality.entries.forEach { q -> FilterChip(quality==q,{ val id=sessionId
                        model.run {
                            withContext(Dispatchers.IO) { utility.save(id,utility.session(id).put("quality",q.name)) }
                            quality=q
                            revision++
                        }
                    },enabled=!busy,label={ Text(q.name.lowercase().replaceFirstChar(Char::uppercase)) }) } } }
                    if(composition.isNotEmpty()) item {
                        OutlinedButton(onClick={
                            model.saveComposition(sessionId,title)
                        },enabled=!busy && title.isNotBlank(),modifier=Modifier.fillMaxWidth()) { Text("Save to Folio") }
                        if(importing!=null) {
                            LinearProgressIndicator(progress={importing.progress},modifier=Modifier.fillMaxWidth())
                            TextButton(onClick={ model.cancelCompositionSave() }) { Text("Cancel import") }
                        }
                    }
                    item { Button(onClick={ if(kind=="raster") { val count=session!!.getJSONArray("counts").getInt(0); try { pageSelection(ranges,count); chooseDestination() } catch(t:Exception) { model.error.value=t.message } } else chooseDestination() },enabled=title.isNotBlank() && rasterError==null && !busy && (kind!="merge" || session!!.getJSONArray("order").length()>=2),modifier=Modifier.fillMaxWidth()) { Text(if(composition.isNotEmpty()) "Save to device" else if(kind=="edit" && session!!.has("folioDocument")) "Save to Storage" else if(rememberedFolder==null) "Choose destination and export" else if(kind=="raster") "Export images" else "Export PDF") }; if(kind=="edit") OutlinedButton(onClick={ choosingExport=false;leaveAfterSave=false },modifier=Modifier.fillMaxWidth()) { Text(if(gallery) "Return to PDF gallery" else "Return to PDF editor") }; OutlinedButton(colors=ButtonDefaults.outlinedButtonColors(contentColor=MaterialTheme.colorScheme.error),onClick={ unsaved=true },enabled=!busy,modifier=Modifier.fillMaxWidth()) { Text("Discard operation") } }
                }
            }
        }
    }
    if(passwordDialog) FolioDialog(
        onDismissRequest={if(!busy) clearPicker()},
        title={ Text(if(needsPassword) "Open protected PDF" else "Couldn’t open file") },
        text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Text(inputError,color=MaterialTheme.colorScheme.error)
                if(needsPassword) OutlinedTextField(password,{password=it},label={ Text("Owner password") },
                    visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation(),singleLine=true)
                if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton={
            if(needsPassword) Button(onClick=::acceptInput,enabled=!busy && password.isNotEmpty()) { Text("Open") }
            else Button({clearPicker();pickDevice()},enabled=!busy) { Text("Choose another") }
        },
        dismissButton={TextButton(::clearPicker,enabled=!busy) { Text("Cancel") }}
    )
    if (requestLayout) LayoutDownloadDialog(layoutStore, dismiss = { requestLayout = false }) {
        requestLayout = false
        inputMode = OcrMode.LAYOUT_AWARE
        chooseSource = true
    }
    if(chooseSource && !requestLayout) PdfSourceDialog(when(kind) {
        "split" -> "Split PDF"
        "merge" -> if(addingMerge) "Add PDF" else "Merge PDF"
        "raster" -> "PDF to Image"
        "ocr" -> "OCR PDF"
        "figures" -> "Images and figures"
        "word" -> "PDF to Word"
        "generate" -> "Generate PDF"
        else -> "Edit PDF"
    },::pickDevice,{
        chooseSource=false
        if(kind=="generate") chooseDocs=true else chooseManaged=true
    },{ chooseSource=false }, pdfOnly = !analysis && kind != "generate", options = if (kind != "ocr") null else ({
        val status by layoutStore.state.collectAsStateWithLifecycle()
        Column {
            OcrMode.entries.reversed().forEach { mode ->
                FilterChip(inputMode == mode, onClick = {
                    if (mode == OcrMode.LAYOUT_AWARE && status != LayoutStatus.Ready) requestLayout = true
                    else inputMode = mode
                }, label = { Text(mode.label) }, leadingIcon = {
                    if (inputMode == mode) Icon(Icons.Outlined.Check, null, Modifier.size(18.dp))
                    else if (mode == OcrMode.LAYOUT_AWARE && status != LayoutStatus.Ready)
                        Icon(Icons.Outlined.Download, "Download layout model", Modifier.size(18.dp))
                })
            }
        }
    }))
    if(chooseManaged) {
        if(analysis) FolioPageChooser(model,false,{chooseManaged=false},selectDocument=::acceptFolio) {}
        else ManagedPdfChooser(model,{chooseManaged=false},::acceptFolio)
    }
    if(chooseDocs) FolioPageChooser(model,false,{ if(!busy) chooseDocs=false },source=FolioSource.SCANS) { selected ->
        model.run {
            chooseDocs=false
            compositionReady(utility.addInputs(sessionId,pages=selected))
        }
    }
    if(cancelImport) FolioDialog(onDismissRequest={cancelImport=false},title={Text("Cancel Import?")},text={Text("This PDF has not been saved to Folio. Do you want to cancel the import? Your original file will remain unchanged.")},confirmButton={OutlinedButton(colors=ButtonDefaults.outlinedButtonColors(contentColor=MaterialTheme.colorScheme.error),onClick=discard@{if(leaving) return@discard;val id=sessionId;model.run { leaveSession(id, cancelWork = true) }}) {Text("Discard Import")}},dismissButton={TextButton(onClick={cancelImport=false}) {Text("Keep Importing")}})
    if(unsaved) FolioDialog(
        onDismissRequest={ unsaved=false },
        title={ Text("Leave with unsaved changes?") },
        text={ Text(if (kind == "split") "Save your PDFs or discard this split. The original stays unchanged."
            else "Export a new file to keep your work, or discard this temporary session. The source and Folio documents remain unchanged.") },
        confirmButton={
            Column(Modifier.padding(bottom=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp),horizontalAlignment=Alignment.End) {
                Button(onClick={
                    unsaved = false
                    if (kind == "split") chooseDestination()
                    else if (composition.isNotEmpty()) Unit
                    else { choosingExport = true; leaveAfterSave = true }
                }, enabled = !working && !busy && (kind != "split" || splitResult?.isSuccess == true)) {
                    Text(if (composition.isNotEmpty()) "Return to save options" else "Save and Export")
                }
                OutlinedButton(colors=ButtonDefaults.outlinedButtonColors(contentColor=MaterialTheme.colorScheme.error),onClick=leave@{ if(leaving) return@leave;val discardId=sessionId;model.run { leaveSession(discardId, cancelWork = true) } }) { Text(if(working) "Discard and Leave" else "Discard Changes and Leave") }
                TextButton(onClick={ unsaved=false }) { Text(if(working) "Continue Processing" else "Continue Editing") }
            }
        }
    )
    if(licenses) FolioDialog(onDismissRequest={ licenses=false },title={ Text("PDF licenses") },text={ Text("iText Community 9.8.0, AGPL-3.0; Copyright iText Group NV. Bouncy Castle, MIT. PDFium and PdfiumAndroidKt, BSD/Apache-2.0. PP-DocLayoutV3, Apache-2.0. Corresponding source, license notices and build instructions accompany Folio's source bundle.") },confirmButton={ Button(onClick={ licenses=false }) { Text("Close") } })
}
