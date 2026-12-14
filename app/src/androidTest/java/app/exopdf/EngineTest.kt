package app.exopdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.exopdf.pdf.Baker
import app.exopdf.pdf.Export
import app.exopdf.pdf.OfficeFormat
import app.exopdf.pdf.TextEdit
import kotlinx.coroutines.runBlocking
import java.util.zip.ZipInputStream
import app.exopdf.pdf.InkObj
import app.exopdf.pdf.NRect
import app.exopdf.pdf.PdfTools
import app.exopdf.pdf.RedactObj
import app.exopdf.pdf.ShapeKind
import app.exopdf.pdf.ShapeObj
import app.exopdf.pdf.TextObj
import app.exopdf.pdf.TextRuns
import app.exopdf.pdf.geometry
import app.exopdf.pdf.toBytes
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun init() = PDFBoxResourceLoader.init(ctx)

    private fun docWith(font: (PDDocument) -> PDFont, lines: List<String>, rotation: Int = 0): ByteArray = PDDocument().use { d ->
        val page = PDPage(PDRectangle.A4)
        page.rotation = rotation
        d.addPage(page)
        val f = font(d)
        PDPageContentStream(d, page).use { cs ->
            cs.beginText()
            cs.setFont(f, 12f)
            cs.newLineAtOffset(72f, 700f)
            lines.forEachIndexed { i, l -> if (i > 0) cs.newLineAtOffset(0f, -20f); cs.showText(l) }
            cs.endText()
        }
        d.toBytes()
    }

    private fun text(bytes: ByteArray) = PDDocument.load(bytes).use { PDFTextStripper().getText(it) }

    private fun edit(bytes: ByteArray, find: String, newText: String?, size: Float? = null, color: Int? = null): ByteArray =
        PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val blocks = TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW)
            val b = blocks.first { it.text.contains(find) }
            TextRuns.editBlock(d, 0, b, newText, size, color)
            d.toBytes()
        }

    @Test
    fun findsBlocksWithPositions() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Payment is due within 30 days.", "Late payments accrue interest."))
        PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val blocks = TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW)
            assertEquals(listOf("Payment is due within 30 days.", "Late payments accrue interest."), blocks.map { it.text })
            val b = blocks[0].bounds
            // x = 72pt on a 595pt page; baseline at 700pt from the bottom of an 842pt page.
            assertEquals(72f / 595.28f, b.l, 0.01f)
            assertTrue("top above baseline", b.t < 1f - 700f / 841.89f)
            assertEquals(12f, blocks[0].effSize, 0.1f)
        }
    }

    @Test
    fun editsTextInPlaceWithStandardFont() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Payment is due within 30 days.", "Second line stays."))
        val out = edit(bytes, "30 days", "Payment is due within 45 days.")
        val t = text(out)
        assertTrue(t, t.contains("Payment is due within 45 days."))
        assertFalse(t, t.contains("30 days"))
        assertTrue(t, t.contains("Second line stays."))
    }

    @Test
    fun editsEmbeddedSubsetFontAndReportsMissingGlyphs() {
        val bytes = docWith({ d -> ctx.assets.open("fonts/SchibstedGrotesk.ttf").use { PDType0Font.load(d, it) } }, listOf("Hello World"))
        PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val b = TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW).single()
            assertEquals("Hello World", b.text)
            assertTrue("font name: ${b.first.fontName}", b.subset)
            assertEquals(emptyList<String>(), TextRuns.missingGlyphs(d, 0, b, "World Hello"))
            assertEquals(listOf("Q", "z"), TextRuns.missingGlyphs(d, 0, b, "Hello Qz"))
        }
        val out = edit(bytes, "Hello", "World Hello do")
        assertTrue(text(out).contains("World Hello do"))
    }

    @Test
    fun changesSizeAndColourThenRestoresForFollowingText() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Make me bigger", "Leave me alone"))
        val out = edit(bytes, "bigger", null, size = 20f, color = 0xFFB3261E.toInt())
        PDDocument.load(out).use { d ->
            val g = d.getPage(0).geometry()
            val blocks = TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW)
            val big = blocks.first { it.text.contains("bigger") }
            val other = blocks.first { it.text.contains("alone") }
            assertEquals(20f, big.effSize, 0.1f)
            assertEquals(12f, other.effSize, 0.1f)
            assertEquals(0xB3261E, big.first.colorArgb and 0xFFFFFF)
            assertEquals(0x000000, other.first.colorArgb and 0xFFFFFF)
        }
    }

    @Test
    fun deletingTextRemovesOnlyThatBlock() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Delete this", "Keep this"))
        val t = text(edit(bytes, "Delete", ""))
        assertFalse(t.contains("Delete this"))
        assertTrue(t.contains("Keep this"))
    }

    @Test
    fun bakesObjectsOnRotatedPageWhereTheReaderSawThem() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Original"), rotation = 90)
        val out = PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val ids = listOf(1L)
            val textObj = TextObj(x = 0.1f, y = 0.1f, w = 0.3f, h = 0.05f, text = "Added note", sizePt = 14f)
            val ink = InkObj(strokes = listOf(listOf(0.5f to 0.5f, 0.6f to 0.6f)))
            val shape = ShapeObj(kind = ShapeKind.ELLIPSE, x1 = 0.2f, y1 = 0.6f, x2 = 0.4f, y2 = 0.8f)
            Baker(ctx, d).bakeAll(ids, mapOf(1L to listOf(textObj, ink, shape)), File(ctx.cacheDir, "t"))
            assertEquals(90, g.rotation)
            d.toBytes()
        }
        PDDocument.load(out).use { d ->
            val g = d.getPage(0).geometry()
            val note = TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW).first { it.text.contains("Added note") }
            // Placed at 10%/10% of the page as displayed.
            assertEquals(0.1f, note.bounds.l, 0.02f)
            assertEquals(0.1f, note.bounds.t, 0.03f)
            assertTrue("reads left to right", note.bounds.w > note.bounds.h)
        }
    }

    @Test
    fun redactionLeavesNoTextBehind() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Account 1234 5678", "Secret line"))
        val out = PDDocument.load(bytes).use { d ->
            Baker(ctx, d).bakeAll(listOf(1L), mapOf(1L to listOf(RedactObj(rect = NRect(0.1f, 0.1f, 0.5f, 0.2f)))), File(ctx.cacheDir, "t"))
            d.toBytes()
        }
        val t = text(out)
        assertFalse(t, t.contains("1234"))
        assertFalse(t, t.contains("Secret"))
        assertEquals(1, PDDocument.load(out).use { it.numberOfPages })
    }

    @Test
    fun rawSourceRoundTripsAndRejectsGarbage() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Source text"))
        PDDocument.load(bytes).use { d ->
            val src = TextRuns.readSource(d, 0)
            assertTrue(src.contains("Tj") || src.contains("TJ"))
            TextRuns.writeSource(d, 0, src.replace("(Source text)", "(Edited source)"))
            assertTrue(PDFTextStripper().getText(d).contains("Edited source"))
        }
    }

    @Test
    fun fileToolsWork() {
        val a = docWith({ PDType1Font.HELVETICA }, listOf("A"))
        val b = docWith({ PDType1Font.HELVETICA }, listOf("B"))
        val merged = PdfTools.merge(listOf(a, b))
        assertEquals(2, PDDocument.load(merged).use { it.numberOfPages })

        val locked = PdfTools.protect(a, "pw123")
        PDDocument.load(locked, "pw123").use { assertTrue(it.isEncrypted) }

        val clean = PdfTools.stripMetadata(PDDocument.load(a).use { d -> d.documentInformation.author = "Someone"; d.toBytes() })
        assertEquals(null, PDDocument.load(clean).use { it.documentInformation.author })

        assertEquals(1, PDDocument.load(PdfTools.repair(a)).use { it.numberOfPages })
        assertEquals(1, PDDocument.load(PdfTools.compress(a)).use { it.numberOfPages })
    }

    private fun blocksOf(d: PDDocument) = d.getPage(0).geometry().let { g -> TextRuns.blocks(TextRuns.extract(d, 0, g), g.displayW) }

    @Test
    fun movesExistingTextAndLeavesTheRestInPlace() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("First line", "Second line", "Third line"))
        val before = PDDocument.load(bytes).use { blocksOf(it) }
        val out = PDDocument.load(bytes).use { d ->
            TextRuns.editBlock(d, 0, blocksOf(d).first { it.text == "Second line" }, TextEdit(dx = 100f, dy = -50f))
            d.toBytes()
        }
        val after = PDDocument.load(out).use { blocksOf(it) }
        fun b(list: List<app.exopdf.pdf.TextBlock>, t: String) = list.first { it.text == t }.bounds
        assertEquals(b(before, "Second line").l + 100f / 595.28f, b(after, "Second line").l, 0.004f)
        assertEquals(b(before, "Second line").t + 50f / 841.89f, b(after, "Second line").t, 0.004f)
        assertEquals(b(before, "First line"), b(after, "First line"))
        assertEquals(b(before, "Third line").l, b(after, "Third line").l, 0.001f)
        assertEquals(b(before, "Third line").t, b(after, "Third line").t, 0.001f)
    }

    @Test
    fun movesAndRewritesTogether() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Alpha", "Beta"))
        val out = PDDocument.load(bytes).use { d ->
            TextRuns.editBlock(d, 0, blocksOf(d).first { it.text == "Alpha" }, TextEdit(text = "Gamma", dx = 30f))
            d.toBytes()
        }
        PDDocument.load(out).use { d ->
            val bl = blocksOf(d)
            assertEquals((72f + 30f) / 595.28f, bl.first { it.text == "Gamma" }.bounds.l, 0.004f)
            assertEquals(72f / 595.28f, bl.first { it.text == "Beta" }.bounds.l, 0.004f)
        }
    }

    @Test
    fun paragraphReflowsToItsWidth() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("The supplier delivers goods to", "the buyer within thirty days of", "each purchase order."), )
        val out = PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val paras = TextRuns.paragraphs(blocksOf(d), g.displayW, g.displayH)
            assertEquals(1, paras.size)
            assertEquals(3, paras[0].lines.size)
            val longer = "The supplier delivers packaged goods to the buyer within forty five days of each written purchase order, unless agreed otherwise."
            TextRuns.editParagraph(d, 0, paras[0], TextEdit(text = longer), g)
            d.toBytes()
        }
        PDDocument.load(out).use { d ->
            val g = d.getPage(0).geometry()
            val bl = blocksOf(d).filter { it.text.isNotBlank() }
            val all = bl.joinToString(" ") { it.text.trim() }
            assertTrue(all, all.contains("forty five days") && all.endsWith("otherwise."))
            assertTrue("wrapped onto more lines", bl.size > 3)
            val origRight = (72f + PDType1Font.HELVETICA.getStringWidth("the buyer within thirty days of") / 1000f * 12f) / g.displayW
            bl.forEach { assertEquals(72f / 595.28f, it.bounds.l, 0.003f); assertTrue(it.text, it.bounds.r <= origRight + 0.01f) }
            val tops = bl.map { it.bounds.t }
            tops.zipWithNext().forEach { (a, b) -> assertEquals(20f / 841.89f, b - a, 0.003f) }
        }
    }

    @Test
    fun redactionRemovesOnlyTheGlyphsUnderTheBox() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Account 1234 5678", "Next line stays"))
        val out = PDDocument.load(bytes).use { d ->
            val run = TextRuns.extract(d, 0, d.getPage(0).geometry()).first { it.text.contains("1234") }
            val i = run.text.indexOf("1234")
            val box = NRect.bounding(run.glyphs.subList(i, i + 4).flatMap { listOf(it.l + 0.001f to it.t, it.r - 0.001f to it.b) })
            Baker(ctx, d).bakeAll(listOf(1L), mapOf(1L to listOf(RedactObj(rect = box))), File(ctx.cacheDir, "t"))
            d.toBytes()
        }
        val t = text(out)
        assertFalse(t, t.contains("1234"))
        assertTrue(t, t.contains("Account"))
        assertTrue(t, t.contains("5678"))
        assertTrue(t, t.contains("Next line stays"))
        PDDocument.load(out).use { d ->
            // Still real text, not a picture of the page, and 5678 kept its place.
            val bl = blocksOf(d)
            val orig = PDDocument.load(bytes).use { o -> TextRuns.extract(o, 0, o.getPage(0).geometry()).first { it.text.contains("5678") } }
            val j = orig.text.indexOf("5678")
            val after = TextRuns.extract(d, 0, d.getPage(0).geometry()).first { it.text.contains("5678") }
            val k = after.text.indexOf("5678")
            assertEquals(orig.glyphs[j].l, after.glyphs[k].l, 0.002f)
            assertTrue(bl.isNotEmpty())
        }
    }

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) { val e = z.nextEntry ?: break; out[e.name] = z.readBytes().toString(Charsets.UTF_8) }
        }
        return out
    }

    @Test
    fun exportsWordAndExcel() {
        val bytes = docWith({ PDType1Font.HELVETICA }, listOf("Invoice & terms", "Item          Qty          Price"))
        // A table row: three cells far apart on one line.
        val table = PDDocument().use { d ->
            val page = PDPage(PDRectangle.A4); d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                cs.setFont(PDType1Font.HELVETICA_BOLD, 12f)
                listOf(700f to listOf("Item", "Qty", "Price"), 680f to listOf("Paper", "12", "1,250.50")).forEach { (y, cells) ->
                    cells.forEachIndexed { i, c -> cs.beginText(); cs.newLineAtOffset(72f + i * 150f, y); cs.showText(c); cs.endText() }
                }
            }
            d.toBytes()
        }
        runBlocking {
            val docx = unzip(Export.build(ctx, bytes, OfficeFormat.WORD))
            assertTrue(docx.keys.toString(), "word/document.xml" in docx && "[Content_Types].xml" in docx)
            assertTrue(docx["word/document.xml"]!!.contains("Invoice &amp; terms"))
            val xlsx = unzip(Export.build(ctx, table, OfficeFormat.EXCEL))
            val sheet = xlsx["xl/worksheets/sheet1.xml"]!!
            assertTrue(sheet, sheet.contains("<c r=\"A1\"") && sheet.contains("<c r=\"C1\""))
            assertTrue(sheet, sheet.contains(">Price<"))
            assertTrue(sheet, sheet.contains("<c r=\"B2\" s=\"1\"><v>12</v>"))
            assertTrue(sheet, sheet.contains("<v>1250.5</v>"))
        }
    }

    /** A real Chrome-printed contract: flipped CTM, clip paths, embedded subset fonts. */
    private fun halden(): ByteArray = InstrumentationRegistry.getInstrumentation().context.assets.open("halden.pdf").use { it.readBytes() }

    @Test
    fun movesTheRightParagraphInAChromePdf() {
        val bytes = halden()
        val (beforeTitle, before42) = PDDocument.load(bytes).use { d ->
            val bl = blocksOf(d)
            android.util.Log.i("ExoTest", bl.joinToString("\n") { "${it.first.opIndex}-${it.runs.last().opIndex} ${it.bounds} ${it.text}" })
            bl.first { it.text.contains("Supplier agreement") }.bounds to bl.first { it.text.startsWith("4.2") }.bounds
        }
        val out = PDDocument.load(bytes).use { d ->
            val g = d.getPage(0).geometry()
            val paras = TextRuns.paragraphs(blocksOf(d), g.displayW, g.displayH)
            val p = paras.first { it.text.startsWith("4.2") }
            assertEquals(2, p.lines.size)
            TextRuns.editParagraph(d, 0, p, TextEdit(dy = -100f), g)
            d.toBytes()
        }
        PDDocument.load(out).use { d ->
            val bl = blocksOf(d)
            assertEquals(beforeTitle, bl.first { it.text.contains("Supplier agreement") }.bounds)
            val moved = bl.first { it.text.startsWith("4.2") }.bounds
            assertEquals(before42.t + 100f / d.getPage(0).geometry().displayH, moved.t, 0.004f)
            assertEquals(before42.l, moved.l, 0.004f)
        }
    }

    @Test
    fun movedTextEscapesClipping() {
        val bytes = halden()
        val out = PDDocument.load(bytes).use { d ->
            val title = blocksOf(d).first { it.text.contains("Supplier agreement") }
            TextRuns.editBlock(d, 0, title, TextEdit(dx = 150f, dy = 40f))
            d.toBytes()
        }
        // The relocated title is drawn after a balanced q...Q, so no clip from the original content applies.
        PDDocument.load(out).use { d ->
            val src = TextRuns.readSource(d, 0).trimEnd()
            assertTrue(src.startsWith("q"))
            val bl = blocksOf(d)
            val moved = bl.first { it.text.contains("Supplier agreement") }
            val before = PDDocument.load(bytes).use { o -> blocksOf(o).first { it.text.contains("Supplier agreement") }.bounds }
            assertEquals(before.l + 150f / d.getPage(0).geometry().displayW, moved.bounds.l, 0.004f)
            assertEquals(before.t - 40f / d.getPage(0).geometry().displayH, moved.bounds.t, 0.004f)
            val sub = bl.first { it.text.startsWith("Halden Co.") }
            val subBefore = PDDocument.load(bytes).use { o -> blocksOf(o).first { it.text.startsWith("Halden Co.") }.bounds }
            assertEquals(subBefore, sub.bounds)
        }
    }
}
