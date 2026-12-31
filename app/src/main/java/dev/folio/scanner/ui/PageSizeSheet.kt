@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.folio.scanner.ui



import androidx.compose.foundation.*

import androidx.compose.foundation.layout.*

import androidx.compose.material3.*

import androidx.compose.runtime.*

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.core.graphics.withClip
import androidx.compose.ui.Modifier

import androidx.compose.ui.Alignment

import androidx.compose.ui.graphics.drawscope.drawIntoCanvas

import androidx.compose.ui.graphics.nativeCanvas

import androidx.compose.ui.semantics.semantics

import androidx.compose.ui.semantics.contentDescription

import androidx.compose.ui.semantics.stateDescription

import androidx.compose.ui.unit.dp

import dev.folio.scanner.data.PageLayout
import dev.folio.scanner.data.Page
import dev.folio.scanner.data.referenceIndex
import dev.folio.scanner.data.referenceLayout
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.ui.text.style.TextAlign



@Composable

internal fun PageSizeSheet(initial: PageLayout, image: android.graphics.Bitmap?, rotation: Int, dismiss: () -> Unit,
    pageCount: Int? = null, references: List<Page> = emptyList(), currentId: String? = null,
    applyToDocument: ((PageLayout) -> Unit)? = null, apply: (PageLayout) -> Unit) {

    var size by rememberSaveable { mutableStateOf(if (pageCount != null && initial.dimensions == null) "A4" else initial.size) }
    var landscape by rememberSaveable { mutableStateOf(initial.widthMm>initial.heightMm) }

    var fit by rememberSaveable { mutableStateOf(initial.fit) }

    var width by rememberSaveable { mutableStateOf(if(initial.widthMm>0) initial.widthMm.toString() else "210") }

    var height by rememberSaveable { mutableStateOf(if(initial.heightMm>0) initial.heightMm.toString() else "297") }

    var match by rememberSaveable { mutableStateOf("Paper") }
    var number by rememberSaveable { mutableStateOf("1") }
    val matchPage = match != "Paper" && references.size > 1
    val index = referenceIndex(if (match == "First page") "1" else number, references.size)
    val reference = index?.let { references[it] }
    val paper = if (matchPage) reference?.let { it.referenceLayout(fit, if (it.id == currentId) rotation else it.rotation) }
        else runCatching { PageLayout(size,fit,if(size=="Custom") width.toDouble() else if(landscape) 297.0 else 210.0,if(size=="Custom") height.toDouble() else if(landscape) 210.0 else 297.0) }.getOrNull()

    FolioSheet(onDismissRequest=dismiss) {

        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {

            Text(if (pageCount == null || pageCount == 1) "Page size" else "Make pages the same size",style=MaterialTheme.typography.titleLarge)
            if (pageCount != null) {
                val scope = when (pageCount) {
                    1 -> "the selected page"
                    references.size -> "all $pageCount pages"
                    else -> "$pageCount selected pages"
                }
                Text("Apply one paper size to $scope.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (references.size > 1) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Paper", "First page", "Choose page").forEach { option ->
                        FilterChip(match == option, { match = option }, label = { Text(option) })
                    }
                }
            }
            if (matchPage) {
                if (match == "Choose page") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(enabled = index != null && index > 0,
                            onClick = { number = requireNotNull(index).toString() }) {
                            Icon(Icons.Outlined.KeyboardArrowDown, "Decrease reference page")
                        }
                        OutlinedTextField(number, { text ->
                            number = text.take(10)
                        }, label = { Text("Page (1–"+references.size+")") }, singleLine = true,
                            textStyle = LocalTextStyle.current.copy(textAlign = TextAlign.Center),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                            isError = index == null, modifier = Modifier.weight(1f))
                        IconButton(enabled = index != null && index < references.lastIndex,
                            onClick = { number = (requireNotNull(index) + 2).toString() }) {
                            Icon(Icons.Outlined.KeyboardArrowUp, "Increase reference page")
                        }
                    }
                }
                when {
                    reference == null -> Text("Enter a page from 1 to "+references.size+".", color = MaterialTheme.colorScheme.error)
                    paper == null -> Text("This page is outside the supported 10–1000 mm range.", color = MaterialTheme.colorScheme.error)
                    else -> Text("Match page "+(reference.position + 1) + (reference.pageName?.let { " · $it" } ?: ""),
                        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            } else {
                val sizeScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().filterScrollIndicator(sizeScroll, horizontal = true)
                        .horizontalScroll(sizeScroll).padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {

                    PageLayout.sizes.filter { pageCount == null || it != "Original" }.forEach { preset ->
                        FilterChip(size==preset,{ size=preset },leadingIcon={ if(size==preset) Text("✓") },label={ Text(if(preset=="Original") "Original / Auto" else preset) })
                    }

                }

                if(size !in listOf("Original","Square","Custom")) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(!landscape,{ landscape=false },label={ Text("Portrait") })
                    FilterChip(landscape,{ landscape=true },label={ Text("Landscape") })
                }
                if(size=="Custom") {

                    OutlinedTextField(width,{ width=it },label={ Text("Width (mm)") },keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal),singleLine=true,isError=paper==null,modifier=Modifier.fillMaxWidth())

                    OutlinedTextField(height,{ height=it },label={ Text("Height (mm)") },keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal),singleLine=true,isError=paper==null,modifier=Modifier.fillMaxWidth())

                    if(paper==null) Text("Use dimensions between 10 and 1000 mm.",color=MaterialTheme.colorScheme.error)

                }

            }
            if(paper!=null && image!=null) {

                val turned=rotation % 180 != 0

                val contentWidth=if(turned) image.height else image.width

                val contentHeight=if(turned) image.width else image.height

                val ratio=paper.dimensions?.let { (it.first/it.second).toFloat() } ?: contentWidth.toFloat()/contentHeight

                Box(Modifier.fillMaxWidth().height(220.dp).background(MaterialTheme.colorScheme.surfaceContainer),contentAlignment=Alignment.Center) {

                    Canvas(Modifier.fillMaxSize().padding(12.dp).semantics { contentDescription="Page size preview"; stateDescription=(if (matchPage) match else size) + " · $fit · aspect $ratio" }) {

                        val page=dev.folio.scanner.ui.fit(this.size.width,this.size.height,ratio)

                        drawIntoCanvas { compose ->

                            val canvas=compose.nativeCanvas

                            canvas.withClip(page[0],page[1],page[0]+page[2],page[1]+page[3]) {

                            canvas.drawColor(android.graphics.Color.WHITE)

                            val sx=page[2]/contentWidth; val sy=page[3]/contentHeight

                            val scale=if(paper.fit=="Fit") minOf(sx,sy) else maxOf(sx,sy)

                            canvas.translate(page[0]+page[2]/2,page[1]+page[3]/2)

                            canvas.rotate(rotation.toFloat()); canvas.scale(scale,scale)

                            canvas.drawBitmap(image,-image.width/2f,-image.height/2f,android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))

                            }

                        }

                        drawRect(androidx.compose.ui.graphics.Color.Gray,androidx.compose.ui.geometry.Offset(page[0],page[1]),androidx.compose.ui.geometry.Size(page[2],page[3]),style=androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))

                    }

                }

            }

            paper?.dimensions?.let { Text("%.1f × %.1f mm".format(it.first, it.second),style=MaterialTheme.typography.bodyMedium) }

            if(matchPage || size!="Original") {

                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {

                    listOf("Fit","Fill").forEach { mode -> FilterChip(fit==mode,{ fit=mode },leadingIcon={ if(fit==mode) Text("✓") },label={ Text(if(mode=="Fill") "Fill / crop" else "Fit") }) }

                }

                Text(if(fit=="Fit") "Keep all content. Add white margins where needed." else "Fill the page. Content outside the page boundary is cropped.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)

            }

            Button(onClick={ paper?.let(apply) },enabled=paper!=null,modifier=Modifier.fillMaxWidth()) { Text("Apply page size") }
            if (applyToDocument != null) {
                OutlinedButton(onClick = { paper?.let(applyToDocument) }, enabled = paper?.dimensions != null,
                    modifier = Modifier.fillMaxWidth()) { Text("Use for all pages on save") }
            }

            TextButton(onClick=dismiss,modifier=Modifier.fillMaxWidth()) { Text("Cancel") }

        }

    }

}

