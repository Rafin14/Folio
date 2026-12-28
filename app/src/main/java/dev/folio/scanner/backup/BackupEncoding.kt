package dev.folio.scanner.backup

import dev.folio.scanner.data.OcrResult
import dev.folio.scanner.ocr.ocrJson
import dev.folio.scanner.ocr.readOcr
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal class ManifestLimitExceeded : IllegalArgumentException("Backup manifest exceeds 8 MB even after packing available text.")

// Identical key order and scalar representation to schemas 1–5. Emit each field once,
// without constructing a second library-sized string to calculate its digest.
private fun Appendable.writeCanonical(value: Any?) {
    when (value) {
        is JSONObject -> {
            append('{')
            value.keys().asSequence().sorted().forEachIndexed { index, key ->
                if (index != 0) append(',')
                append(JSONObject.quote(key)).append(':')
                writeCanonical(value.get(key))
            }
            append('}')
        }
        is JSONArray -> {
            append('[')
            for (index in 0 until value.length()) {
                if (index != 0) append(',')
                writeCanonical(value.get(index))
            }
            append(']')
        }
        null, JSONObject.NULL -> append("null")
        is String -> append(JSONObject.quote(value))
        is Number -> append(JSONObject.numberToString(value))
        is Boolean -> append(value.toString())
        else -> error("Unsupported manifest value")
    }
}

fun canonical(value: Any?): String = buildString { writeCanonical(value) }

internal fun canonicalHash(body: JSONObject, target: OutputStream = discard): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val writer = DigestOutputStream(target, digest).bufferedWriter()
    writer.writeCanonical(body)
    writer.flush()
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private val discard = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

internal fun encodeEnvelope(body: JSONObject): ByteArray {
    val bytes = object : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (size() + len > BackupManifest.MAX_MANIFEST_BYTES) throw ManifestLimitExceeded()
            super.write(b, off, len)
        }
    }
    bytes.write("{\"backup\":".toByteArray())
    val checksum = canonicalHash(body, bytes)
    bytes.write(",\"sha256\":\"$checksum\"}".toByteArray())
    return bytes.toByteArray()
}

// Schema 6 packs records individually. Restrict the *expanded* total independently
// of both the ZIP entry limit and the compressed Drive representation.
internal const val MAX_OCR_BYTES = 32 * 1024 * 1024
private const val OCR_LIMIT_ERROR = "Extracted text exceeds the 32 MB backup limit."
private const val OCR_ROW_LIMIT_ERROR = "One page of extracted text exceeds the 8 MB backup limit."

internal fun packOcr(records: List<OcrResult>): JSONArray {
    var remaining = MAX_OCR_BYTES
    var encoded = 0
    val result = JSONArray()
    for (record in records) {
        val data = canonical(ocrJson(record)).toByteArray()
        require(data.size <= BackupManifest.MAX_MANIFEST_BYTES) { OCR_ROW_LIMIT_ERROR }
        require(data.size <= remaining) { OCR_LIMIT_ERROR }
        remaining -= data.size
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(data) }
        val text = Base64.getEncoder().encodeToString(bytes.toByteArray())
        encoded += text.length
        if (encoded > BackupManifest.MAX_MANIFEST_BYTES) throw ManifestLimitExceeded()
        result.put(text)
    }
    return result
}

internal fun unpackOcr(records: JSONArray, pageCount: Int): List<OcrResult> {
    require(records.length() <= pageCount && pageCount <= 50_000) { "Too many OCR records." }
    var remaining = MAX_OCR_BYTES
    val buffer = ByteArray(8192)
    return List(records.length()) { index ->
        val packed = Base64.getDecoder().decode(records.getString(index))
        val bytes = ByteArrayOutputStream()
        try {
            GZIPInputStream(packed.inputStream()).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(bytes.size() + n <= BackupManifest.MAX_MANIFEST_BYTES) { OCR_ROW_LIMIT_ERROR }
                    require(n <= remaining) { OCR_LIMIT_ERROR }
                    remaining -= n
                    bytes.write(buffer, 0, n)
                }
            }
        } catch (failure: IOException) {
            throw IllegalArgumentException("Corrupt compressed OCR record.", failure)
        }
        readOcr(JSONObject(bytes.toString("UTF-8")))
    }
}
