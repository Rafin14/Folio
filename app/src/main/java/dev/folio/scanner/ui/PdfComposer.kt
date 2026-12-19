package dev.folio.scanner.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.folio.scanner.pdf.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun PdfComposer(id:String, rows:List<CompositionPage>, model:LibraryViewModel,
                         busy:Boolean, add:()->Unit, changed:()->Unit) {
    val strip = rememberLazyListState()
    var active by remember(id) { mutableIntStateOf(0) }
    var target by remember(id) { mutableStateOf<String?>(null) }
    var history by remember(id) { mutableStateOf<Pair<List<CompositionPage>,List<CompositionPage>>?>(null) }
    val undo = history?.takeIf { it.first == rows }?.second
    val index = active.coerceIn(rows.indices)
    val selected = rows[index]
    fun update(next:List<CompositionPage>, position:Int, rememberChange:Boolean=true) {
        model.run {
            model.utility.updateComposition(id,rows,next)
            history = if (rememberChange) next to rows else null
            active = position
            changed()
        }
    }
    fun move(to:Int) {
        val next = rows.toMutableList()
        next.add(to,next.removeAt(index))
        update(next,to)
    }
    LaunchedEffect(active,rows.size) {
        if (strip.layoutInfo.visibleItemsInfo.none { it.index==index }) strip.animateScrollToItem(index)
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("Page ${index+1} of ${rows.size}",Modifier.weight(1f),style=MaterialTheme.typography.titleSmall)
            TextButton(onClick=add,enabled=!busy && rows.size<500) {
                Icon(Icons.Outlined.Add,null,Modifier.size(18.dp))
                Text("Add pages")
            }
        }
        LazyRow(state=strip,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            itemsIndexed(rows,key={ _,row -> row.key }) { i,row ->
                val bitmap by produceState<ImageBitmap?>(null,id,row.key) {
                    try { value=model.utility.compositionThumbnail(id,row).asImageBitmap() }
                    catch(e: CancellationException) { throw e }
                    catch(_:Exception) { /* Keep the page number visible. */ }
                }
                val colors=MaterialTheme.colorScheme
                Surface(onClick={ active=i }, enabled=!busy,shape=MaterialTheme.shapes.medium,
                    border=androidx.compose.foundation.BorderStroke(if(index==i) 2.dp else 1.dp,
                        if(index==i) colors.primary else colors.outlineVariant),
                    color=if (index==i) colors.secondaryContainer else colors.surfaceContainer) {
                    Column(Modifier.width(90.dp).padding(6.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().height(102.dp),contentAlignment=Alignment.Center) {
                            bitmap?.let { Image(it,"Page ${i+1}",Modifier.fillMaxSize()) }
                                ?: Icon(Icons.Outlined.Description,"Page ${i+1}")
                        }
                        Text("${i+1}",style=MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        Text("${selected.label}  ·  Page ${selected.page}",style=MaterialTheme.typography.bodySmall,
            maxLines=2,overflow=TextOverflow.Ellipsis,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceEvenly) {
            IconButton({move(index-1)},enabled=!busy && index>0) { Icon(Icons.Outlined.ChevronLeft,"Move earlier") }
            IconButton({target=(index+1).toString()},enabled=!busy && rows.size>1) { Icon(Icons.Outlined.SwapHoriz,"Move page to") }
            IconButton({move(index+1)},enabled=!busy && index<rows.lastIndex) { Icon(Icons.Outlined.ChevronRight,"Move later") }
            IconButton({update(rows.filterIndexed { i,_ -> i!=index },minOf(index,rows.size-2))},enabled=!busy && rows.size>1) { Icon(Icons.Outlined.DeleteOutline,"Remove page") }
            IconButton({undo?.let { update(it,0,false) }},enabled=!busy && undo!=null) { Icon(Icons.Outlined.Restore,"Undo change") }
        }
    }
    target?.let { value ->
        val pos=value.toIntOrNull()
        FolioDialog(onDismissRequest={target=null},title={Text("Move page to")},text={
            OutlinedTextField(value,{if(it.length<=3 && it.all(Char::isDigit)) target=it},
                singleLine=true,label={Text("Position (1–${rows.size})")},
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        },confirmButton={Button({target=null;move(requireNotNull(pos)-1)},enabled=!busy && pos!=null && pos in 1..rows.size && pos!=index+1){Text("Move")}},
            dismissButton={TextButton({target=null}) {Text("Cancel")}})
    }
}
