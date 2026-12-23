package app.exopdf

import app.exopdf.pdf.Export
import org.junit.Assert.assertEquals
import org.junit.Test

/** A user reported small formatting errors in PDF to Excel. */
class ExcelLayoutTest {
    private fun r(l: Float, rr: Float) = l to rr

    // A table: item names on the left, right-aligned amounts that end at x = 0.70.
    private val rows = listOf(
        listOf(r(0.10f, 0.30f), r(0.60f, 0.70f)),     // "Paper"        "5.00"
        listOf(r(0.10f, 0.25f), r(0.55f, 0.70f)),     // "Ink"      "1,250.00"
        listOf(r(0.10f, 0.20f), r(0.62f, 0.70f)),     // "Tape"         "9.5"
        listOf(r(0.05f, 0.90f)),                       // a heading across the page
    )

    @Test
    fun rightAlignedAmountsShareOneColumn() {
        val bands = Export.columnBands(rows)
        assertEquals(2, bands.size)
        assertEquals(1, Export.columnOf(bands, r(0.60f, 0.70f)))
        assertEquals(1, Export.columnOf(bands, r(0.55f, 0.70f)))
        assertEquals(1, Export.columnOf(bands, r(0.62f, 0.70f)))
        assertEquals(0, Export.columnOf(bands, r(0.10f, 0.20f)))
    }

    @Test
    fun aLineWithOneCellStartsInTheFirstColumn() {
        val bands = Export.columnBands(rows)
        assertEquals(0, Export.columnOf(bands, r(0.05f, 0.90f)))
    }

    @Test
    fun numberFormatsKeepDecimalsAndThousands() {
        assertEquals(4, Export.numberFormat("1,250.00"))   // #,##0.00
        assertEquals(3, Export.numberFormat("1,250"))      // #,##0
        assertEquals(2, Export.numberFormat("5.00"))       // 0.00
        assertEquals(0, Export.numberFormat("42"))         // General
    }
}
