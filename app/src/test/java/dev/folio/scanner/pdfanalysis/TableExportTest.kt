package dev.folio.scanner.pdfanalysis

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class TableExportTest {
    private val box=Box(0f,0f,100f,100f)
    private val sample=WordTable(box,0,2,listOf(50f,50f),listOf(
        WordCell(0,0,1,1,"Name | value"),WordCell(0,1,1,1,"<script>"),
        WordCell(1,0,1,1,"=A1"),WordCell(1,1,1,1,"quote\"\nnext")))
    @Test fun escapesSpreadsheetAndMarkup() {
        assertTrue(sample.serialize(TableFormat.TSV,1).contains("'=A1\t"))
        assertTrue(sample.serialize(TableFormat.CSV,1).contains("\"quote\"\"\nnext\""))
        assertTrue(sample.serialize(TableFormat.MARKDOWN,1).contains("\\|"))
        assertTrue(sample.serialize(TableFormat.HTML,1).contains("&lt;script&gt;"))
        assertEquals(4,JSONObject(sample.serialize(TableFormat.JSON,1)).getJSONArray("cells").length())
    }
    @Test fun preserveSpansAndRejectAmbiguity() {
        val merged=sample.copy(cells=listOf(WordCell(0,0,1,2,"Top"))+sample.cells.drop(2))
        assertTrue(merged.serialize(TableFormat.HTML,2).contains("colspan=\"2\""))
        assertEquals(listOf("Top",""),merged.grid()[0])
        assertThrows(IllegalArgumentException::class.java) { merged.serialize(TableFormat.MARKDOWN,1) }
        assertThrows(IllegalArgumentException::class.java) { merged.copy(cells=merged.cells+merged.cells.first()).grid() }
        assertThrows(IllegalArgumentException::class.java) { sample.copy(cells=sample.cells.dropLast(1)).grid() }
    }
    @Test fun separatedColumnsAndFullWidthAnchors() {
        fun p(x:Float,y:Float,n:Int)=WordParagraph(Box(x,y,x+30,y+10),n,listOf(WordRun("$n")))
        val blocks=listOf(p(0f,0f,0),p(60f,0f,1),p(0f,20f,2),p(60f,20f,3),sample.copy(order=4))
        assertEquals(listOf(0,2,1,3,4),readingOrder(blocks,100).map { it.order })
    }
}
