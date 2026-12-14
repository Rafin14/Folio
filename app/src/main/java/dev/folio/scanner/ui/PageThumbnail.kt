package dev.folio.scanner.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import android.os.Trace
import dev.folio.scanner.data.Page
import dev.folio.scanner.data.DocumentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Native bounded cache; evicted bitmaps remain valid for visible Compose images. */
internal object ThumbnailCache {
    private val cache=object: LruCache<String,Bitmap>(16*1024*1024) {
        override fun sizeOf(key: String,value: Bitmap)=value.allocationByteCount
    }
    private val workers = Dispatchers.IO.limitedParallelism(2)
    private val locks = List(16) { Mutex() }

    fun peek(path: String): Bitmap? = cache.get(path)

    suspend fun load(page: Page, repository: DocumentRepository): Bitmap? {
        val path = page.thumbnailUri
        peek(path)?.let { return it }
        return withContext(workers) {
            locks[(path.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
                peek(path)?.let { return@withLock it }
                try {
                    val expected = minOf(768, maxOf(page.width, page.height))
                    val bounds = bounds(path)
                    // Older archives can contain small previews. A one-pixel difference is rounding.
                    val size = maxOf(bounds.outWidth, bounds.outHeight)
                    val dimensions = if (page.trashedAt == null && size < expected - 1) {
                        val repaired = try { repository.thumbnail(page) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (failure: Exception) {
                            android.util.Log.w("Folio thumbnails", "Could not upgrade thumbnail", failure)
                            path
                        }
                        if (repaired != path) return@withLock null
                        bounds(path)
                    } else bounds
                    decode(path, dimensions)?.also {
                        it.prepareToDraw()
                        cache.put(path, it)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    android.util.Log.w("Folio thumbnails", "Could not load thumbnail", failure)
                    null
                }
            }
        }
    }

    private fun bounds(path: String) = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, this)
    }

    private fun decode(path: String, bounds: BitmapFactory.Options): Bitmap? {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        Trace.beginSection("Folio thumbnail decode")
        return try {
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 768) inSampleSize *= 2
            }
            BitmapFactory.decodeFile(path, options)
        } finally {
            Trace.endSection()
        }
    }
}

@Composable
internal fun PageThumbnail(page: Page,model: LibraryViewModel,description: String,modifier: Modifier=Modifier,
    fadeIn: Boolean = true, prepared: Bitmap? = null, loadPreview: Boolean = true,
    galleryOpacity: State<Float>? = null) {
    val loaded by key(page.thumbnailUri) {
        produceState<Bitmap?>(if (loadPreview) prepared ?: ThumbnailCache.peek(page.thumbnailUri) else null, loadPreview) {
            if (loadPreview && value == null) value = prepared ?: ThumbnailCache.load(page, model.repository)
        }
    }
    val bitmap = prepared ?: loaded
    val opacity = galleryOpacity ?: if (fadeIn) animateFloatAsState(if(bitmap==null) 0f else 1f,
        animationSpec=androidx.compose.animation.core.tween(100),label="Thumbnail") else null
    val edge=MaterialTheme.colorScheme.outlineVariant
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow),contentAlignment=Alignment.Center) {
        bitmap?.let { Image(it.asImageBitmap(),description,Modifier.fillMaxSize()
            .semantics { stateDescription=if((opacity?.value ?: 1f)>=.99f) "Preview loaded" else "Loading preview" }
            .then(if (opacity != null) Modifier.galleryPreviewAlpha(opacity) else Modifier)
            .drawWithContent {
            drawContent()
            val paper=fit(size.width,size.height,it.width.toFloat()/it.height)
            drawRect(edge,Offset(paper[0],paper[1]),Size(paper[2],paper[3]),style=Stroke(1.dp.toPx()))
        },contentScale=ContentScale.Fit) }
            ?: if (loadPreview) Icon(Icons.Outlined.Description,description,tint=MaterialTheme.colorScheme.outline)
            else Box(Modifier.fillMaxSize().semantics {
                contentDescription = description
                stateDescription = "Loading preview"
            })
    }
}
