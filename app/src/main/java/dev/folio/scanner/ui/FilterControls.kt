package dev.folio.scanner.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import dev.folio.scanner.processing.Enhancement
import kotlin.math.roundToInt

internal class FilterEdits(initial: String) {
    private var steps by mutableStateOf(listOf(initial))
    private var position by mutableIntStateOf(0)

    var value by mutableStateOf(initial)
        private set

    val settings get() = Enhancement.decode(value)
    val canUndo get() = position > 0
    val canRedo get() = position < steps.lastIndex

    fun initialize(saved: String) {
        if (value.isNotEmpty()) return
        value = Enhancement.decode(saved).encode()
        steps = listOf(value)
    }

    fun preview(settings: Enhancement) {
        value = settings.encode()
    }

    fun apply(settings: Enhancement) {
        preview(settings)
        commit()
    }

    fun commit() {
        if (value == steps[position]) return
        steps = (steps.take(position + 1) + value).takeLast(40)
        position = steps.lastIndex
    }

    fun undo() {
        if (!canUndo) return
        position--
        value = steps[position]
    }

    fun redo() {
        if (!canRedo) return
        position++
        value = steps[position]
    }

    companion object {
        val Saver = listSaver<FilterEdits, Any>(
            save = { listOf(it.position, it.value) + it.steps },
            restore = { saved ->
                FilterEdits(saved[1] as String).apply {
                    position = saved[0] as Int
                    steps = saved.drop(2).map { it as String }
                }
            }
        )
    }
}

@Composable
internal fun rememberFilterEdits(key: Any, initial: String = Enhancement().encode()) =
    rememberSaveable(key, saver = FilterEdits.Saver) { FilterEdits(initial) }

@Composable
internal fun FilterPicker(edits: FilterEdits, enabled: Boolean = true, showHistory: Boolean = true, capsule: Boolean = false) {
    val scroll = rememberScrollState()
    val settings = edits.settings
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).filterScrollIndicator(scroll, horizontal = true)
                .horizontalScroll(scroll).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (capsule) 6.dp else 8.dp)
        ) {
            Enhancement.presets.forEach { preset ->
                FilterChip(
                    selected = if (preset == "Original") settings.activePresets.isEmpty() else preset in settings.activePresets,
                    onClick = { edits.apply(edits.settings.togglePreset(preset)) },
                    label = { Text(preset, fontSize = if (capsule) 13.sp else TextUnit.Unspecified) },
                    shape = if (capsule) CircleShape else FilterChipDefaults.shape,
                    enabled = enabled
                )
            }
        }
        if (showHistory) {
            Spacer(Modifier.width(6.dp))
            FilterHistoryControls(edits, enabled)
        }
    }
}

/** Keep frequent presets in fixed positions. Expansion uses the host's vertical scroll. */
@Composable
internal fun FilterGrid(edits: FilterEdits, enabled: Boolean = true) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val favorites = remember { listOf("Black & White", "No Shadow", "Grayscale") }
    val extras = remember { Enhancement.presets.filterNot { it in favorites } }
    val chosen = edits.settings.activePresets
    val colors = MaterialTheme.colorScheme
    val scale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 248.dp * scale.coerceAtLeast(1f)) 2 else 1
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val labels = favorites + (if (expanded) "Show less" else "All filters")
            for (label in if (expanded) labels + extras else labels) {
                val toggle = label !in Enhancement.presets
                val active = label in chosen || label == "Original" && chosen.isEmpty()
                val background by animateColorAsState(
                    if (active) colors.primary else colors.surfaceContainerHigh.copy(alpha = .45f),
                    tween(160), label = "Filter selection"
                )
                Surface(
                    onClick = {
                        if (toggle) expanded = !expanded else edits.apply(edits.settings.togglePreset(label))
                    },
                    enabled = enabled, shape = MaterialTheme.shapes.medium,
                    color = background, contentColor = if (active) colors.onPrimary else colors.onSurface,
                    border = if (active) null else BorderStroke(1.dp, colors.outlineVariant),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics {
                        if (!toggle) selected = active
                    }
                ) {
                    Row(Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                        if (active || toggle) Icon(if (active) Icons.Outlined.Check else Icons.Outlined.GridView,
                            null, Modifier.size(17.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
    val hidden = chosen.filterNot { it in favorites }
    if (!expanded && hidden.isNotEmpty()) Text(hidden.joinToString(" + "),
        Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = colors.primary)
}

@Composable
internal fun CleanupControls(edits: FilterEdits, enabled: Boolean) {
    val strength = edits.settings.cleanup
    FolioRulerDial("Cleanup", strength.toFloat(), 0f..100f, Enhancement.BALANCED.toFloat(),
        change = { edits.preview(edits.settings.copy(cleanup = it.roundToInt())) },
        finished = edits::commit, enabled = enabled,
        displayValue = if (strength == 0) "Off" else "$strength%")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((name, level) in cleanupPresets) {
            FilterChip(selected = strength == level, enabled = enabled, shape = CircleShape,
                onClick = { edits.apply(edits.settings.copy(cleanup = level)) },
                label = { Text(name, style = MaterialTheme.typography.labelMedium) })
        }
    }
}

private val cleanupPresets = listOf("Gentle" to 25, "Balanced" to Enhancement.BALANCED, "Strong" to 85)

@Composable
internal fun FilterHistoryControls(edits: FilterEdits, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val buttonColors = IconButtonDefaults.iconButtonColors(
        containerColor = colors.secondaryContainer,
        contentColor = colors.onSecondaryContainer,
        disabledContentColor = colors.onSurface.copy(alpha = .38f)
    )
    FolioGlassSurface(shape = CircleShape, raised = false) {
        Row(Modifier.padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = edits::undo, enabled = enabled && edits.canUndo,
                modifier = Modifier.size(48.dp), colors = buttonColors) {
                Icon(Icons.AutoMirrored.Outlined.Undo, "Undo filter edit", Modifier.size(22.dp))
            }
            VerticalDivider(Modifier.height(20.dp), color = colors.outlineVariant)
            IconButton(onClick = edits::redo, enabled = enabled && edits.canRedo,
                modifier = Modifier.size(48.dp), colors = buttonColors) {
                Icon(Icons.AutoMirrored.Outlined.Redo, "Redo filter edit", Modifier.size(22.dp))
            }
        }
    }
}

@Composable
internal fun Modifier.filterScrollIndicator(scroll: ScrollState, horizontal: Boolean = false): Modifier {
    val colors = MaterialTheme.colorScheme
    val emphasis = animateFloatAsState(if (scroll.isScrollInProgress) 1f else 0f, tween(160), label = "Scroll indicator")
    return drawWithContent {
        drawContent()
        val max = scroll.maxValue
        val length = if (horizontal) size.width else size.height
        if (max <= 0 || max == Int.MAX_VALUE || length <= 0f) return@drawWithContent
        val inset = 5.dp.toPx().coerceAtMost(length / 4)
        val track = length - 2 * inset
        val thumb = (track * (length / (length + max))).coerceIn(minOf(20.dp.toPx(), track), track)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val fraction = (scroll.value.toFloat() / max).coerceIn(0f, 1f)
        val start = inset + (track - thumb) * if (horizontal && rtl) (1f - fraction) else fraction
        val thickness = 3.dp.toPx()
        fun point(axis: Float) = if (horizontal) Offset(axis, size.height - inset - thickness / 2)
            else Offset(if (rtl) inset - thickness / 2 else size.width - inset - thickness / 2, axis)
        fun barSize(span: Float) = if (horizontal) Size(span, thickness) else Size(thickness, span)
        val corner = CornerRadius(thickness / 2)
        drawRoundRect(colors.outlineVariant.copy(alpha = .48f), point(inset), barSize(track), corner)
        drawRoundRect(colors.primary.copy(alpha = .56f + .44f * emphasis.value), point(start), barSize(thumb), corner)
    }
}

@Composable
internal fun EnhancementDials(filters: FilterEdits, enabled: Boolean) {
    val defaults = remember { Enhancement() }
    val config = filters.settings
    if (config.usesThreshold) CleanupControls(filters, enabled = enabled)
    Text("Light",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
    FolioRulerDial("Brightness", config.brightness.toFloat(), -80f..80f, defaults.brightness.toFloat(),
        change = { filters.preview(filters.settings.copy(brightness = it.toDouble())) }, finished = filters::commit)
    FolioRulerDial("Contrast", config.contrast.toFloat(), .5f..2f, defaults.contrast.toFloat(),
        change = { filters.preview(filters.settings.copy(contrast = it.toDouble())) }, finished = filters::commit)
    Text("Color",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
    FolioRulerDial("Saturation", config.saturation.toFloat(), 0f..2f, defaults.saturation.toFloat(),
        change = { filters.preview(filters.settings.copy(saturation = it.toDouble())) }, finished = filters::commit)
    Text("Detail",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
    FolioRulerDial("Sharpness", config.sharpness.toFloat(), 0f..2f, defaults.sharpness.toFloat(),
        change = { filters.preview(filters.settings.copy(sharpness = it.toDouble())) }, finished = filters::commit)
    if (config.usesThreshold) FolioRulerDial("Threshold", config.threshold.toFloat(), 0f..30f, defaults.threshold.toFloat(),
        change = { filters.preview(filters.settings.copy(threshold = it.toDouble())) }, finished = filters::commit)
    Text("Document",style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.primary)
    FolioRulerDial("Shadow normalization", config.shadow.toFloat(), 0f..1f, defaults.shadow.toFloat(),
        change = { filters.preview(filters.settings.copy(shadow = it.toDouble())) }, finished = filters::commit)
}
