package dev.folio.scanner

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.folio.scanner.data.*
import dev.folio.scanner.ui.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.*

class FolioReleaseUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun shot(name: String) {
        compose.waitForIdle()
        val inst = InstrumentationRegistry.getInstrumentation()
        assertTrue(UiDevice.getInstance(inst).takeScreenshot(File(inst.targetContext.getExternalFilesDir(null), "$name.png")))
    }
    private fun waitFor(match: SemanticsMatcher) {
        compose.waitUntil(20000) { compose.onAllNodes(match).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun model(): LibraryViewModel {
        lateinit var vm: LibraryViewModel
        compose.runOnUiThread { vm = ViewModelProvider(compose.activity)[LibraryViewModel::class.java] }
        return vm
    }
    @Test fun compactFilteredLibrary() {
        val repo = model().repository
        val ids = mutableListOf<String>()
        try {
            runBlocking { repeat(12) { ids += repo.create("Receipt library $it") } }
            waitFor(hasSetTextAction())
            compose.onNode(hasSetTextAction()).performTextInput("Receipt")
            waitFor(hasText("Receipt library 11"))
            shot("results-keyboard")
            // Start inside the visible results, above the keyboard and navigation dock.
            compose.onRoot().performTouchInput {
                swipe(center.copy(y = height * .53f), center.copy(y = height * .12f), durationMillis = 320)
            }
            shot("results-drag")
            waitFor(hasTestTag("library-header") and hasStateDescription("Compact"))
            shot("results-compact")
            compose.onNodeWithContentDescription("Open Library search").performClick()
            waitFor(hasTestTag("library-header") and hasStateDescription("Expanded"))
            compose.onNode(hasSetTextAction()).assertTextContains("Receipt")
            compose.onAllNodesWithContentDescription("Close search").onFirst().performClick()
        } finally { runBlocking { ids.forEach { repo.purgeForTest(it) } } }
    }

    @Test fun pageCaptionsAndReferenceSize() {
        val vm = model()
        val repo = vm.repository
        val title = "Field notes " + java.util.UUID.randomUUID().toString().take(6)
        val id = runBlocking { repo.create(title) }
        try {
            val pages = runBlocking {
                listOf("North", "South").forEachIndexed { index, title ->
                    val image = Bitmap.createBitmap(700 + index * 200, 1000, Bitmap.Config.ARGB_8888)
                    image.eraseColor(Color.WHITE)
                    val bytes = ByteArrayOutputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 94, it); it.toByteArray() }
                    image.recycle()
                    repo.importImage(id, ByteArrayInputStream(bytes), detectDocument = false)
                    repo.renamePage(repo.dao.pages(id).last().id, title)
                }
                repo.dao.pages(id)
            }
            waitFor(hasText(title))
            compose.onNodeWithText(title).performClick()
            waitFor(hasContentDescription("Actions for North"))
            shot("page-captions")
            val name = compose.onNodeWithText("North",useUnmergedTree=true).fetchSemanticsNode().boundsInRoot
            val menu = compose.onNodeWithContentDescription("Actions for North").fetchSemanticsNode().boundsInRoot
            assertEquals(menu.center.y, name.center.y, 3f)
            compose.onNodeWithContentDescription("Document actions").performClick()
            compose.onNodeWithText("Make pages the same size").performClick()
            waitFor(hasText("Choose page"))
            compose.onNodeWithText("Apply one paper size to all 2 pages.").assertExists()
            compose.onNodeWithText("First page").performClick()
            compose.onNodeWithText("Match page 1", substring=true).assertExists()
            compose.onNodeWithText("Choose page").performClick()
            compose.onNodeWithContentDescription("Decrease reference page").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Increase reference page").performClick().assertIsNotEnabled()
            shot("reference-size")
            compose.onNode(hasSetTextAction()).performTextReplacement("0")
            compose.onNodeWithText("Apply page size").assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performTextReplacement("30")
            compose.onNodeWithText("Apply page size").assertIsNotEnabled()
            compose.onNode(hasSetTextAction()).performTextReplacement("2")
            compose.onNodeWithText("Apply page size").performScrollTo().performClick()
            compose.waitUntil(20000) { runBlocking { repo.dao.pages(id).all { it.layout() == pages[1].referenceLayout("Fit") } } }
        } finally { runBlocking { repo.purgeForTest(id) } }
    }

    @Test fun dismissUpdateWithoutInstalling() {
        compose.activityRule.scenario.onActivity { activity ->
            val updates = FolioUpdates(activity.application) { UpdateAsset("3.0.0",500000000L,"0".repeat(64)) }
            activity.setContent { FolioTheme("Dark") { UpdatePrompt(updates) } }
        }
        waitFor(hasText("Download"))
        shot("update-prompt")
        compose.onNodeWithText("Later").performClick()
        compose.onNodeWithText("Download").assertDoesNotExist()
    }
}
