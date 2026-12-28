package dev.folio.scanner

import android.graphics.Bitmap
import com.itextpdf.kernel.geom.PageSize
import com.itextpdf.kernel.pdf.PdfDocument
import com.itextpdf.kernel.pdf.PdfReader
import com.itextpdf.kernel.pdf.PdfWriter
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.data.Page
import dev.folio.scanner.pdf.PdfWorkerDependencies
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class DocumentPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val repo get() = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).pdfs().documents

    @Test fun folderSearchDoesNotFilterContentsAndBackRestoresResults() {
        val token = System.nanoTime().toString()
        val folderName = "Receipts $token"
        val title = "Ticket $token"
        val folder = runBlocking {
            repo.createFolder(folderName)
            repo.dao.allFolders().single { it.name == folderName }.id
        }
        val document = runBlocking { repo.create(title, folder) }
        try {
            compose.waitUntil(15000) { compose.onNodeWithText(title).isDisplayed() }
            compose.onNodeWithText("Folders").performScrollTo().performClick()
            val search = compose.onNode(hasSetTextAction())
            search.performTextReplacement("Missing $token")
            compose.onNodeWithText("No matching folders").assertIsDisplayed()
            search.performTextReplacement(folderName)
            compose.onNodeWithText("1 document").assertIsDisplayed()
            compose.onNode(hasText(folderName) and hasClickAction() and !hasSetTextAction()).performClick()
            compose.waitUntil(10000) { compose.onNodeWithText(title).isDisplayed() }
            compose.onNodeWithText("Search documents").assertExists()
            UiDevice.getInstance(instrumentation).pressBack()
            compose.waitUntil(10000) {
                compose.onNode(hasText(folderName) and hasSetTextAction()).isDisplayed()
            }
            compose.onNodeWithText("1 document").assertIsDisplayed()
        } finally {
            runBlocking {
                repo.purgeForTest(document)
                repo.deleteFolder(folder)
            }
        }
    }

    @Test fun moveDialogRejectsInvalidPositionsAndPersistsTheSelectedPage() {
        val name = "Page move verification"
        val id = runBlocking { repo.create(name) }
        try {
            val initial = runBlocking {
                listOf(Color.RED, Color.GREEN, Color.BLUE).forEach { color ->
                    repo.importImage(id, ByteArrayInputStream(page(color)), detectDocument = false)
                }
                repo.dao.pages(id)
            }
            compose.waitUntil(15000) { compose.onNodeWithText(name).isDisplayed() }
            compose.onNodeWithText(name).performClick()
            compose.waitUntil(15000) { compose.onNodeWithContentDescription("Actions for page 1").isDisplayed() }
            compose.onNodeWithContentDescription("Actions for page 1").performClick()
            compose.onNodeWithText("Move page to...").performScrollTo().performClick()
            val input = compose.onNode(hasSetTextAction() and hasText("Page position"))
            val move = compose.onNodeWithText("Move", substring = false)
            input.assertIsFocused()
            compose.onNodeWithText("Current position: 1 of 3").assertIsDisplayed()
            move.assertIsNotEnabled()
            for (invalid in listOf("0", "-1", "letters", "4", "999999999999")) {
                input.performTextReplacement(invalid)
                move.assertIsNotEnabled()
            }
            input.performTextReplacement("1")
            move.performClick()
            assertEquals(initial, runBlocking { repo.dao.pages(id) })
            compose.onNodeWithContentDescription("Actions for page 1").performClick()
            compose.onNodeWithText("Move page to...").performScrollTo().performClick()
            input.performTextReplacement("3")
            capture("move-page")
            move.performClick()
            val expected = listOf(initial[1], initial[2], initial[0]).mapIndexed { index, page -> page.copy(position = index) }
            compose.waitUntil(15000) { runBlocking { repo.dao.pages(id) } == expected }
            compose.activityRule.scenario.recreate()
            compose.waitUntil(15000) { compose.onNodeWithContentDescription("Actions for page 1").isDisplayed() }
            assertEquals(expected, runBlocking { repo.dao.pages(id) })
            val staging = File(context.cacheDir, "move-test-$id")
            try {
                val images = runBlocking { repo.snapshotImages(id, staging) }
                expected.zip(images).forEach { (page, export) ->
                    assertArrayEquals(File(page.processedImageUri).readBytes(), export.readBytes())
                }
            } finally {
                staging.deleteRecursively()
            }
            assertRejectsMove(id, initial[1], 0)
            assertRejectsMove(id, initial[1], 4)
            runBlocking { repo.resetPageOrder(id); assertEquals(initial, repo.dao.pages(id)) }
        } finally {
            runBlocking { repo.purgeForTest(id) }
        }
    }

    @Test fun aLongTitleCanBeRevealedAndBothGalleryLayoutsRetainThePageLabel() {
        val name = "Archive " + "W".repeat(108)
        val pageName = "Appendix A: Supporting evidence and full supplemental material"
        val id = runBlocking { repo.create(name) }
        try {
            runBlocking {
                val page = repo.importImage(id, ByteArrayInputStream(page(Color.LTGRAY)), detectDocument = false)
                repo.renamePage(page, pageName)
            }
            compose.waitUntil(15000) { compose.onNodeWithText(name).isDisplayed() }
            compose.onNodeWithText(name).performClick()
            compose.waitUntil(15000) { compose.onNodeWithText(pageName).isDisplayed() }
            compose.onNodeWithText(name).assertIsDisplayed()
            compose.onNode(hasText(name) and hasClickAction()).assertIsDisplayed().performClick()
            compose.onNodeWithText("Document name").assertIsDisplayed()
            compose.onNode(hasAnyAncestor(isDialog()) and hasText(name), useUnmergedTree = true).assertExists()
            compose.onNodeWithText("Done").performClick()
            capture("adaptive-name-grid")
            val grid = compose.onNodeWithContentDescription("List view")
            val list = compose.onNodeWithContentDescription("Grid view")
            (if (grid.isDisplayed()) grid else list).performClick()
            compose.onNodeWithText(pageName).assertIsDisplayed()
            capture("adaptive-name-other-layout")
            compose.onNodeWithContentDescription("Back").performClick()
            compose.onNodeWithText("Folders").performScrollTo().performClick()
            val newFolder = compose.onNodeWithText("New folder")
            compose.waitUntil(10000) { newFolder.isDisplayed() }
            newFolder.performClick()
            compose.onNodeWithText("Folder name").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            capture("folder-action")
        } finally {
            runBlocking { repo.purgeForTest(id) }
        }
    }

    @Test fun savedPdfOpensAndMovesAPageInItsWorkingCopy() {
        val utility = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).utility()
        val source = File.createTempFile("move-pdf", ".pdf", context.cacheDir)
        PdfDocument(PdfWriter(source)).use { pdf ->
            listOf(210f, 310f, 410f).forEach { pdf.addNewPage(PageSize(it, 500f)) }
        }
        val name = "Saved PDF move verification"
        val id = runBlocking { repo.importPdf(source, name, utility.engine) }
        val original = runBlocking { requireNotNull(repo.dao.document(id)) }
        fun sessionId(): String? = File(context.filesDir, "pdf-utility").listFiles().orEmpty()
            .firstOrNull { folder -> runCatching { utility.session(folder.name).optString("folioDocument") == id }.getOrDefault(false) }
            ?.name
        try {
            compose.waitUntil(20000) { compose.onNodeWithText(name).isDisplayed() }
            compose.onNodeWithText(name).performClick()
            val action = compose.onNodeWithContentDescription("Actions for PDF page 1")
            compose.waitUntil(20000) { action.isDisplayed() }
            action.performClick()
            compose.onNodeWithText("Move page to...").performClick()
            compose.onNode(hasSetTextAction() and hasText("Page position")).performTextInput("3")
            compose.onNodeWithText("Move", substring = false).performClick()
            val working = requireNotNull(sessionId())
            compose.waitUntil(15000) { utility.pages(working).map { it.source } == listOf(2, 3, 1) }
            val export = runBlocking { utility.snapshotEdited(working) }
            try {
                PdfDocument(PdfReader(export)).use { pdf ->
                    assertEquals(listOf(310f, 410f, 210f), (1..3).map { pdf.getPage(it).pageSize.width })
                }
                assertEquals(original, runBlocking { repo.dao.document(id) })
            } finally { export.delete() }
        } finally {
            runBlocking { sessionId()?.let { utility.discard(it) }; repo.purgeForTest(id) }
            source.delete()
        }
    }

    private fun assertRejectsMove(id: String, page: Page, position: Int) {
        assertTrue(runBlocking { runCatching { repo.movePage(id, page.id, position) }.exceptionOrNull() } is IllegalArgumentException)
    }

    private fun capture(name: String) {
        UiDevice.getInstance(instrumentation).takeScreenshot(File(context.getExternalFilesDir(null), "motion-$name.png"))
    }

    private fun page(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(300, 420, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return try { ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() } }
        finally { bitmap.recycle() }
    }
}
