package dev.folio.scanner

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.itextpdf.kernel.pdf.*
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.pdf.PdfWorkerDependencies
import dev.folio.scanner.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.regex.Pattern

class FinalReleaseUiTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    private val utility get()=EntryPointAccessors.fromApplication(context,PdfWorkerDependencies::class.java).utility()
    private fun screenshot(name:String) {
        compose.waitForIdle();Thread.sleep(400)
        val directory=File(context.getExternalFilesDir(null),"final-release-ui").apply {mkdirs()}
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).takeScreenshot(File(directory,"$name.png"))
    }
    private fun session(pageCount: Int = 3):Pair<String,File> {
        val source=File(context.cacheDir,"shared-images/Release sample ${UUID.randomUUID()}.pdf").apply {parentFile!!.mkdirs()}
        PdfDocument(PdfWriter(source)).use {pdf -> repeat(pageCount) {pdf.addNewPage(com.itextpdf.kernel.geom.PageSize(400f+it*100f,700f))}}
        return runBlocking {utility.open("edit",listOf(androidx.core.content.FileProvider.getUriForFile(context,"dev.folio.scanner.files",source)),initialImport=true)} to source
    }
    @Test fun multipleImageReviewRequiresANameAndExplainsTheNextStep() {
        var reviewed: String? = null
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                FolioTheme("AMOLED") {
                    NameDialog("Import images", "Document name", "", false, {}, imageCount = 4) { reviewed = it }
                }
            }
        }
        compose.onNodeWithText("Review 4 images before saving.").assertIsDisplayed()
        compose.onNodeWithText("Review images").assertIsNotEnabled()
        compose.onNodeWithText("Document name").performTextReplacement("Field notes")
        compose.onNodeWithText("Review images").assertIsEnabled()
        compose.waitForIdle()
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).waitForIdle()
        screenshot("review-four-images")
        compose.onNodeWithText("Review images").performClick()
        compose.runOnIdle { assertEquals("Field notes", reviewed) }
    }

    @Test fun pinchPanDrawingAndResetPreservePageNavigation() {
        val (id,source)=session()
        try {
            compose.activityRule.scenario.onActivity {activity -> val model=ViewModelProvider(activity)[LibraryViewModel::class.java];activity.setContent {FolioTheme("Dark") {PdfWorkspace(null,model,{},{},initialSession=id,importIntoFolio=true)}}}
            compose.waitUntil(15000) {compose.onAllNodesWithContentDescription("Open PDF page 1").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithContentDescription("Open PDF page 1").performClick()
            compose.waitUntil(15000) {compose.onAllNodesWithContentDescription("PDF page 1 canvas").fetchSemanticsNodes().isNotEmpty()}
            val canvas=compose.onNodeWithContentDescription("PDF page 1 canvas")
            canvas.performTouchInput {pinch(start0=center-Offset(40f,0f),end0=center-Offset(150f,0f),start1=center+Offset(40f,0f),end1=center+Offset(150f,0f),durationMillis=600)}
            compose.waitForIdle()
            assertFalse(canvas.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.StateDescription].contains("1.0"))
            canvas.performTouchInput {swipeLeft()}
            compose.onNodeWithText("Page 1 of 3").assertExists()
            compose.onNodeWithText("Draw",substring=false).performClick()
            canvas.performTouchInput {swipe(center-Offset(25f,25f),center+Offset(25f,25f),400)}
            compose.waitUntil {utility.pages(id).first().ink.isNotEmpty()}
            screenshot("editor-zoom-drawing-dark")
            compose.onNodeWithContentDescription("Fit page").performClick()
            compose.onNodeWithText("Drawing",substring=false).performClick()
            canvas.performTouchInput {swipeLeft()}
            compose.waitUntil {compose.onAllNodesWithText("Page 2 of 3").fetchSemanticsNodes().isNotEmpty()}
            assertEquals(3,utility.pages(id).size)
        } finally {runBlocking {utility.discard(id)};source.delete()}
    }
    @Test fun galleryLongPressDragPersistsOrderWithoutChangingSource() {
        val (id,source)=session();val original=source.readBytes();val document=utility.session(id).getString("initialImportDocument")
        try {
            compose.activityRule.scenario.onActivity {activity -> val model=ViewModelProvider(activity)[LibraryViewModel::class.java];activity.setContent {FolioTheme("Light") {PdfWorkspace(null,model,{},{},initialSession=id,importIntoFolio=true)}}}
            compose.waitUntil(15000) {compose.onAllNodesWithContentDescription("Open PDF page 3").fetchSemanticsNodes().isNotEmpty()}
            val first=compose.onNodeWithContentDescription("Open PDF page 1")
            val delta=compose.onNodeWithContentDescription("Open PDF page 3").fetchSemanticsNode().boundsInRoot.center-first.fetchSemanticsNode().boundsInRoot.center
            first.performTouchInput {down(center);advanceEventTime(800);moveTo(center+delta,delayMillis=500);up()}
            compose.waitUntil {utility.pages(id).map {it.source}==listOf(2,3,1)}
            screenshot("gallery-reordered-light")
            assertArrayEquals(original,source.readBytes())
            compose.onNodeWithText("Save to Folio").performClick()
            compose.waitUntil(30000) {runBlocking {utility.documents.dao.document(document)!=null}}
            assertEquals(listOf(2,3,1),utility.pages(id).map {it.source})
            val stored=runBlocking {utility.documents.dao.document(document)!!}
            utility.engine.read(File(utility.documents.directory(document),"pdf/${stored.pdfHash}.pdf")).use {pdf ->
                assertEquals(listOf(500f,600f,400f),(1..3).map {pdf.getPage(it).pageSize.width})
            }
            assertArrayEquals(original,source.readBytes())
            val managedId=runBlocking {utility.openManaged(document)}
            val storedBytes=File(utility.documents.directory(document),"pdf/${stored.pdfHash}.pdf").readBytes()
            try {
                compose.activityRule.scenario.onActivity {activity -> val model=ViewModelProvider(activity)[LibraryViewModel::class.java];activity.setContent {FolioTheme("Dark") {PdfWorkspace(null,model,{},{},initialSession=managedId)}}}
                compose.waitUntil(15000) {compose.onAllNodesWithContentDescription("Open PDF page 3").fetchSemanticsNodes().isNotEmpty()}
                val managedFirst=compose.onNodeWithContentDescription("Open PDF page 1")
                val managedDelta=compose.onNodeWithContentDescription("Open PDF page 3").fetchSemanticsNode().boundsInRoot.center-managedFirst.fetchSemanticsNode().boundsInRoot.center
                managedFirst.performTouchInput {down(center);advanceEventTime(800);moveTo(center+managedDelta,delayMillis=500);up()}
                compose.waitUntil {utility.pages(managedId).map {it.source}==listOf(2,3,1)}
                screenshot("managed-gallery-reordered-dark")
                assertArrayEquals(storedBytes,File(utility.documents.directory(document),"pdf/${stored.pdfHash}.pdf").readBytes())
            } finally {runBlocking {utility.discard(managedId)}}
        } finally {runBlocking {utility.discard(id);utility.documents.purgeForTest(document)};source.delete()}
    }
    @Test fun galleryKeepsScrollingWithFingerHeldAtEdge() {
        val (id, source) = session(pageCount = 14)
        val original = source.readBytes()
        try {
            compose.activityRule.scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
                activity.setContent { FolioTheme("Dark") { PdfWorkspace(null, model, {}, {}, initialSession = id) } }
            }
            val first = compose.onNodeWithContentDescription("Open PDF page 1")
            compose.waitUntil(15000) { first.isDisplayed() }
            val firstBounds = first.fetchSemanticsNode().boundsInRoot
            val trayTop = compose.onNodeWithText("Print").fetchSemanticsNode().boundsInRoot.top
            val start = firstBounds.center
            val nearBottom = Offset(start.x, trayTop - 12f)
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            val downTime = android.os.SystemClock.uptimeMillis()
            fun inject(action: Int, position: Offset) {
                val event = android.view.MotionEvent.obtain(
                    downTime, android.os.SystemClock.uptimeMillis(), action, position.x, position.y, 0
                )
                try {
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    assertTrue(automation.injectInputEvent(event, true))
                } finally { event.recycle() }
            }
            compose.mainClock.autoAdvance = false
            inject(android.view.MotionEvent.ACTION_DOWN, start)
            try {
                compose.mainClock.advanceTimeBy(850)
                inject(android.view.MotionEvent.ACTION_MOVE, nearBottom)
                compose.mainClock.advanceTimeBy(2600)
            } finally {
                inject(android.view.MotionEvent.ACTION_UP, nearBottom)
            }
            compose.mainClock.autoAdvance = true
            compose.waitUntil { utility.pages(id).indexOfFirst { it.source == 1 } >= 6 }
            assertArrayEquals(original, source.readBytes())
            screenshot("gallery-edge-scroll-dark")
        } finally {
            compose.mainClock.autoAdvance = true
            runBlocking { utility.discard(id) }
            source.delete()
        }
    }

    @Test fun sourceAndContextMenusFitAllThemes() {
        listOf("Light","Dark","AMOLED").forEach {theme ->
            compose.activityRule.scenario.onActivity {it.setContent {FolioTheme(theme) {PdfSourceDialog("Edit PDF",{},{},{})}}}
            compose.onNodeWithText("Select from Storage").assertIsDisplayed();compose.onNodeWithText("Folio Documents").assertIsDisplayed()
            screenshot("source-${theme.lowercase()}")
            compose.activityRule.scenario.onActivity {it.setContent {FolioTheme(theme) {FolioOverflowMenu(true,{},"OCR PDF") {listOf("OCR PDF","PDF to Word","Save text","Copy text","Export PDF","Share","Rename","Duplicate","Discard analysis session").forEachIndexed {i,label ->if(i>0) MenuSeparator();FolioMenuItem(label,{})}}}}}
            compose.onNodeWithContentDescription("Close menu").assertIsDisplayed();compose.onNodeWithText("Discard analysis session").assertIsDisplayed()
            screenshot("menu-${theme.lowercase()}")
        }
    }

    @Test fun importFooterFitsAndFiltersOpenAtLargeText() {
        val (id, source) = session()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        try {
            for (scale in listOf(1f, 1.6f)) {
                compose.activityRule.scenario.onActivity { activity ->
                    val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
                    activity.setContent {
                        val density = LocalDensity.current.density
                        CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                            FolioTheme("Dark") {
                                PdfWorkspace(null, model, {}, {}, initialSession = id, importIntoFolio = true)
                            }
                        }
                    }
                }
                compose.waitUntil(15000) { compose.onNodeWithText("Save to Folio").isDisplayed() }
                val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
                val minimum = 48f * context.resources.displayMetrics.density
                val labels = listOf("Filters", "Save to Folio")
                val actions = labels.map { label ->
                    compose.onNode(hasText(label) and hasClickAction()).assertIsDisplayed().assertIsEnabled()
                        .fetchSemanticsNode().boundsInRoot
                }
                actions.forEach { bounds ->
                    assertTrue("Full action must fit inside the viewport", bounds.left > root.left && bounds.right < root.right)
                    assertTrue("Action must retain its full touch target", bounds.height >= minimum - 1f)
                }
                assertTrue("Footer actions must not overlap", actions.zipWithNext().none { (a, b) -> a.overlaps(b) })
                compose.onNodeWithText("Save to Folio").assertIsDisplayed()
                compose.onNodeWithText("3 pages · Import PDF").assertIsDisplayed()
                device.waitForIdle()
                Thread.sleep(1000)
                screenshot(if (scale == 1f) "pdf-footer-narrow" else "pdf-footer-large-text")
                compose.onNodeWithContentDescription("PDF page gallery").performTouchInput { swipeUp() }
                compose.waitForIdle()
                val last = compose.onNodeWithContentDescription("Select PDF page 3").fetchSemanticsNode().boundsInRoot
                assertTrue("Last page controls must scroll above the tray", last.bottom <= actions.minOf { it.top })
            }
            compose.onNodeWithText("Export").assertDoesNotExist()
            compose.onNodeWithText("Filters").performTouchInput { click() }
            compose.waitUntil(15000) { compose.onNodeWithText("Apply to all 3 pages").isDisplayed() }
            val title = compose.onNode(hasText("Filters") and hasAnyAncestor(isDialog()))
            title.assertIsDisplayed()
            title.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult) { read ->
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                assertTrue(read(layouts))
                assertEquals(1, layouts.single().lineCount)
                assertFalse(layouts.single().isLineEllipsized(0))
            }
            screenshot("import-filters-large-text")
            compose.onNodeWithContentDescription("Cancel filters").performClick()
        } finally {
            runBlocking { utility.discard(id) }
            source.delete()
        }
    }
}
