package dev.folio.scanner.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.folio.scanner.pdfanalysis.*
import kotlinx.coroutines.*
import java.io.File

// The picker can outlive the region sheet and recreate the activity.
// Save just a token, never the (potentially very large) OCR payload in the Bundle.
@Composable
internal fun rememberTableExport(model:LibraryViewModel, session:String): (WordTable,TableFormat,Int)->Unit {
    var pending by rememberSaveable(session) { mutableStateOf("") }
    val context=LocalContext.current
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val token=pending
        pending=""
        if (token.isBlank()) return@rememberLauncherForActivityResult
        val uri=result.data?.data?.takeIf { result.resultCode==android.app.Activity.RESULT_OK }
        model.run {
            withContext(Dispatchers.IO) {
                val temp=File(model.utility.folder(session,false),"table-$token.tmp")
                try {
                    if (uri!=null) {
                        check(temp.isFile)
                        model.utility.publishOutput(temp,uri)
                    }
                } finally { temp.delete() }
            }
            if (uri!=null) android.widget.Toast.makeText(context,"Table exported",android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val scope=rememberCoroutineScope()
    return { table,format,number ->
        if (pending.isEmpty()) {
            val token=java.util.UUID.randomUUID().toString()
            pending=token
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val file=File(model.utility.folder(session,false),"table-$token.tmp")
                        file.writeText(table.serialize(format,number))
                    }
                    launcher.launch(android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(android.content.Intent.CATEGORY_OPENABLE)
                        .setType(format.mime)
                        .putExtra(android.content.Intent.EXTRA_TITLE,"Table-page-$number.${format.extension}"))
                } catch (e:CancellationException) { pending="";throw e }
                catch (_:Exception) { pending=""; model.error.value="Couldn’t prepare the table. Try again." }
            }
        }
    }
}

@Composable
internal fun TableActions(model:LibraryViewModel,session:String,page:AnalysisPage,region:AnalysisRegion,
                          export:(WordTable,TableFormat,Int)->Unit) {
    val context=LocalContext.current
    var status by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    val table by produceState<WordTable?>(null,session,page,region) {
        loaded=false
        value=withContext(Dispatchers.Default) {
            try {
                val file=File(model.utility.folder(session,false),"analysis-${page.index}.jpg")
                val image=BitmapFactory.decodeFile(file.path) ?: return@withContext null
                try {
                    recognizeTable(image,page,region)?.takeIf {
                        it.rows>=2 && it.widths.size>=2 && it.cells.count { c -> c.text.isNotBlank() }>=2
                    }?.also { it.grid() }
                } finally { image.recycle() }
            } catch (e:CancellationException) { throw e }
            catch (_:Exception) { null }
        }
        loaded=true
    }
    val data=table
    if (!loaded) { LinearProgressIndicator(Modifier.fillMaxWidth());return }
    if (data==null) {
        Text("No reliable cell grid found. Copy the region text instead.",style=MaterialTheme.typography.bodySmall)
        return
    }
    var format by rememberSaveable(region.id) { mutableStateOf(if (data.hasSpans) TableFormat.HTML else TableFormat.TSV) }
    val preview=remember(data) { data.grid().take(6).joinToString("\n") { row ->
        row.take(8).joinToString("  │  ") { it.replace('\n',' ').take(32) }
    } }
    Text("${data.rows} rows × ${data.widths.size} columns",style=MaterialTheme.typography.titleSmall)
    SelectionContainer { Text(preview,Modifier.horizontalScroll(rememberScrollState()),fontFamily=FontFamily.Monospace,style=MaterialTheme.typography.bodySmall) }
    if(data.rows>6 || data.widths.size>8) Text("Preview only. Exports include the whole table.",style=MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        TableFormat.entries.filterNot { data.hasSpans && it==TableFormat.MARKDOWN }.forEach { option ->
            FilterChip(format==option,{format=option;status=""},label={Text(option.label)})
        }
    }
    Text(when {
        data.hasSpans -> "HTML and JSON preserve merged cells. Other formats leave continuation cells empty."
        format==TableFormat.MARKDOWN -> "The first row becomes the header."
        else -> "Check the values against the original before sharing."
    },style=MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Button({
            model.run {
                val clip=withContext(Dispatchers.Default) {
                    val text=data.serialize(format,page.index+1)
                    if(text.length>100000) null else if(format==TableFormat.HTML)
                        ClipData.newHtmlText("Folio table",data.serialize(TableFormat.TSV,page.index+1),text)
                    else ClipData.newPlainText("Folio table",text)
                }
                status=if(clip==null) "Table too large to copy. Use Export." else {
                    try { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip); "Table copied" }
                    catch (_:RuntimeException) { "Couldn’t copy this table. Use Export." }
                }
            }
        },Modifier.weight(1f)) {Text("Copy table")}
        OutlinedButton({export(data,format,page.index+1)},Modifier.weight(1f)) {Text("Export")}
    }
    if(status.isNotBlank()) Text(status,style=MaterialTheme.typography.bodySmall)
}
