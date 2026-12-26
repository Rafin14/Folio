package dev.folio.scanner.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import dev.folio.scanner.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val SOURCE="https://github.com/Rafin14/Folio"

@Composable internal fun AboutFolio(updates: FolioUpdates?) {
    val context=LocalContext.current
    val urls=LocalUriHandler.current
    var page by rememberSaveable { mutableStateOf("") }
    val legal="Licenses & source code"
    val privacy="Privacy policy"
    Text("About Folio · ${BuildConfig.VERSION_NAME}",style=MaterialTheme.typography.titleMedium)
    FolioPanel {
        Column {
            UpdateSettings(updates)
            listOf(privacy,legal).forEach { label ->
                ListItem(headlineContent={ Text(label) },colors=ListItemDefaults.colors(containerColor=Color.Transparent),
                    leadingContent={ Icon(if(label==privacy) Icons.Outlined.Security else Icons.Outlined.Code,null) },
                    trailingContent={ Icon(Icons.Outlined.ChevronRight,null) },
                    modifier=Modifier.clickable {page=label})
            }
        }
    }
    if (page.isEmpty()) return
    val list=page==legal
    val notice=!list && page!=privacy
    val content by produceState<List<String>>(emptyList(),page) {
        value=emptyList()
        val current=page
        value=withContext(Dispatchers.IO) {
            try {
                if(list) context.assets.list("licenses").orEmpty().sorted()
                else {
                    val path=if(current==privacy) "privacy.txt" else "licenses/$current"
                    context.assets.open(path).bufferedReader().use { reader ->
                        reader.readLines().chunked(24).map { it.joinToString("\n") }
                    }
                }
            } catch (_:java.io.IOException) { listOf("Unable to read this notice.") }
        }
    }
    fun close() {page=if(notice) legal else ""}
    FolioDialog(onDismissRequest=::close,title={Text(page,maxLines=2)},text={
        key(page) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=390.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                if(list) item {
                    Text("Folio · GNU AGPL v3",style=MaterialTheme.typography.titleMedium)
                    TextButton({runCatching {urls.openUri(SOURCE)}}) {Text("View source on GitHub")}
                    HorizontalDivider()
                }
                items(content) { text ->
                    if(list) Text(text,Modifier.fillMaxWidth().clickable { page=text }.padding(vertical=12.dp),style=MaterialTheme.typography.bodyMedium)
                    else SelectionContainer { Text(text,style=MaterialTheme.typography.bodySmall) }
                }
            }
        }
    },confirmButton={TextButton(::close){Text(if(notice) "Back" else "Close")}})
}
