package dev.folio.scanner.pdf

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.itextpdf.io.image.ImageDataFactory
import com.itextpdf.io.source.PdfTokenizer
import com.itextpdf.io.source.RandomAccessFileOrArray
import com.itextpdf.io.source.RandomAccessSourceFactory
import com.itextpdf.kernel.pdf.*
import com.itextpdf.kernel.pdf.xobject.PdfImageXObject
import dev.folio.scanner.processing.Enhancement
import dev.folio.scanner.processing.ImagePipeline
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Substitute resources only in the reader's in-memory page dictionary during copy.
 * Never mutate shared streams or the inherited resource dictionary. Another page can
 * reference the same scan, font or logo with a completely different filter recipe.
 */
internal fun copyEnhancedPage(input: PdfDocument, number: Int, out: PdfDocument,
                              recipe: Enhancement, pipeline: ImagePipeline, edge: Int): Boolean {
    val page = input.getPage(number)
    val dict = page.pdfObject
    val resources = dict.get(PdfName.Resources, false)
    val contents = dict.get(PdfName.Contents, false)
    val edits = PdfResourceEdits(recipe, pipeline, edge)
    try {
        edits.resources(page.resources.pdfObject, 0)?.let { dict.put(PdfName.Resources, it) }
        if (recipe.usesGrayscale && contents != null) {
            monochromeOperators(page.contentBytes, recipe.usesThreshold)?.let {
                dict.put(PdfName.Contents, PdfStream(it))
            }
        }
        val changed = dict.get(PdfName.Resources, false) !== resources || dict.get(PdfName.Contents, false) !== contents
        input.copyPagesTo(number, number, out)
        return changed
    } finally {
        if (resources == null) dict.remove(PdfName.Resources) else dict.put(PdfName.Resources, resources)
        if (contents != null) dict.put(PdfName.Contents, contents)
    }
}

private class PdfResourceEdits(
    private val recipe: Enhancement, private val pipeline: ImagePipeline, private val edge: Int
) {
    private val visited = mutableMapOf<PdfStream, PdfStream?>()

    fun resources(original: PdfDictionary, depth: Int): PdfDictionary? {
        if (depth > 12) return null
        val objects = original.getAsDictionary(PdfName.XObject) ?: return null
        var changed: PdfDictionary? = null
        for (key in objects.keySet()) {
            val source = objects.getAsStream(key) ?: continue
            if (source !in visited) {
                visited[source] = null // Stop cyclic Form XObjects.
                visited[source] = when (source.getAsName(PdfName.Subtype)) {
                    PdfName.Image -> enhanceImage(source)
                    PdfName.Form -> {
                        val nested = source.getAsDictionary(PdfName.Resources)?.let { resources(it, depth + 1) }
                        if (nested == null) null else PdfStream(source.getBytes(false)).apply {
                            putAll(source)
                            put(PdfName.Resources, nested)
                        }
                    }
                    else -> null
                }
            }
            val replacement = visited[source] ?: continue
            if (changed == null) changed = PdfDictionary().apply { putAll(objects) }
            changed.put(key, replacement)
        }
        return changed?.let { PdfDictionary().apply { putAll(original); put(PdfName.XObject, it) } }
    }

    private fun enhanceImage(stream: PdfStream): PdfStream? {
        // Stencils, masks and nonstandard color transforms need their original semantics.
        if (stream.containsKey(PdfName.SMask) || stream.containsKey(PdfName.Mask) ||
            stream.containsKey(PdfName.Decode) || stream.getAsBoolean(PdfName.ImageMask)?.value == true) return null
        val color = stream.getAsName(PdfName.ColorSpace)
        val profile = stream.getAsArray(PdfName.ColorSpace)
        val embeddedRgb = profile?.getAsName(0) == PdfName.ICCBased &&
            profile.getAsStream(1)?.getAsNumber(PdfName.N)?.intValue() == 3 &&
            stream.getAsName(PdfName.Filter) == PdfName.DCTDecode
        if (color != PdfName.DeviceGray && color != PdfName.DeviceRGB && !embeddedRgb) return null
        val width = stream.getAsNumber(PdfName.Width)?.intValue() ?: return null
        val height = stream.getAsNumber(PdfName.Height)?.intValue() ?: return null
        if (width < 2 || height < 2) return null
        val jpeg = stream.getAsName(PdfName.Filter) == PdfName.DCTDecode
        if (!jpeg && width.toLong() * height > 12_000_000L) return null
        val bytes = try {
            if (jpeg) stream.getBytes(false) else PdfImageXObject(stream).getImageBytes(true)
        } catch (_: com.itextpdf.kernel.exceptions.PdfException) { return null }
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, this)
            if (outWidth < 2 || outHeight < 2) return null
            inJustDecodeBounds = false
            inSampleSize = 1
            while (maxOf(outWidth, outHeight) / inSampleSize > edge ||
                outWidth.toLong() * outHeight / inSampleSize / inSampleSize > 6_000_000L) inSampleSize *= 2
        }
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val result = try { pipeline.enhance(raw, recipe, 0) } finally { raw.recycle() }
        return try {
            val encoded = ByteArrayOutputStream()
            check(result.compress(Bitmap.CompressFormat.JPEG, 95, encoded))
            PdfImageXObject(ImageDataFactory.create(encoded.toByteArray())).pdfObject
        } finally { result.recycle() }
    }
}

/** Edit only explicit DeviceRGB and DeviceGray color operands. Preserve original
 * text strings, fonts, paths, coordinates and spacing. Leave inline images alone. */
internal fun monochromeOperators(bytes: ByteArray, binary: Boolean): ByteArray? {
    val input = RandomAccessFileOrArray(RandomAccessSourceFactory().createSource(bytes))
    val output = ByteArrayOutputStream()
    var copied = 0
    val values = DoubleArray(3)
    var count = 0
    var start = 0
    PdfTokenizer(input).use { tokens ->
        while (tokens.nextToken()) {
            if (tokens.tokenType == PdfTokenizer.TokenType.Number && count < 3) {
                if (count == 0) start = tokens.position.toInt() - tokens.byteContent.size
                values[count++] = tokens.stringValue.toDoubleOrNull() ?: return null
                continue
            }
            if (tokens.tokenType == PdfTokenizer.TokenType.Other) {
                val op = tokens.stringValue
                if (op == "BI") break
                val rgb = count == 3 && (op == "rg" || op == "RG")
                if (rgb || (binary && count == 1 && (op == "g" || op == "G"))) {
                    val tone = if (rgb) .299 * values[0] + .587 * values[1] + .114 * values[2] else values[0]
                    val level = if (binary) (if (tone < .5) "0" else "1")
                        else ((tone.coerceIn(0.0,1.0) * 1000).roundToInt() / 1000.0).toString()
                    output.write(bytes, copied, start - copied)
                    output.write((if (rgb) "$level $level $level $op" else "$level $op").toByteArray())
                    copied = tokens.position.toInt()
                }
            }
            count = 0
        }
    }
    if (copied == 0) return null
    output.write(bytes, copied, bytes.size - copied)
    return output.toByteArray()
}
