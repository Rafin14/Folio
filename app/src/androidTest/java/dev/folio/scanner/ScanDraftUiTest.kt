package dev.folio.scanner

import android.graphics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.pdf.PdfWorkerDependencies
import dev.folio.scanner.processing.Corner
import dev.folio.scanner.processing.Geometry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.*

class ScanDraftUiTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    @Test fun cleanupAndTrailingAcceptAction() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repo = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).pdfs().documents
        val bitmap = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawText("Invoice No. 21, balance 15.09", 65f, 125f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 43f })
        val bytes = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it); it.toByteArray() }
        bitmap.recycle()
        val name = "Cleanup test " + java.util.UUID.randomUUID().toString().take(6)
        val doc = runBlocking { repo.create(name) }
        fun click(label: String) {
            compose.waitUntil(30000) { compose.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(label).performClick()
        }
        fun screenshot(name: String) {
            if (InstrumentationRegistry.getArguments().getString("captureCleanup") != "true") return
            compose.waitForIdle()
            // Capture the settled platform frame after Compose has advanced its test clock.
            instrumentation.waitForIdleSync()
            android.os.SystemClock.sleep(500)
            androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
                .takeScreenshot(File(context.getExternalFilesDir(null), "$name.png"))
        }
        try {
            runBlocking {
                val id = repo.stageScan(doc, bytes.inputStream())
                repo.cropDraft(id, Geometry.full)
            }
            click(name)
            click("Continue unfinished scan")
            click("Confirm crop")
            compose.waitUntil(30000) { compose.onAllNodes(hasText("Accept page") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Black & White").performScrollTo().performClick()
            compose.waitUntil(30000) { compose.onAllNodes(hasText("Accept page") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            screenshot("accept")
            val accept = compose.onNodeWithText("Accept page").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val redo = compose.onNodeWithContentDescription("Redo filter edit").fetchSemanticsNode().boundsInRoot
            assertTrue(accept.left >= redo.right)
            assertTrue(kotlin.math.abs(accept.center.y - redo.center.y) < 4f)
            compose.onNodeWithText("Adjustments").performScrollTo().performClick()
            compose.onNodeWithText("Balanced").assertIsSelected()
            screenshot("cleanup")
            compose.onNodeWithText("Strong").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Undo filter edit").performClick()
            compose.onNodeWithText("Balanced").assertIsSelected()
            compose.onNodeWithContentDescription("Redo filter edit").performClick()
            compose.onNodeWithText("Strong").assertIsSelected()
            click("Done")
            click("Accept page")
            compose.waitUntil(30000) { compose.onAllNodesWithText("Page 1").fetchSemanticsNodes().isNotEmpty() }
            val saved = runBlocking { repo.dao.pages(doc).single() }
            assertEquals(85, dev.folio.scanner.processing.Enhancement.parse(saved.enhancement).cleanup)
        } finally { runBlocking { repo.purgeForTest(doc) } }
    }

    @Test fun backConfirmsEveryUnsavedStageRecreationRetakeAndManualFallback() {
        val instrumentation=InstrumentationRegistry.getInstrumentation()
        val repo=EntryPointAccessors.fromApplication(instrumentation.targetContext,PdfWorkerDependencies::class.java).pdfs().documents
        val bitmap=Bitmap.createBitmap(600,800,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
        val bytes=try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,95,it); it.toByteArray() } } finally { bitmap.recycle() }
        val name = "Unfinished scan UI " + java.util.UUID.randomUUID().toString().take(8)
        val doc=runBlocking { repo.create(name) }
        val draft=runBlocking {
            repo.stageScan(doc,ByteArrayInputStream(bytes)).also { id ->
                repo.cropDraft(id, Geometry.full.map { Corner(.25 + it.x / 2, .25 + it.y / 2) })
            }
        }
        fun keepEditing(back: String) {
            compose.onNodeWithContentDescription(back).performClick()
            compose.onNodeWithText("Discard this scan?").assertIsDisplayed()
            compose.onNodeWithText("Keep editing").performClick()
        }
        fun ready() { compose.waitUntil(30000) { compose.onAllNodes(hasText("Accept page") and isEnabled()).fetchSemanticsNodes().isNotEmpty() } }
        try {
            compose.waitUntil(15000) { compose.onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(name).performClick()
            compose.waitUntil(15000) { compose.onAllNodesWithText("Continue unfinished scan").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Continue unfinished scan").performClick()
            compose.waitUntil(15000) { compose.onAllNodes(hasText("Confirm crop") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Fit image").assertIsDisplayed().performClick()
            compose.onNodeWithText("Fit image").assertDoesNotExist()
            compose.onNodeWithText("Fit crop").assertIsDisplayed().performClick()
            compose.onNodeWithText("Fit image").assertIsDisplayed()
            keepEditing("Cancel crop") // Original capture is unsaved even without adjustments.
            compose.onNodeWithText("Full image").assertIsDisplayed().performClick()
            val density=compose.activity.resources.displayMetrics.density
            compose.onNodeWithContentDescription("Crop corners").performTouchInput {
                val rect=dev.folio.scanner.ui.fit(width.toFloat(),height.toFloat(),.75f,24f*density)
                swipe(androidx.compose.ui.geometry.Offset(rect[0],rect[1]),androidx.compose.ui.geometry.Offset(rect[0]+rect[2]*.08f,rect[1]+rect[3]*.08f),500)
            }
            keepEditing("Cancel crop")
            compose.onNodeWithText("Adjust").performClick()
            compose.onNodeWithContentDescription("Top left horizontal position").performSemanticsAction(SemanticsActions.SetProgress) { it(.1f) }
            compose.onNodeWithContentDescription("Top left vertical position").performSemanticsAction(SemanticsActions.SetProgress) { it(.1f) }
            compose.onNodeWithText("Done").performClick(); keepEditing("Cancel crop")
            compose.onNodeWithText("Confirm crop").performClick(); ready(); keepEditing("Cancel editing")
            compose.onNodeWithText("Grayscale").performScrollTo().performClick(); ready(); keepEditing("Cancel editing")
            compose.onNodeWithText("Lighten").performScrollTo().performClick().assertIsSelected()
            compose.onNodeWithContentDescription("Undo filter edit").performClick()
            compose.onNodeWithText("Lighten").assertIsNotSelected()
            compose.onNodeWithContentDescription("Redo filter edit").performClick()
            compose.onNodeWithText("Lighten").assertIsSelected()
            compose.onNodeWithText("Grayscale").performScrollTo().assertIsSelected()
            compose.onNodeWithText("Adjustments").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Brightness").performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(20f) }; ready(); compose.onNodeWithText("Done").performClick(); keepEditing("Cancel editing")
            compose.onNodeWithText("Rotate",substring=false).performScrollTo().performClick(); ready(); keepEditing("Cancel editing")
            compose.activityRule.scenario.recreate(); ready()
            androidx.test.uiautomator.UiDevice.getInstance(instrumentation).pressBack()
            compose.waitUntil(15000) { compose.onAllNodesWithText("Discard this scan?").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Discard this scan?").assertIsDisplayed(); compose.onNodeWithText("Keep editing").performClick()
            assertTrue(runBlocking { repo.dao.pages(doc).isEmpty() })
            assertArrayEquals(bytes,runBlocking { File(repo.draft(draft).original).readBytes() })
            compose.onNodeWithText("Retake").performScrollTo().performClick()
            compose.waitUntil(15000) { compose.onAllNodesWithText("Scan document").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(runBlocking { repo.drafts(doc).isEmpty() }); assertTrue(runBlocking { repo.dao.pages(doc).isEmpty() })
            compose.onNodeWithContentDescription("Cancel scanning").performClick()
            val discard=runBlocking { repo.stageScan(doc,ByteArrayInputStream(bytes)) }
            compose.activityRule.scenario.recreate()
            compose.waitUntil(15000) { compose.onAllNodesWithText("Continue unfinished scan").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Continue unfinished scan").performClick()
            compose.waitUntil(15000) { compose.onAllNodes(hasText("Confirm crop") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Cancel crop").performClick(); compose.onNodeWithText("Discard",substring=false).performClick()
            compose.waitUntil(15000) { compose.onAllNodesWithText("Add pages",useUnmergedTree=true).fetchSemanticsNodes().isNotEmpty() }
            assertTrue(runBlocking { repo.dao.pages(doc).isEmpty() }); assertFalse(File(instrumentation.targetContext.filesDir,"scan-drafts/$discard").exists())
        } finally { runBlocking { repo.purgeForTest(doc) } }
    }
}
