package dev.folio.scanner.pdfanalysis

import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutModelTest {
    @get:Rule val directory = TemporaryFolder()
    private val target get() = File(directory.root, "model.onnx")
    private val checksum = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun onlyVerifiedBytesBecomeVisible() {
        LayoutModel.install("abc".byteInputStream(), target, 3, checksum) {
            assertFalse(target.exists())
        }
        assertEquals("abc", target.readText())
        assertFalse(File(target.path + ".writing").exists())
    }

    @Test fun rejectsWrongDigestTruncationAndExcessBytes() {
        target.writeText("old")
        for (data in listOf("abd", "ab", "abcd", "")) {
            assertThrows(IllegalArgumentException::class.java) {
                LayoutModel.install(data.byteInputStream(), target, 3, checksum) {}
            }
            assertEquals("old", target.readText())
            assertFalse(File(target.path + ".writing").exists())
        }
    }

    @Test fun cancellationCleansStagingAndAllowsRetry() {
        assertThrows(CancellationException::class.java) {
            LayoutModel.install("abc".byteInputStream(), target, 3, checksum) { throw CancellationException() }
        }
        assertFalse(target.exists())
        assertFalse(File(target.path + ".writing").exists())
        LayoutModel.install("abc".byteInputStream(), target, 3, checksum) {}
        assertEquals("abc", target.readText())
    }
}
