package dev.folio.scanner

import dev.folio.scanner.data.*
import dev.folio.scanner.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReferenceAndUpdateTest {
    private val scan = Page("id", "document", 0, "", "", "", 900, 1200)

    @Test fun originalMatchesPdfScaleAndOrientation() {
        val paper = scan.referenceLayout("Fit")!!
        assertEquals(152.4, paper.widthMm, .001)
        assertEquals(203.2, paper.heightMm, .001)
        assertEquals(paper.heightMm, scan.referenceLayout("Fill", 90)!!.widthMm, .001)
        assertNull(scan.copy(height = 1).referenceLayout("Fit"))
    }

    @Test fun existingPaperPreservesItsSizeAndOrientation() {
        val landscape = scan.copy(pageSize = "A4", pageWidthMm = 297.0, pageHeightMm = 210.0)
        assertEquals(297.0 to 210.0, landscape.referenceLayout("Fill")!!.dimensions)
        assertEquals("Fill", landscape.referenceLayout("Fill")!!.fit)
        assertEquals(297.0 to 210.0, landscape.copy(pageSize = "Custom").referenceLayout("Fit")!!.dimensions)
    }

    @Test fun referenceNumbersAreOneBasedAndBounded() {
        for (invalid in listOf("", "0", "4", "-1", "+1", "abc", "2147483648")) assertNull(referenceIndex(invalid, 3))
        assertEquals(0, referenceIndex("1", 3))
        assertEquals(2, referenceIndex("3", 3))
    }

    @Test fun cacheCleanupPreservesRecentInstallerHandoffsAndUnknownFiles() {
        val folder = java.nio.file.Files.createTempDirectory("folio-updates").toFile()
        try {
            val now = System.currentTimeMillis()
            fun create(name: String, old: Boolean = false) = folder.resolve(name).apply {
                writeText("data")
                if (old) assertTrue(setLastModified(now - 90_000_000))
            }
            val outdated = create("Folio-2.2.12-universal.apk")
            val skipped = create("Folio-2.2.15-universal.apk", true)
            val pending = create("Folio-2.2.16-universal.apk")
            val unrelated = create("other.apk", true)
            val partial = create("download-101.part", true)
            val live = create("download-102.part")
            pruneUpdateCache(folder, "2.2.14", now)
            listOf(outdated, skipped, partial).forEach { assertFalse(it.exists()) }
            listOf(pending, unrelated, live).forEach { assertTrue(it.exists()) }
        } finally { folder.deleteRecursively() }
    }

    @Test fun updateChecksRejectOlderAndPreviewVersions() {
        assertTrue(newerRelease("v2.2.13", "2.2.9"))
        assertTrue(newerRelease("3.0.0", "2.2.13"))
        for (tag in listOf("2.2.13", "2.2.8", "2.2.14-beta", "2.3", "2.3.4/extra"))
            assertFalse(newerRelease(tag, "2.2.13"))
    }

    @Test fun updateRequiresStableReleaseWithMatchingAssetAndDigest() {
        val file = JSONObject().put("name", "Folio-2.2.14-universal.apk").put("state", "uploaded")
            .put("digest", "sha256:" + "b".repeat(64)).put("size", 5000)
        val release = JSONObject().put("tag_name", "v2.2.14").put("draft", false).put("prerelease", false)
            .put("assets", JSONArray().put(file))
        assertEquals("2.2.14", releaseAsset(release).version)
        release.put("prerelease", true)
        assertTrue(runCatching { releaseAsset(release) }.isFailure)
        release.put("prerelease", false)
        file.put("digest", "sha256:abcd")
        assertTrue(runCatching { releaseAsset(release) }.isFailure)
        file.put("name", "other.apk").put("digest", "sha256:" + "a".repeat(64))
        assertTrue(runCatching { releaseAsset(release) }.isFailure)
    }
}
