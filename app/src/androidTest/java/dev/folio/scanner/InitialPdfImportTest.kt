package dev.folio.scanner

import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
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

class InitialPdfImportTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun review(saveFirst:Boolean) {
        val inst=InstrumentationRegistry.getInstrumentation();val context=inst.targetContext
        val utility=EntryPointAccessors.fromApplication(context,PdfWorkerDependencies::class.java).utility()
        val source=File(context.cacheDir,"shared-images/Initial import ${UUID.randomUUID()}.pdf").apply {parentFile!!.mkdirs()}
        PdfDocument(PdfWriter(source)).use {it.addNewPage();it.addNewPage()}
        val bytes=source.readBytes()
        val id=runBlocking {utility.open("edit",listOf(androidx.core.content.FileProvider.getUriForFile(context,"dev.folio.scanner.files",source)),initialImport=true)}
        val document=utility.session(id).getString("initialImportDocument")
        var left=false
        try {
            compose.activityRule.scenario.onActivity {activity ->
                val model=ViewModelProvider(activity)[LibraryViewModel::class.java]
                activity.setContent {FolioTheme("AMOLED") {PdfWorkspace(null,model,{left=true},{},initialSession=id,importIntoFolio=true)}}
            }
            compose.waitUntil(15000) {compose.onAllNodesWithText("Save to Folio").fetchSemanticsNodes().isNotEmpty()}
            compose.onNodeWithText("Save to Folio").assertIsEnabled()
            assertNull(runBlocking {utility.documents.dao.document(document)})
            if(saveFirst) {
                compose.onNodeWithText("Save to Folio").performClick()
                compose.waitUntil(30000) {runBlocking {utility.documents.dao.document(document)!=null}}
                compose.waitUntil(15000) {compose.onAllNodesWithText("Save to Folio").fetchSemanticsNodes().isEmpty()}
            }
            compose.waitForIdle();Thread.sleep(400)
            UiDevice.getInstance(inst).takeScreenshot(File(context.getExternalFilesDir(null),"import-gallery-${if(saveFirst) "saved" else "initial"}.png"))
            compose.onNodeWithContentDescription("Back").performClick()
            if(!saveFirst) {
                compose.waitUntil(10000) { compose.onAllNodesWithText("Cancel Import?").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("Cancel Import?").assertIsDisplayed()
                compose.onNodeWithText("Keep Importing").performClick()
                compose.onNodeWithText("Save to Folio").assertExists()
                assertNull(runBlocking {utility.documents.dao.document(document)})
                compose.waitUntil {compose.onAllNodesWithText("Cancel Import?").fetchSemanticsNodes().isEmpty()}
                compose.onNodeWithContentDescription("Back").performClick()
                compose.onNodeWithText("Discard Import").performClick()
                compose.waitUntil(30000) {left}
                assertNull(runBlocking {utility.documents.dao.document(document)})
                assertArrayEquals(bytes,source.readBytes())
                assertFalse(File(context.filesDir,"pdf-utility/$id").exists())
                return
            }
            compose.waitUntil(30000) {left}
            val doc=runBlocking {utility.documents.dao.document(document)!!}
            assertTrue(doc.importedPdf);assertEquals(2,doc.pageCount)
            assertEquals(listOf(0,1),runBlocking {utility.documents.dao.pages(document).map {it.position}})
            assertArrayEquals(bytes,File(utility.documents.directory(document),"pdf/${doc.pdfHash}.pdf").readBytes())
            assertArrayEquals(bytes,source.readBytes())
            assertFalse(File(context.filesDir,"pdf-utility/$id").exists())
            assertEquals(1,runBlocking {utility.documents.dao.allDocuments().count {it.id==document}})
            compose.activityRule.scenario.recreate()
            compose.waitUntil(15000) {compose.onAllNodesWithText(doc.title).fetchSemanticsNodes().isNotEmpty()}
            compose.onNode(hasText(doc.title) and hasText("PDF",substring=false)).assertExists()
        } finally {runBlocking {utility.discard(id);utility.documents.purgeForTest(document)};source.delete()}
    }
    @Test fun backRequiresConfirmationAndDiscardNeverPublishes()=review(false)
    @Test fun saveThenBackPublishesOnlyOneDocument()=review(true)
    @Test fun saveThenEditUpdatesTheSameImportedDocument()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val utility=EntryPointAccessors.fromApplication(context,PdfWorkerDependencies::class.java).utility()
        val source=File(context.cacheDir,"shared-images/Edited import ${UUID.randomUUID()}.pdf").apply {parentFile!!.mkdirs()}
        PdfDocument(PdfWriter(source)).use {it.addNewPage();it.addNewPage()}
        val original=source.readBytes()
        val id=utility.open("edit",listOf(androidx.core.content.FileProvider.getUriForFile(context,"dev.folio.scanner.files",source)),initialImport=true)
        val document=utility.session(id).getString("initialImportDocument")
        try {
            assertEquals(document,utility.persistInitialImport(id))
            utility.updatePages(id,utility.pages(id).mapIndexed {index,page ->if(index==0) page.copy(rotation=90) else page})
            assertEquals(document,utility.persistInitialImport(id));assertEquals(document,utility.persistInitialImport(id))
            val stored=utility.documents.dao.document(document)!!
            assertEquals(1,utility.documents.dao.allDocuments().count {it.id==document})
            assertTrue(stored.importedPdf);assertEquals(2,stored.pageCount)
            utility.engine.read(File(utility.documents.directory(document),"pdf/${stored.pdfHash}.pdf")).use {assertEquals(90,it.getPage(1).rotation);assertEquals(0,it.getPage(2).rotation)}
            assertFalse(utility.session(id).optBoolean("dirty"));assertArrayEquals(original,source.readBytes())
        } finally {utility.discard(id);utility.documents.purgeForTest(document);source.delete()}
    }
    @Test fun filtersRespectSelectionKeepNativeTextAndPreserveSource() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val utility = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).utility()
        val source = File(context.cacheDir, "shared-images/Filters ${UUID.randomUUID()}.pdf").apply { parentFile!!.mkdirs() }
        PdfDocument(PdfWriter(source)).use { pdf ->
            repeat(3) { index ->
                val page = pdf.addNewPage(com.itextpdf.kernel.geom.PageSize(400f,600f))
                com.itextpdf.kernel.pdf.canvas.PdfCanvas(page)
                    .setFillColor(com.itextpdf.kernel.colors.ColorConstants.RED)
                    .rectangle(50.0, 140.0, 300.0, 300.0).fill()
                    .beginText().setFontAndSize(com.itextpdf.kernel.font.PdfFontFactory.createFont(), 18f)
                    .moveText(20.0, 550.0).showText("Native page ${index + 1}").endText()
            }
        }
        val original = source.readBytes()
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "dev.folio.scanner.files", source)
        val id = runBlocking { utility.open("edit", listOf(uri), initialImport = true) }
        val document = utility.session(id).getString("initialImportDocument")
        fun waitText(label: String) = compose.waitUntil(20000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun shot(name: String) {
            compose.waitForIdle()
            UiDevice.getInstance(inst).takeScreenshot(File(context.getExternalFilesDir(null), "filters-$name.png"))
        }
        try {
            compose.activityRule.scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
                activity.setContent { FolioTheme("Dark") { PdfWorkspace(null,model,{},{},initialSession=id,importIntoFolio=true) } }
            }
            waitText("Save to Folio")
            compose.waitUntil(20000) { compose.onAllNodesWithContentDescription("PDF page 1 thumbnail").fetchSemanticsNodes().isNotEmpty() }
            shot("gallery")
            compose.onNodeWithText("Filters").performClick()
            waitText("Apply to all 3 pages")
            compose.onNodeWithText("Before").performClick()
            compose.onNodeWithText("After").performClick()
            compose.onNodeWithText("Before").assertIsDisplayed()
            compose.onNodeWithText("After").assertDoesNotExist()
            compose.onNodeWithText("All filters").assertDoesNotExist()
            compose.onNodeWithText("Auto").performScrollTo().performClick()
            compose.onNodeWithContentDescription("Cancel filters").performClick()
            assertTrue(utility.pages(id).all { it.unchangedSource })
            compose.onNodeWithContentDescription("Select PDF page 1").performClick()
            compose.onNodeWithContentDescription("PDF page gallery")
                .performScrollToNode(hasContentDescription("Select PDF page 2"))
            compose.onNodeWithContentDescription("Select PDF page 2").performClick()
            shot("selected")
            compose.onNodeWithText("Filters").performClick()
            waitText("Apply to 2 selected pages")
            compose.onNode(hasText("Black & White") and hasClickAction()).performScrollTo().performClick()
            compose.onNode(hasText("No Shadow") and hasClickAction()).performScrollTo().performClick()
            compose.onNodeWithContentDescription("Undo filter edit").performClick()
            compose.onNode(hasText("No Shadow") and hasClickAction()).assertIsNotSelected()
            compose.onNode(hasText("Black & White") and hasClickAction()).assertIsSelected()
            compose.onNodeWithContentDescription("Redo filter edit").performClick()
            compose.onNode(hasText("No Shadow") and hasClickAction()).assertIsSelected()
            compose.onNodeWithContentDescription("Next preview").performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithContentDescription("Filter preview page 2").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Black & White + No Shadow").assertIsDisplayed()
            shot("preview")
            compose.onNodeWithText("Apply to 2 selected pages").performClick()
            compose.waitUntil(15000) { utility.pages(id)[1].enhancement.removesShadow }
            val pages = utility.pages(id)
            assertTrue(pages.take(2).all { it.enhancement.usesThreshold && it.enhancement.removesShadow })
            assertTrue(pages.last().unchangedSource)
            compose.onNodeWithText("Save to Folio").performClick()
            waitText("Saved to Folio")
            val stored = runBlocking { utility.documents.dao.document(document)!! }
            val result = File(utility.documents.directory(document), "pdf/${stored.pdfHash}.pdf")
            utility.engine.read(result).use { pdf ->
                assertEquals(3, pdf.numberOfPages)
                assertEquals(400f, pdf.getPage(1).pageSize.width)
                assertTrue(com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor.getTextFromPage(pdf.getPage(2)).contains("Native page 2"))
                assertTrue(com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor.getTextFromPage(pdf.getPage(3)).contains("Native page 3"))
            }
            val rendered = utility.engine.renderSourcePage(result, 2, 600)
            val pixel = rendered.getPixel(200,300)
            assertEquals(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel))
            rendered.recycle()
            assertArrayEquals(original, source.readBytes())
            shot("saved")
        } finally {
            runBlocking {
                utility.discard(id)
                if (utility.documents.dao.document(document) != null) utility.documents.purgeForTest(document)
            }
            source.delete()
        }
    }

    @Test fun importCanFilterAllThenOneAndKeepOnlySelected() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val utility = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).utility()
        val source = File(context.cacheDir, "shared-images/Review ${UUID.randomUUID()}.pdf").apply { parentFile!!.mkdirs() }
        PdfDocument(PdfWriter(source)).use { pdf -> repeat(3) {
            com.itextpdf.kernel.pdf.canvas.PdfCanvas(pdf.addNewPage())
                .setFillColor(com.itextpdf.kernel.colors.ColorConstants.BLUE)
                .rectangle(50.0, 240.0, 300.0, 300.0).fill()
        } }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "dev.folio.scanner.files", source)
        val id = runBlocking { utility.open("edit", listOf(uri), initialImport = true) }
        fun click(label: String) {
            compose.waitUntil(15000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(label).performClick()
        }
        fun shot(name: String) {
            compose.waitForIdle()
            UiDevice.getInstance(inst).takeScreenshot(File(context.getExternalFilesDir(null), "filters-$name.png"))
        }
        try {
            compose.activityRule.scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[LibraryViewModel::class.java]
                activity.setContent { FolioTheme("Light") { PdfWorkspace(null,model,{},{},initialSession=id,importIntoFolio=true) } }
            }
            click("Filters")
            compose.onNode(hasText("Grayscale") and hasClickAction()).performScrollTo().performClick()
            click("Apply to all 3 pages")
            compose.waitUntil(15000) { utility.pages(id).all { it.enhancement.usesGrayscale } }
            compose.onNodeWithContentDescription("Open PDF page 1").performClick()
            compose.waitUntil(15000) { compose.onAllNodesWithContentDescription("PDF page 1 canvas").fetchSemanticsNodes().isNotEmpty() }
            UiDevice.getInstance(inst).waitForIdle()
            shot("editor")
            compose.onNodeWithText("Export").assertDoesNotExist()
            click("Filters")
            click("Reset")
            click("Apply to page 1")
            compose.waitUntil(15000) { utility.pages(id).first().unchangedSource }
            assertTrue(utility.pages(id).last().enhancement.usesGrayscale)
            click("Done")
            compose.waitUntil(15000) { compose.onAllNodesWithContentDescription("Select PDF page 2").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("PDF page gallery")
                .performScrollToNode(hasContentDescription("Select PDF page 2"))
            compose.onNodeWithContentDescription("Select PDF page 2").performClick()
            click("Keep only")
            shot("confirm")
            click("Cancel")
            assertEquals(3, utility.pages(id).size)
            click("Keep only")
            click("Keep selected")
            compose.waitUntil(15000) { utility.pages(id).size == 1 }
            assertEquals(2, utility.pages(id).single().source)
            assertTrue(utility.pages(id).single().enhancement.usesGrayscale)
        } finally { runBlocking { utility.discard(id) }; source.delete() }
    }

    private fun scanSummary(file: File, engine: dev.folio.scanner.pdf.PdfEngine) = engine.read(file).use { doc ->
        val objects = doc.getPage(1).resources.pdfObject.getAsDictionary(PdfName.XObject)
        objects.getAsStream(objects.keySet().first()).toString()
    }

    @Test fun sharedScanRemainsColoredOnUnselectedPageAndBothTextLayersSurvive() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val utility = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).utility()
        val source = File(context.cacheDir, "shared-images/Shared ${UUID.randomUUID()}.pdf").apply { parentFile!!.mkdirs() }
        val bitmap = android.graphics.Bitmap.createBitmap(240, 300, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        val bytes = java.io.ByteArrayOutputStream()
        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 96, bytes)
        bitmap.recycle()
        PdfDocument(PdfWriter(source)).use { pdf ->
            val scan = com.itextpdf.kernel.pdf.xobject.PdfImageXObject(com.itextpdf.io.image.ImageDataFactory.create(bytes.toByteArray()))
            repeat(2) { index ->
                val page = pdf.addNewPage(com.itextpdf.kernel.geom.PageSize(240f, 300f))
                val canvas = com.itextpdf.kernel.pdf.canvas.PdfCanvas(page)
                canvas.addXObjectFittedIntoRectangle(scan, page.pageSize)
                canvas.beginText().setFontAndSize(com.itextpdf.kernel.font.PdfFontFactory.createFont(), 14f)
                    .moveText(10.0, 50.0).showText("OCR layer ${index + 1} 1 0 0 rg").endText()
            }
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "dev.folio.scanner.files", source)
        val id = utility.open("edit", listOf(uri), initialImport = true)
        try {
            val pages = utility.pages(id)
            utility.updatePages(id, listOf(pages[0].copy(enhancement = dev.folio.scanner.processing.Enhancement("Grayscale")), pages[1]))
            val result = utility.snapshotEdited(id)
            try {
                utility.engine.read(result).use { doc ->
                    for (n in 1..2) assertTrue(com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor.getTextFromPage(doc.getPage(n)).contains("OCR layer $n 1 0 0 rg"))
                }
                for (n in 1..2) {
                    val image = utility.engine.renderSourcePage(result, n, 300)
                    val color = image.getPixel(100, 100)
                    image.recycle()
                    val red = android.graphics.Color.red(color)
                    val green = android.graphics.Color.green(color)
                    if (n == 1) { assertTrue("Expected gray, got $red / $green. Input image ${scanSummary(source, utility.engine)}. Result ${scanSummary(result, utility.engine)}", red in 50..100); assertEquals(red, green) }
                    else assertTrue(red > 230 && green < 20)
                }
            } finally { result.delete() }
        } finally { utility.discard(id); source.delete() }
        Unit
    }

    @Test fun shadowCleanupBrightensScanAndKeepsNativeTextAndPageSize() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val utility = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).utility()
        val source = File(context.cacheDir, "shared-images/Shadows ${UUID.randomUUID()}.pdf").apply { parentFile!!.mkdirs() }
        val pixels = android.graphics.Bitmap.createBitmap(600, 800, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        val paint = android.graphics.Paint()
        repeat(600) { x ->
            val shade = 110 + x / 5
            paint.color = android.graphics.Color.rgb(shade, shade, shade)
            canvas.drawRect(x.toFloat(), 0f, x + 1f, 800f, paint)
        }
        val bytes = java.io.ByteArrayOutputStream()
        pixels.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, bytes)
        pixels.recycle()
        PdfDocument(PdfWriter(source)).use { pdf ->
            val page = pdf.addNewPage(com.itextpdf.kernel.geom.PageSize(300f, 400f))
            val content = com.itextpdf.kernel.pdf.canvas.PdfCanvas(page)
            content.addImageFittedIntoRectangle(com.itextpdf.io.image.ImageDataFactory.create(bytes.toByteArray()), page.pageSize, false)
            content.beginText().setFontAndSize(com.itextpdf.kernel.font.PdfFontFactory.createFont(), 12f)
                .moveText(20.0, 45.0).showText("Shadow sample").endText()
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "dev.folio.scanner.files", source)
        val id = utility.open("edit", listOf(uri), initialImport = true)
        try {
            val recipe = dev.folio.scanner.processing.Enhancement("No Shadow")
            utility.updatePages(id, listOf(utility.pages(id).single().copy(enhancement = recipe)))
            val result = utility.snapshotEdited(id)
            try {
                utility.engine.read(result).use { pdf ->
                    assertEquals(400f, pdf.getPage(1).pageSize.height)
                    assertTrue(com.itextpdf.kernel.pdf.canvas.parser.PdfTextExtractor.getTextFromPage(pdf.getPage(1)).contains("Shadow sample"))
                }
                fun shade(file: File): Int {
                    val bitmap = utility.engine.renderSourcePage(file, 1, 800)
                    try { return android.graphics.Color.red(bitmap.getPixel(100, 300)) } finally { bitmap.recycle() }
                }
                assertTrue(shade(result) > shade(source) + 60)
            } finally { result.delete() }
        } finally { utility.discard(id); source.delete() }
        Unit
    }

    @Test fun interruptedInitialImportRecoversTheReservedDocumentOnlyOnce()=runBlocking {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val utility=EntryPointAccessors.fromApplication(context,PdfWorkerDependencies::class.java).utility()
        val source=File(context.cacheDir,"shared-images/Recovery import ${UUID.randomUUID()}.pdf").apply {parentFile!!.mkdirs()}
        PdfDocument(PdfWriter(source)).use {it.addNewPage();it.addNewPage()}
        val original=source.readBytes()
        val id=utility.open("edit",listOf(androidx.core.content.FileProvider.getUriForFile(context,"dev.folio.scanner.files",source)),initialImport=true)
        val document=utility.session(id).getString("initialImportDocument")
        try {
            assertNull(utility.documents.dao.document(document))
            utility.recover()
            assertNull("An unsaved review must never be published by startup",utility.documents.dao.document(document))
            utility.save(id,utility.session(id).put("initialImportSaveRequested",true))
            utility.recover()
            assertTrue(utility.documents.dao.document(document)!!.importedPdf)
            // Simulate process death after the Room commit but before the session acknowledgment.
            utility.save(id,utility.session(id).apply {remove("initialImportSaved");remove("folioDocument")})
            utility.recover();utility.recover()
            assertEquals(1,utility.documents.dao.allDocuments().count {it.id==document})
            assertEquals(listOf(0,1),utility.documents.dao.pages(document).map {it.position})
            assertArrayEquals(original,source.readBytes())
            val doc=utility.documents.dao.document(document)!!
            assertArrayEquals(original,File(utility.documents.directory(document),"pdf/${doc.pdfHash}.pdf").readBytes())
        } finally {utility.discard(id);utility.documents.purgeForTest(document);source.delete()}
    }
}
