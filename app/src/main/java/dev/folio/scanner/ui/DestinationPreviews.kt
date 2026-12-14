package dev.folio.scanner.ui

import android.graphics.Bitmap
import android.os.Build
import android.os.Trace
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import dev.folio.scanner.data.DocumentRepository
import dev.folio.scanner.data.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlin.math.ceil

internal data class PreviewWindow(val columns: Int, val visible: Int) {
    fun <T> split(items: List<T>, target: Int): Pair<List<T>, List<T>> {
        val firstRow = target.coerceAtLeast(0) / columns * columns
        val first = minOf(firstRow, (items.size - visible).coerceAtLeast(0))
        val end = (first + visible).coerceAtMost(items.size)
        val prefetchEnd = (end + columns.coerceAtMost(2)).coerceAtMost(items.size)
        return items.subList(first, end) to items.subList(end, prefetchEnd)
    }
}

@Composable
internal fun previewWindow(grid: Boolean, minCell: Int, gap: Int, listHeight: Int): PreviewWindow {
    val viewport = LocalConfiguration.current
    val scale = LocalDensity.current.fontScale
    return remember(grid, minCell, gap, listHeight, viewport.screenWidthDp, viewport.screenHeightDp, scale) {
        val width = (viewport.screenWidthDp - 32).coerceAtLeast(1)
        val columns = if (grid) ((width + gap) / (minCell + gap)).coerceAtLeast(1) else 1
        val cellWidth = (width - gap * (columns - 1)).toFloat() / columns
        val rowHeight = if (grid) cellWidth / .77f + 48f * scale + gap else listHeight + gap.toFloat()
        val rows = ceil((viewport.screenHeightDp - 140).coerceAtLeast(1) / rowHeight).toInt()
        PreviewWindow(columns, (columns * rows).coerceIn(1, 12))
    }
}

// Start the same Room stream the editor will collect as soon as navigation accepts the tap.
// The back-stack entry owns both jobs, including during interrupted navigation.
internal class GalleryOpening(
    repository: DocumentRepository, id: String, match: String, window: PreviewWindow
) : ViewModel() {
    val pages = repository.dao.observePages(id).stateIn(
        viewModelScope + Dispatchers.IO, SharingStarted.WhileSubscribed(5_000, 0), null
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val items = pages.filterNotNull().first()
            val target = if (match.isEmpty()) 0 else items.indexOfFirst { it.id == match }
            val (visible, _) = window.split(items, target)
            visible.forEach { page -> launch { ThumbnailCache.load(page, repository) } }
        }
    }
}

internal fun NavBackStackEntry.galleryOpening(
    model: LibraryViewModel, id: String, match: String, window: PreviewWindow
): GalleryOpening = ViewModelProvider(this, viewModelFactory {
    initializer { GalleryOpening(model.repository, id, match, window) }
})[GalleryOpening::class.java]

internal data class GalleryPreviews<T>(val bitmaps: Map<T, Bitmap?>?, val opacity: State<Float>) {
    val ready: Boolean get() = bitmaps != null
}

internal fun Modifier.galleryPreviewAlpha(opacity: State<Float>): Modifier =
    graphicsLayer {
        alpha = opacity.value
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }

// Starts as soon as the destination composes. Later Room emissions and scrolling never re-block it.
@Composable
internal fun <T> initialViewportPreviews(
    destination: String,
    items: List<T>?,
    window: PreviewWindow,
    target: (List<T>) -> Int,
    layoutReady: () -> Boolean,
    beforeLoad: (Int) -> Unit = {},
    cached: ((T) -> Bitmap?)? = null,
    load: suspend (T) -> Bitmap?
): GalleryPreviews<T> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestItems = rememberUpdatedState(items)
    val latestTarget = rememberUpdatedState(target)
    val latestLoad = rememberUpdatedState(load)
    val latestLayout = rememberUpdatedState(layoutReady)
    val latestPosition = rememberUpdatedState(beforeLoad)
    return key(destination) {
        // A prepared viewport should be visible on the very first frame of the route.
        val warm = remember {
            if (items == null || cached == null) false
            else window.split(items, target(items)).first.all { cached(it) != null }
        }
        val reveal = remember { Animatable(if (warm) 1f else 0f) }
        val bitmaps by produceState<Map<T, Bitmap?>?>(if (warm) emptyMap() else null, lifecycle) {
            val cookie = System.identityHashCode(this)
            if (Build.VERSION.SDK_INT >= 29) Trace.beginAsyncSection("Folio initial viewport", cookie)
            val adjacent = try {
                val initial = snapshotFlow { latestItems.value }.filterNotNull().first()
                val first = latestTarget.value(initial)
                latestPosition.value(first)
                val (visible, neighbors) = window.split(initial, first)
                if (!warm) {
                    value = coroutineScope {
                        visible.map { item -> async { item to latestLoad.value(item) } }.awaitAll().toMap()
                    }
                    if (initial.isNotEmpty()) {
                        snapshotFlow { latestItems.value.isNullOrEmpty() || latestLayout.value() }.first { it }
                    }
                }
                neighbors
            } finally {
                if (Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection("Folio initial viewport", cookie)
            }
            // Keep the prepared batch alive until visible cells have painted the shared fade.
            if (!warm) reveal.animateTo(1f, FolioMotion.previewReveal())
            value = emptyMap()
            // The initial viewport never waits for navigation. Neighboring items can.
            lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
            adjacent.forEach { latestLoad.value(it) }
        }
        GalleryPreviews(bitmaps, reveal.asState())
    }
}

@Composable
internal fun DestinationLoading(label: String, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(28.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
