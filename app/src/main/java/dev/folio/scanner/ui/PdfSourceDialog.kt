package dev.folio.scanner.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private enum class SourceAction { Storage, Folio, Cancel }

@Composable internal fun PdfSourceDialog(title:String,storage:()->Unit,folio:()->Unit,dismiss:()->Unit, pdfOnly:Boolean=false, options: (@Composable () -> Unit)? = null) {
    var closing by rememberSaveable(title) { mutableStateOf<SourceAction?>(null) }
    fun choose(action: SourceAction) {
        if (closing == null) closing = action
    }
    FolioDialog(onDismissRequest = { choose(SourceAction.Cancel) }, onExitComplete = when (closing) {
        SourceAction.Storage -> storage
        SourceAction.Folio -> folio
        SourceAction.Cancel -> dismiss
        null -> null
    }, title={Text(title)},text={Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(if (title == "Generate PDF") "Choose scans or images from Folio, or add images and PDFs from storage." else "Choose a PDF source",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        options?.invoke()
        listOf(Triple("Select from Storage",Icons.Outlined.FolderOpen,SourceAction.Storage),Triple(if (pdfOnly) "Folio PDFs" else "Folio Documents",Icons.Outlined.Description,SourceAction.Folio)).forEach {(label,icon,action) ->
            Surface(onClick={ choose(action) },shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.92f),border=BorderStroke(.5.dp,MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=14.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Icon(icon,null,tint=MaterialTheme.colorScheme.primary,modifier=Modifier.size(24.dp));Spacer(Modifier.width(12.dp));Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall);Icon(Icons.Outlined.ChevronRight,null,Modifier.size(20.dp))
                }
            }
        }
    }},confirmButton={TextButton(onClick={ choose(SourceAction.Cancel) }) {Text("Cancel")}})
}
