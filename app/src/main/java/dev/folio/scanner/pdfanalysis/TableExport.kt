package dev.folio.scanner.pdfanalysis

import org.json.JSONArray
import org.json.JSONObject

internal enum class TableFormat(val label:String,val extension:String,val mime:String) {
    TSV("TSV","tsv","text/tab-separated-values"), MARKDOWN("Markdown","md","text/markdown"),
    HTML("HTML","html","text/html"), CSV("CSV","csv","text/csv"),
    JSON("JSON","json","application/json"), TEXT("Plain text","txt","text/plain")
}

internal val WordTable.hasSpans get() = cells.any { it.rowSpan>1 || it.columnSpan>1 }

internal fun WordTable.grid(): List<List<String>> {
    require(rows in 1..500 && widths.size in 1..200 && rows*widths.size <= 20000)
    val seen = Array(rows) { BooleanArray(widths.size) }
    val result = List(rows) { MutableList(widths.size) { "" } }
    for (cell in cells) {
        require(cell.rowSpan>0 && cell.columnSpan>0 && cell.row>=0 && cell.column>=0)
        require(cell.rowSpan<=rows-cell.row && cell.columnSpan<=widths.size-cell.column)
        for (i in cell.row until cell.row+cell.rowSpan) for (j in cell.column until cell.column+cell.columnSpan) {
            require(!seen[i][j])
            seen[i][j]=true
        }
        result[cell.row][cell.column]=cell.text
    }
    require(seen.all { row -> row.all { it } })
    return result
}

private fun String.safeCell() = if (trimStart().firstOrNull() in listOf('=','+','-','@') &&
    trim().toDoubleOrNull()==null) "'"+this else this
private fun String.oneLine() = replace(Regex("[\\r\\n\\t]+")," ")
private fun String.htmlText() = replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\n","<br>")

internal fun WordTable.serialize(format: TableFormat, pageNumber:Int): String {
    val matrix=grid()
    return when (format) {
        TableFormat.JSON -> JSONObject().put("version",1).put("page",pageNumber).put("box",box.json())
            .put("rows",rows).put("columns",widths.size).put("indexBase",0).put("order",order)
            .put("cells",JSONArray(cells.map { JSONObject().put("row",it.row).put("column",it.column)
                .put("rowSpan",it.rowSpan).put("columnSpan",it.columnSpan).put("text",it.text) })).toString(2)
        TableFormat.HTML -> buildString {
            val byRow=cells.groupBy { it.row }
            append("<table>")
            repeat(rows) { i ->
                append("<tr>")
                byRow[i].orEmpty().sortedBy { it.column }.forEach {
                    append("<td rowspan=\"${it.rowSpan}\" colspan=\"${it.columnSpan}\">${it.text.htmlText()}</td>")
                }
                append("</tr>")
            }
            append("</table>")
        }
        TableFormat.MARKDOWN -> {
            require(!hasSpans)
            val lines=matrix.map { row -> row.joinToString(" | ","| "," | ") {
                it.oneLine().htmlText().replace("\\","\\\\").replace("|","\\|")
            } }.toMutableList()
            lines.add(1,"|"+ " --- |".repeat(widths.size))
            lines.joinToString("\n")
        }
        TableFormat.CSV -> matrix.joinToString("\r\n") { row -> row.joinToString(",") {
            "\"" + it.safeCell().replace("\"","\"\"") + "\""
        } }
        TableFormat.TSV -> matrix.joinToString("\n") { row -> row.joinToString("\t") { it.oneLine().safeCell() } }
        TableFormat.TEXT -> matrix.joinToString("\n") { row -> row.joinToString("   ") { it.oneLine() } }
    }
}
