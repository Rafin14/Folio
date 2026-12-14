package dev.folio.scanner.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrThreadsTest {
    private val cool = OcrConditions(8, OcrTier.HIGH, 85, false, false, 0, false, false)

    @Test fun sameCoreCountDifferentTiers() {
        assertEquals(OcrTier.ENTRY, OcrTier.estimate(8, true, 8192, 35))
        assertEquals(OcrTier.ENTRY, OcrTier.estimate(8, false, 2800, 0))
        assertEquals(OcrTier.ENTRY, OcrTier.estimate(8, false, 0, 0))
        assertEquals(OcrTier.STANDARD, OcrTier.estimate(8, false, 5800, 34))
        assertEquals(OcrTier.STANDARD, OcrTier.estimate(8, false, 7500, 0))
        assertEquals(OcrTier.HIGH, OcrTier.estimate(8, false, 7500, 34))
        assertEquals(OcrTier.HIGH, OcrTier.estimate(10, false, 10880, 0))
        assertEquals(2, cool.copy(tier = OcrTier.ENTRY).limit())
        assertEquals(4, cool.copy(tier = OcrTier.STANDARD).limit())
        assertEquals(6, cool.limit())
    }

    @Test fun batteryBandsAndUnknownLevel() {
        for ((level, expected) in listOf(0 to 1, 10 to 1, 11 to 2, 20 to 2, 21 to 3, 35 to 3, 36 to 6, 100 to 6))
            assertEquals(expected, cool.copy(battery = level).limit())
        for (level in listOf(null, -1, 101)) assertEquals(2, cool.copy(battery = level).limit())
        assertEquals(2, cool.copy(battery = 8, charging = true).limit())
        assertEquals(3, cool.copy(battery = 15, charging = true).limit())
        assertEquals(6, cool.copy(battery = 25, charging = true).limit())
    }

    @Test fun chargingCannotOverrideOtherLimits() {
        val plugged = cool.copy(charging = true)
        assertEquals(2, plugged.copy(saver = true).limit())
        assertEquals(2, plugged.copy(scanning = true).limit())
        assertEquals(3, plugged.copy(interacting = true).limit())
        assertEquals(3, plugged.copy(thermal = null).limit())
        assertEquals(3, plugged.copy(thermal = 1).limit())
        assertEquals(2, plugged.copy(thermal = 2).limit())
        assertEquals(1, plugged.copy(thermal = 3).limit())
        assertEquals(1, plugged.copy(thermal = 6, saver = true).limit())
    }

    @Test fun alwaysBoundedByCoreCountAndDeviceTier() {
        for (cores in 1..32) for (tier in OcrTier.entries) for (level in 0..100) {
            assertTrue(cool.copy(cores = cores, tier = tier, battery = level).limit() in 1..minOf(cores, tier.ceiling))
        }
    }

    @Test fun dropImmediatelyAndAvoidRepeatedModelReloadsDuringFluctuations() {
        val budget = OcrThreadBudget()
        assertEquals(6, budget.select(6, 0))
        assertEquals(2, budget.select(2, 100))
        assertEquals(2, budget.select(6, 200))
        assertEquals(2, budget.select(2, 4900))
        assertEquals(2, budget.select(6, 5100))
        assertEquals(2, budget.select(4, 9900))
        assertEquals(4, budget.select(6, 10100))
        assertEquals(1, budget.select(1, 10101))
        assertEquals(6, budget.select(6, 70101))
    }
}
