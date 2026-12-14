package dev.folio.scanner

import android.graphics.*
import androidx.test.platform.app.InstrumentationRegistry
import dev.folio.scanner.processing.Enhancement
import dev.folio.scanner.processing.ImagePipeline
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class CleanupTest {
    @Test fun cleanupSuppressesPaperNoiseWithoutErasingThinInk() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = Bitmap.createBitmap(1200, 1600, Bitmap.Config.ARGB_8888)
        val rng = Random(14)
        val row = IntArray(image.width)
        for (y in 0 until image.height) {
            for (x in row.indices) {
                val paper = 232 - x / 20 - (if (y % 60 == 0 && y < 500) 21 else 0)
                val value = paper + rng.nextInt(-10,11) + rng.nextInt(-10,11)
                row[x] = Color.rgb(value, value, value)
            }
            image.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        val canvas = Canvas(image)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 24f; color = Color.DKGRAY }
        canvas.drawText("Invoice No. 21, balance 15.09", 90f, 630f, ink)
        canvas.drawCircle(350f, 700f, 2f, ink)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 1.5f
        ink.color = Color.rgb(92, 103, 140)
        canvas.drawPath(Path().apply {
            moveTo(50f, 1000f)
            cubicTo(270f, 650f, 720f, 1290f, 1100f, 850f)
        }, ink)
        fun count(bitmap: Bitmap, top: Int, bottom: Int): Int {
            var dark = 0
            for (y in top until bottom) {
                bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
                dark += row.count { Color.red(it) < 128 }
            }
            return dark
        }
        try {
            ImagePipeline(context).use { pipeline ->
                val noise = mutableListOf<Int>()
                for (level in listOf(0, 25, 50, 85)) {
                    val output = pipeline.enhance(image, Enhancement("Black & White", cleanup = level), 0)
                    try {
                        noise += count(output, 10, 490)
                        val text = count(output, 600, 640)
                        val handwriting = count(output, 800, 1150)
                        android.util.Log.i("CleanupTest", "level=$level noise=${noise.last()} text=$text pen=$handwriting")
                        assertEquals(Color.BLACK, output.getPixel(350,700))
                        assertTrue(text > 700)
                        assertTrue(handwriting > 1000)
                    } finally { output.recycle() }
                }
                assertTrue(noise.zipWithNext().all { (a,b) -> b < a })
                assertTrue(noise[2] < noise[0] / 10)
            }
        } finally { image.recycle() }
    }
}
