package dev.folio.scanner.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** Equal-width destinations, wrapping together at larger accessibility scales. */
@Composable
internal fun PageTools(count: Int, content: @Composable FlowRowScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = when {
            maxWidth >= 66.dp * count * scale -> count
            count == 4 && maxWidth >= 130.dp * scale -> 2
            else -> 1
        }
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp), content = content)
    }
}

@Composable
internal fun FlowRowScope.PageTool(
    label: String, icon: ImageVector, enabled: Boolean, active: Boolean? = null,
    description: String? = null, click: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(if (active == true) colors.primaryContainer else Color.Transparent,
        label = "Selected page tool")
    Surface(onClick = click, enabled = enabled, color = background, shape = MaterialTheme.shapes.large,
        contentColor = when {
            !enabled -> colors.onSurface.copy(alpha = .38f)
            active == true -> colors.onPrimaryContainer
            else -> colors.primary
        },
        modifier = Modifier.weight(1f).heightIn(min = 60.dp).semantics {
            if (description != null) contentDescription = description
            if (active != null) selected = active
        }) {
        Column(Modifier.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            Icon(icon, null, Modifier.size(22.dp))
            Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun PageComparison(
    before: Boolean, enabled: Boolean, expanded: Boolean = false, compact: Boolean = false,
    select: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    FolioGlassSurface(shape = CircleShape, raised = false) {
        Row(Modifier.selectableGroup().padding(2.dp)) {
            for ((original, label) in listOf(true to "Before", false to "After")) {
                val active = before == original
                val textColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant
                Box(
                    Modifier.then(if (expanded) Modifier.weight(1f) else Modifier).clip(CircleShape)
                        .then(if (active) Modifier.background(colors.primaryContainer.copy(
                            alpha = if (enabled) 1f else .30f)) else Modifier)
                        .selectable(selected = active, enabled = enabled, role = Role.RadioButton) { select(original) }
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .padding(horizontal = if (compact) 3.dp else 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
                        maxLines = 1, softWrap = false,
                        color = textColor.copy(alpha = if (enabled) 1f else .38f))
                }
            }
        }
    }
}
