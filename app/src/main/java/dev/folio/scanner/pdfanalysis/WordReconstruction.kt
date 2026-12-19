package dev.folio.scanner.pdfanalysis

import android.graphics.Bitmap
import java.io.File

fun reconstructWordPage(page:AnalysisPage,bitmap:Bitmap,pdf:PdfiumDocument,folder:File,cancelled:()->Unit={}):WordPage {
    val blocks=mutableListOf<WordBlock>();val warnings=mutableListOf<String>()
    val figures=reconcileFigures(page).filter {figure ->
        // A scanned background is not an editable figure and must not become a screenshot document.
        figure.box.width*figure.box.height<page.width*page.height*.8f || page.text.isBlank()
    }
    val visualRegions=figures.map {it.box}
    val ordered=page.regions.sortedBy {it.order}
    val mainHeading=ordered.firstOrNull { it.text.isNotBlank() && it.label !in listOf("header","footer","number") }
    for(region in ordered) {
        cancelled()
        if(region.label in setOf("image","chart","header_image","footer_image","display_formula","seal")) continue
        if(region.text.isBlank()) continue
        if(region.label=="table") {
            val table=recognizeTable(bitmap,page,region)
            if(table!=null) {blocks+=table;continue}
            warnings+="Page ${page.index+1}: table borders could not establish a reliable cell grid; table text remains editable paragraphs."
        }
        if(visualRegions.any {it.overlap(region.box)>.8f}) continue
        val chars=List(page.characters.length()) {page.characters.getJSONObject(it)}.filter {val b=boxFrom(it.getJSONArray("box"));region.box.contains((b.left+b.right)/2,(b.top+b.bottom)/2)}
        val font=chars.map {it.optString("font")}.filter {it.isNotBlank()}.groupingBy {it}.eachCount().maxByOrNull {it.value}?.key?.substringAfter('+') ?: "Arial"
        val italic=chars.count {it.optInt("flags") and 64!=0}>chars.size/2
        val heading=when(region.label) {"doc_title"->1;"paragraph_title"->if(region==mainHeading && ordered.none {it.label=="doc_title"}) 1 else 2;else->0}
        val number=Regex("^\\s*(\\d+)[.)]\\s+").find(region.text)
        val bullet=Regex("^\\s*[•●▪]\\s+").find(region.text)
        val list=if(number!=null) "number:${number.groupValues[1]}" else if(bullet!=null) "bullet" else ""
        val text=if(number!=null) region.text.substring(number.range.last+1) else if(bullet!=null) region.text.substring(bullet.range.last+1) else region.text
        val alignment=if(region.box.left>page.width*.15 && region.box.right<page.width*.85 && kotlin.math.abs((region.box.left+region.box.right)/2-page.width/2)<page.width*.05) "center" else "left"
        blocks+=WordParagraph(region.box,region.order,listOf(WordRun(text,region.fontSize,region.bold,italic,font)),heading,alignment,list)
    }
    for(figure in figures) {
        cancelled()
        val output=extractFigure(pdf,page,figure.copy(format=FigureFormat.PNG),folder,cancelled)
        val image=if(output.format==FigureFormat.VECTOR) {
            val png=File(folder,"word-${figure.id}.png")
            PdfiumDocument(output.file).use {vector ->val rendered=vector.render(0,2400);try {png.outputStream().use {check(rendered.compress(Bitmap.CompressFormat.PNG,100,it))}} finally {rendered.recycle()}}
            output.file.delete();png
        } else output.file
        val order=page.regions.filter {it.box.overlap(figure.box)>.6f}.minOfOrNull {it.order} ?: (page.regions.maxOfOrNull {it.order} ?: 0)+1
        blocks+=WordFigure(figure.box,order,image,figure.caption)
    }
    return WordPage(page.widthPt,page.heightPt,page.width,page.height,readingOrder(blocks,page.width),warnings)
}

// Reorder only overlapping vertical bands with a genuine central gutter.
// Keep spanning titles, figures, tables and single-column paragraphs as anchors.
internal fun readingOrder(blocks:List<WordBlock>,width:Int):List<WordBlock> {
    val ordered=blocks.sortedWith(compareBy<WordBlock> {it.order}.thenBy {it.box.top}.thenBy {it.box.left})
    val result=mutableListOf<WordBlock>()
    val band=mutableListOf<WordBlock>()
    fun flush() {
        val (left,right)=band.partition { it.box.left<width*.5f }
        if(left.size>=2 && right.size>=2 &&
            left.maxOf { it.box.right }+width*.025f<right.minOf { it.box.left } &&
            left.minOf { it.box.top }<right.maxOf { it.box.bottom } &&
            right.minOf { it.box.top }<left.maxOf { it.box.bottom }) {
            result.addAll(left.sortedBy { it.box.top })
            result.addAll(right.sortedBy { it.box.top })
        } else result.addAll(band)
        band.clear()
    }
    for (block in ordered) {
        if(block is WordParagraph && block.heading==0 &&
            (block.box.right<=width*.49f || block.box.left>=width*.5f)) band+=block
        else { flush();result+=block }
    }
    flush()
    return result
}
