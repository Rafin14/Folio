package dev.folio.scanner

import android.graphics.*
import androidx.test.platform.app.InstrumentationRegistry
import dev.folio.scanner.ocr.OcrEngine
import org.junit.Assert.*
import org.junit.Test

class OcrProviderTest {
    @Test fun currentPowerBudget() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val width = dev.folio.scanner.ocr.OcrThreadBudget().nextPage(context)
        android.util.Log.i("FolioThreadTest", "Budget $width")
        assertTrue(width in 1..minOf(6, Runtime.getRuntime().availableProcessors()))
        InstrumentationRegistry.getArguments().getString("expectedThreads")?.let { assertEquals(it.toInt(), width) }
    }

    @Test fun changingWidthKeepsTextAndReusesUnchangedSessions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(800, 1000, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 40f }
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText("Invoice paid", 50f, 150f, paint)
            drawText("Invoice number 12345", 50f, 250f, paint)
        }
        try {
            OcrEngine(context).use { engine ->
                engine.forceCpu = true
                var baseline: List<String>? = null
                for (count in listOf(2, 4, 6, 1)) {
                    val first = engine.recognize(bitmap, threads = count)
                    assertEquals(count, first.threads)
                    assertTrue(first.regions.any { it.text.contains("Invoice", true) })
                    if (baseline == null) baseline = first.regions.map { it.text }
                    assertEquals(baseline, first.regions.map { it.text })
                    val runs = List(3) {
                        val warm = engine.recognize(bitmap, threads = count)
                        assertEquals(0L, warm.initializationMs)
                        assertEquals(count, warm.threads)
                        assertEquals(baseline, warm.regions.map { it.text })
                        warm.totalMs
                    }
                    android.util.Log.i("FolioThreadTest", "Threads=$count init=${first.initializationMs} warmMs=$runs")
                }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun automaticHardwareRequestAndCpuBaselineProduceTheSameEnglishText() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap=Bitmap.createBitmap(800,1000,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap); canvas.drawColor(Color.WHITE)
        val ink=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.BLACK; textSize=40f }
        canvas.drawText("Invoice paid",50f,150f,ink); canvas.drawText("Invoice number 12345",50f,250f,ink)
        try {
            val cpu=OcrEngine(context).use { engine -> engine.forceCpu=true; engine.recognize(bitmap) }
            val auto=OcrEngine(context).use { engine -> engine.probeWebGpuForBenchmark=InstrumentationRegistry.getArguments().getString("probeWebGPU")=="true"; engine.recognize(bitmap) }
            assertEquals(cpu.regions.map { it.text },auto.regions.map { it.text })
            assertTrue(cpu.regions.any { it.text.contains("Invoice",true) })
            assertEquals("CPUExecutionProvider",cpu.provider)
            assertTrue(auto.provider.contains("CPUExecutionProvider") || auto.provider.contains("NnapiExecutionProvider") || auto.provider.contains("WebGpuExecutionProvider"))
            val details="device=${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT} available=${auto.availableProviders} CPU detProvider=${cpu.detectionProvider} recProvider=${cpu.recognitionProvider} init=${cpu.initializationMs} det=${cpu.detectionMs} rec=${cpu.recognitionMs} total=${cpu.totalMs}; AUTO detProvider=${auto.detectionProvider} recProvider=${auto.recognitionProvider} init=${auto.initializationMs} det=${auto.detectionMs} rec=${auto.recognitionMs} total=${auto.totalMs} fallback=${auto.cpuFallback} reason=${auto.fallbackReason}"
            InstrumentationRegistry.getInstrumentation().sendStatus(0,android.os.Bundle().apply { putString("ocrProviders",details) })
            assertEquals("CPUExecutionProvider",cpu.detectionProvider)
            assertEquals("CPUExecutionProvider",cpu.recognitionProvider)
            android.util.Log.d("FolioOCRBenchmark","model=PP-OCRv6_small CPU provider=${cpu.provider} init=${cpu.initializationMs} inference=${cpu.detectionMs+cpu.recognitionMs} total=${cpu.totalMs}; AUTO provider=${auto.provider} init=${auto.initializationMs} inference=${auto.detectionMs+auto.recognitionMs} total=${auto.totalMs} cpuFallback=${auto.cpuFallback}")
        } finally { bitmap.recycle() }
    }
}
