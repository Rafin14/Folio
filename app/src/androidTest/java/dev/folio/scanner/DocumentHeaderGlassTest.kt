package dev.folio.scanner

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import androidx.activity.compose.setContent
import androidx.core.content.edit
import androidx.compose.runtime.key
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.pdf.PdfWorkerDependencies
import dev.folio.scanner.ui.DocumentEditor
import dev.folio.scanner.ui.FolioTheme
import dev.folio.scanner.ui.LibraryViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class DocumentHeaderGlassTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun scrollingPagesTintToTheTopOfTheHeaderInLightAndAmoled() {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val repository = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).pdfs().documents
        val doc = runBlocking { repository.create("Document header sample") }
        val appearance = context.getSharedPreferences("appearance", 0)
        val previousGridMode = appearance.all["documentGalleryGrid"] as? Boolean
        try {
            appearance.edit { putBoolean("documentGalleryGrid", true) }
            val bytes = highContrastPage()
            val record = runBlocking {
                val first = repository.importImage(doc, ByteArrayInputStream(bytes), detectDocument = false)
                repeat(11) { repository.duplicatePage(first) }
                requireNotNull(repository.dao.document(doc))
            }
            fun capture(name: String): Bitmap {
                compose.waitForIdle()
                val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                File(context.getExternalFilesDir(null), "document-header-$name.png").outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                return image
            }
            for (theme in listOf("Light", "AMOLED")) {
                compose.activityRule.scenario.onActivity { activity ->
                    val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
                    activity.setContent {
                        key(theme) {
                            FolioTheme(theme) { DocumentEditor(record, model, {}, {}, {}, {}, {}, {}) }
                        }
                    }
                }
                compose.waitUntil(15000) {
                    compose.onNode(hasContentDescription("Preview page 1") and SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription, "Preview loaded")).isDisplayed()
                }
                val header = compose.onNodeWithTag("document-glass-header").fetchSemanticsNode().boundsInRoot
                val before = capture("$theme-rest")
                try {
                    val pages = compose.onNode(hasScrollAction() and
                        hasAnyDescendant(hasContentDescription("Preview page 1")))
                    pages.performTouchInput {
                        swipe(Offset(width * .52f, height * .64f), Offset(width * .52f, height * .48f), 850)
                    }
                    val after = capture("$theme-scrolled")
                    try {
                        val start = (header.height * .04f).toInt()
                        val end = (header.height * .18f).toInt()
                        val delta = (start..end).maxOf { y ->
                            (after.width / 4 until after.width * 3 / 4).maxOf { x ->
                                kotlin.math.abs(Color.red(after.getPixel(x, y)) - Color.red(before.getPixel(x, y)))
                            }
                        }
                        assertTrue("The status area should pick up underlying page content in $theme ($delta)", delta > 8)
                    } finally { after.recycle() }
                } finally { before.recycle() }
            }
        } finally {
            appearance.edit {
                if (previousGridMode == null) remove("documentGalleryGrid")
                else putBoolean("documentGalleryGrid", previousGridMode)
            }
            runBlocking { repository.purgeForTest(doc) }
        }
    }

    private fun highContrastPage(): ByteArray {
        val bitmap = Bitmap.createBitmap(512, 768, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        return try {
            val canvas = Canvas(bitmap)
            val paint = Paint().apply { color = Color.BLACK }
            canvas.drawRect(28f, 0f, 246f, 768f, paint)
            for (row in 1..4) canvas.drawRect(273f, row * 145f, 484f, row * 145f + 47f, paint)
            ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        } finally { bitmap.recycle() }
    }
}
