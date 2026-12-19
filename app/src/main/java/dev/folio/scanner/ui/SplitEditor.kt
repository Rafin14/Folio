package dev.folio.scanner.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.folio.scanner.pdf.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun SplitEditor(
    utility: PdfUtility, sessionId: String, stem: String, count: Int,
    ranges: String, edit: (String) -> Unit, plan: SplitPlan?, error: String?,
    quality: PdfQuality, changeQuality: (PdfQuality) -> Unit,
    folder: String?, changeFolder: () -> Unit, save: () -> Unit, discard: () -> Unit,
    busy: Boolean, failure: String?, modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    var interval by rememberSaveable(sessionId) { mutableStateOf("2") }
    var useInterval by rememberSaveable(sessionId) { mutableStateOf(false) }
    fun setInterval(text: String) {
        useInterval = true
        interval = text
        val n = text.toIntOrNull()
        edit(if (n != null && n in 1..count) SplitPlan.every(count, n).ranges else "")
    }
    fun manual(text: String) {
        useInterval = false
        edit(text)
    }
    val outputs = plan?.groups.orEmpty()
    val allSingles = outputs.size == count && outputs.indices.all { outputs[it].single() == it + 1 }
    val saveLabel = when (outputs.size) {
        0 -> "Save PDFs"
        1 -> "Save 1 PDF"
        else -> "Save ${outputs.size} PDFs"
    }
    Column(modifier.fillMaxSize().imePadding()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stem, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(if (count == 1) "1 page" else "$count pages", style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant)
                }
            }
            if (failure != null) item {
                Text(failure, color = colors.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (count > 1) item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!useInterval && !allSingles, {
                        focus.clearFocus()
                        if (useInterval || allSingles || plan == null) manual("1-$count")
                    }, enabled = !busy, label = { Text("Manual") })
                    FilterChip(!useInterval && allSingles, {
                        focus.clearFocus()
                        manual(SplitPlan.every(count, 1).ranges)
                    }, enabled = !busy, label = { Text("Every page") })
                    FilterChip(useInterval, {
                        focus.clearFocus()
                        setInterval(interval)
                    }, enabled = !busy, label = { Text("Every N") })
                }
            }
            if (count > 1) item("previews") {
                SplitStrip(utility, sessionId, count, plan, busy) { next ->
                    focus.clearFocus()
                    manual(next.ranges)
                }
            }
            if (useInterval) item {
                OutlinedTextField(interval, { if (it.length <= 4) setInterval(it) }, enabled = !busy,
                    label = { Text("Pages per PDF") }, isError = error != null,
                    supportingText = { Text(if (error != null) "Enter 1 to $count." else "The last PDF includes any remaining pages.") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            }
            if (!useInterval && count > 1) item {
                OutlinedTextField(ranges, { if (it.length <= 5000) manual(it) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Pages or ranges") }, singleLine = true, isError = error != null,
                    supportingText = { Text(error ?: "Separate files with commas, e.g. 1-2, 3") })
            }
            item {
                Text("PDF quality", style = MaterialTheme.typography.titleSmall)
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PdfQuality.entries.forEach { q ->
                        FilterChip(quality == q, { changeQuality(q) }, enabled = !busy,
                            label = { Text(q.name.lowercase().replaceFirstChar(Char::uppercase)) })
                    }
                }
            }
            if (plan != null) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Output files", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text("${plan.pages.size} of $count pages", style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant)
                }
            }
            items(outputs, key = { it.first() }) { pages ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.PictureAsPdf, null, tint = colors.primary)
                    Text(splitFilename(stem, pages), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(if (pages.size == 1) "1 page" else "${pages.size} pages",
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
            }
            item {
                TextButton(discard, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Discard operation", color = colors.error)
                }
            }
        }
        FolioActionTray {
            if (folder != null) Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Folder, null, Modifier.size(20.dp), tint = colors.primary)
                Text(folder, Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(changeFolder, enabled = !busy) { Text("Change") }
            }
            Button({ focus.clearFocus(); save() }, Modifier.fillMaxWidth().heightIn(min = 48.dp),
                enabled = !busy && plan != null) {
                Icon(if (folder == null) Icons.Outlined.FolderOpen else Icons.Outlined.SaveAlt, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(saveLabel, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@Composable
private fun SplitStrip(utility: PdfUtility, id: String, count: Int, plan: SplitPlan?, busy: Boolean, update: (SplitPlan) -> Unit) {
    val haptic = LocalHapticFeedback.current
    val pageWidth = 76.dp
    val separatorWidth = 48.dp
    val strip = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    val pages = plan?.pages ?: remember(count) { (1..count).toList() }
    FolioGlassSurface(Modifier.fillMaxWidth(), raised = false) {
        Column(Modifier.padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (plan == null) "Check the values below" else if (pages.size == 1) "Selected page" else "Tap scissors to split or join",
                modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.labelLarge)
            LazyRow(state = strip, contentPadding = PaddingValues(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(pages, key = { _, page -> page }) { index, page ->
                    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, id, page) {
                        try {
                            value = utility.galleryPreview(id, UtilityPage(source = page)).asImageBitmap()
                        } catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { /* Keep the numbered placeholder for unreadable previews. */ }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(pageWidth, 100.dp).clip(MaterialTheme.shapes.small)
                            .background(colors.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                            image?.let { Image(it, "Page $page", Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                                ?: Icon(Icons.Outlined.Description, "Page $page", tint = colors.outline)
                        }
                        Text("$page", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium)
                    }
                    val next = pages.getOrNull(index + 1)
                    if (next != null) {
                        val cut = plan != null && page in plan.ends
                        val enabled = plan != null && next == page + 1
                        val color by animateColorAsState(if (cut) colors.primary else colors.outline, tween(160), label = "Cut")
                        Column(Modifier.width(separatorWidth).height(96.dp).clip(MaterialTheme.shapes.medium)
                            .clickable(enabled = enabled && !busy) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                update(requireNotNull(plan).toggle(page))
                            }.semantics {
                                contentDescription = when {
                                    !enabled -> "Separate ranges"
                                    cut -> "Join pages $page and $next"
                                    else -> "Split after page $page"
                                }
                            }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Box(Modifier.width(1.dp).height(22.dp).background(color))
                            Icon(if (enabled) Icons.Outlined.ContentCut else Icons.Outlined.MoreHoriz, null,
                                Modifier.size(32.dp).background(if (cut) colors.primary else colors.surface, CircleShape).padding(7.dp),
                                tint = if (cut) colors.onPrimary else color)
                            Box(Modifier.width(1.dp).height(22.dp).background(color))
                        }
                    }
                }
            }
            Canvas(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(2.dp)) {
                val info = strip.layoutInfo
                if (info.totalItemsCount < 2) return@Canvas
                val step = (pageWidth + separatorWidth).toPx()
                val extent = (info.totalItemsCount * step - separatorWidth.toPx()).coerceAtLeast(1f)
                val visible = (info.viewportEndOffset - info.viewportStartOffset - info.beforeContentPadding -
                    info.afterContentPadding) / extent
                if (visible >= 1f) return@Canvas
                val width = (size.width * visible).coerceAtLeast(16.dp.toPx())
                val offset = strip.firstVisibleItemIndex * step + strip.firstVisibleItemScrollOffset
                val progress = (offset / (extent * (1f - visible))).coerceIn(0f, 1f)
                val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) 1f - progress else progress
                drawRect(colors.outlineVariant)
                drawRect(colors.primary, androidx.compose.ui.geometry.Offset(x * (size.width - width), 0f),
                    androidx.compose.ui.geometry.Size(width, size.height))
            }
        }
    }
}
