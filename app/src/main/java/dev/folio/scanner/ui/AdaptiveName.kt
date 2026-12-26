package dev.folio.scanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun AdaptiveName(
    name: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.titleMedium,
    minimumSp: Int = 13,
    lines: Int = 2,
    minLines: Int = lines,
    color: Color = LocalContentColor.current,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null
) {
    val max = style.fontSize
    val min = minOf(minimumSp.toFloat(), max.value).sp
    val autoSize = remember(min, max) { TextAutoSize.StepBased(min, max, 1.sp) }
    BasicText(name, modifier, style = style.copy(color = color),
        onTextLayout = onTextLayout, overflow = TextOverflow.Ellipsis,
        maxLines = lines, minLines = minLines, autoSize = autoSize)
}

// Centre the actual text block between the selection and overflow controls.
// Reserving a second line inside BasicText lifts a single-line name above both icons.
@Composable
internal fun PageCaption(name: String, modifier: Modifier, grid: Boolean, color: Color = LocalContentColor.current) {
    val style = if (grid) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium
    AdaptiveName(name, modifier, minimumSp = 12, minLines = 1, color = color,
        style = style.copy(textAlign = if (grid) androidx.compose.ui.text.style.TextAlign.Center
            else androidx.compose.ui.text.style.TextAlign.Start))
}

@Composable
internal fun documentBarHeight() = with(LocalDensity.current) {
    maxOf(72.dp, (MaterialTheme.typography.titleLarge.lineHeight * 2).toDp() + 8.dp)
}

@Composable
internal fun DocumentBarTitle(name: String, selection: String? = null) {
    var truncated by remember(name, selection) { mutableStateOf(false) }
    var showFullName by rememberSaveable(name) { mutableStateOf(false) }
    val modifier = if (truncated && selection == null) {
        Modifier.clickable(onClickLabel = "Show full document name") { showFullName = true }
    } else Modifier
    AdaptiveName(selection ?: name, modifier, style = MaterialTheme.typography.titleLarge,
        minimumSp = 16, minLines = 1, onTextLayout = { layout ->
            truncated = layout.hasVisualOverflow || (0 until layout.lineCount).any(layout::isLineEllipsized)
        })
    if (showFullName && selection == null) {
        FolioDialog(onDismissRequest = { showFullName = false },
            title = { Text("Document name") },
            text = { Text(name, Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { showFullName = false }) { Text("Done") } })
    }
}
