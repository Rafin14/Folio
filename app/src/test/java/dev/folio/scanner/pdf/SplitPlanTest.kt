package dev.folio.scanner.pdf

import org.junit.Assert.*
import org.junit.Test

class SplitPlanTest {
    @Test fun splitAndRejoin() {
        val all = SplitPlan.every(5, 5)
        val cuts = all.toggle(2).toggle(4)
        assertEquals("1-2, 3-4, 5", cuts.ranges)
        assertEquals(all, cuts.toggle(4).toggle(2))
    }

    @Test fun preserveSubsetAndOrder() {
        val subset = SplitPlan.parse("4, 1-2", 5)
        assertEquals("4, 1, 2", subset.toggle(1).ranges)
        assertThrows(IllegalArgumentException::class.java) { subset.toggle(4) }
        assertThrows(IllegalArgumentException::class.java) { subset.toggle(2) }
    }

    @Test fun rejectInvalidRanges() {
        listOf("", "0", "-1", "5", "3-1", "1,2,", ",2", "1,,2", "1-2,2-4", "a").forEach {
            assertTrue(it, runCatching { SplitPlan.parse(it, 4) }.isFailure)
        }
        for (value in listOf(-1, 0, 6)) assertThrows(IllegalArgumentException::class.java) { SplitPlan.every(5, value) }
    }

    @Test fun unevenAndLargePlansMatchWorker() {
        assertEquals("1-3, 4-6, 7", SplitPlan.every(7,3).ranges)
        for (size in listOf(1, 2, 17, 500)) {
            val plan = SplitPlan.every(500, size)
            assertEquals(plan.groups, splitGroups(plan.ranges, 500))
            assertEquals(plan, SplitPlan.parse(plan.ranges, 500))
        }
        assertEquals("1", SplitPlan.every(1,1).ranges)
    }
}
