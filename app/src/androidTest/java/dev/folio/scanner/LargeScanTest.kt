package dev.folio.scanner

import android.graphics.*
import android.os.Debug
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dev.folio.scanner.ocr.OcrWork
import dev.folio.scanner.ocr.OcrWorkerDependencies
import dev.folio.scanner.pdf.PdfWorkerDependencies
import dev.folio.scanner.processing.Enhancement
import dev.folio.scanner.processing.Geometry
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

class LargeScanTest {
    @Test fun twelveBlackAndWhiteScansWithBackgroundRecognition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val docs = EntryPointAccessors.fromApplication(context, PdfWorkerDependencies::class.java).pdfs().documents
        val width = InstrumentationRegistry.getArguments().getString("scanWidth")?.toInt() ?: 1200
        val image = Bitmap.createBitmap(width, width * 4 / 3, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = width / 24f }
        repeat(4) { canvas.drawText("Invoice number 12345", width * .08f, width * (.15f + it * .18f), paint) }
        val bytes = ByteArrayOutputStream().use { image.compress(Bitmap.CompressFormat.JPEG, 95, it); it.toByteArray() }
        image.recycle()
        val title = UUID.randomUUID().toString().padEnd(120, 'W')
        val doc = docs.create(title)
        val ids = mutableListOf<String>()
        val pause = InstrumentationRegistry.getArguments().getString("pauseAfterScan") == "true"
        val ocr = EntryPointAccessors.fromApplication(context, OcrWorkerDependencies::class.java).ocr()
        val initial = ocr.automatic.value
        if (pause) ocr.automatic(true)
        try {
            repeat(12) {
                val start = android.os.SystemClock.elapsedRealtime()
                val id = bytes.inputStream().use { docs.stageScan(doc, it) }
                docs.cropDraft(id, Geometry.full)
                docs.acceptDraft(id, Enhancement("Black & White"), 0)
                ids += id
                if (pause && ids.size == 11) ocr.automatic(false)
                Log.i("LargeScan", "pages=${ids.size} ms=${android.os.SystemClock.elapsedRealtime()-start} pssKb=${Debug.getPss()}")
            }
            assertEquals(title, docs.dao.document(doc)!!.title)
            val pages = docs.dao.pages(doc)
            assertEquals(ids, pages.map { it.id })
            pages.forEach {
                assertTrue(Enhancement.decode(it.enhancement).usesThreshold)
                assertArrayEquals(bytes, File(it.originalImageUri).readBytes())
                assertTrue(File(it.thumbnailUri).length() > 0)
                assertTrue(File(it.processedImageUri).length() > 0)
            }
            if (pause) {
                assertNull(docs.dao.ocr(ids.last()))
                suspend fun finished() = ids.count { docs.dao.ocr(it)?.status == "complete" }
                val count = finished()
                assertTrue("Need a backlog to test cancellation", count < 11)
                Log.i("LargeScan", "Paused after page 11, completed=$count")
                delay(6000)
                assertEquals("Background recognition continued after disabling", count, finished())
                val manual = ids.first { docs.dao.ocr(it)?.status == "queued" }
                ocr.request(doc, manual)
                withTimeout(60_000) { while (docs.dao.ocr(manual)?.status != "complete") delay(200) }
                assertEquals(count + 1, finished())
                ocr.automatic(true)
            }
            if (OcrWork.enabled(context)) withTimeout(360_000) {
                for (id in if (pause) ids.dropLast(1) else ids) {
                    while (docs.dao.ocr(id)?.status in listOf("queued", "processing")) delay(250)
                    assertEquals("complete", docs.dao.ocr(id)?.status)
                }
            }
            Unit
        } finally {
            if (pause) ocr.automatic(initial)
            docs.purgeForTest(doc)
        }
    }
}
