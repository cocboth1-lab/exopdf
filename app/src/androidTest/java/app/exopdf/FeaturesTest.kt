package app.exopdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.exopdf.pdf.Baker
import app.exopdf.pdf.Bookmark
import app.exopdf.pdf.Display
import app.exopdf.pdf.Export
import app.exopdf.pdf.Find
import app.exopdf.pdf.FindOptions
import app.exopdf.pdf.HeaderFooter
import app.exopdf.pdf.MarkKind
import app.exopdf.pdf.MarkObj
import app.exopdf.pdf.NRect
import app.exopdf.pdf.NewField
import app.exopdf.pdf.NoteObj
import app.exopdf.pdf.PageOps
import app.exopdf.pdf.PdfTools
import app.exopdf.pdf.Permissions
import app.exopdf.pdf.Protection
import app.exopdf.pdf.StampObj
import app.exopdf.pdf.Structure
import app.exopdf.pdf.TextRuns
import app.exopdf.pdf.Watermark
import app.exopdf.pdf.geometry
import app.exopdf.pdf.mapped
import app.exopdf.pdf.toBytes
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Engine checks for the features added in 0.0.8b (ported from the Windows version). */
@RunWith(AndroidJUnit4::class)
class FeaturesTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun init() = PDFBoxResourceLoader.init(ctx)

    /** Three A4 pages: a heading and body on each, plus "Price" twice on page 1. */
    private fun sample(): ByteArray = PDDocument().use { d ->
        for (p in 0 until 3) {
            val page = PDPage(PDRectangle.A4)
            d.addPage(page)
            PDPageContentStream(d, page).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA_BOLD, 20f); cs.newLineAtOffset(72f, 760f); cs.showText("Section ${p + 1} overview"); cs.endText()
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(72f, 720f)
                cs.showText(if (p == 0) "Price list. The Price stays private." else "Body text on page ${p + 1} for testing."); cs.endText()
                cs.beginText(); cs.setFont(PDType1Font.HELVETICA, 11f); cs.newLineAtOffset(72f, 700f); cs.showText("Another plain line of body copy here."); cs.endText()
            }
        }
        d.toBytes()
    }

    private fun text(bytes: ByteArray, page: Int? = null) = PDDocument.load(bytes).use { d ->
        PDFTextStripper().apply { if (page != null) { startPage = page + 1; endPage = page + 1 } }.getText(d)
    }

    private fun edit(bytes: ByteArray, f: (PDDocument) -> Unit): ByteArray = PDDocument.load(bytes).use { d -> f(d); d.toBytes() }

    private fun render(bytes: ByteArray, page: Int, w: Int = 595): Bitmap {
        val f = File(ctx.cacheDir, "t-${System.nanoTime()}.pdf").apply { writeBytes(bytes) }
        try {
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                PdfRenderer(fd).use { r ->
                    r.openPage(page).use { p ->
                        val b = Bitmap.createBitmap(w, w * p.height / p.width, Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return b
                    }
                }
            }
        } finally { f.delete() }
    }

    private fun count(b: Bitmap, pick: (Int, Int, Int) -> Boolean): Int {
        var n = 0
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (c in px) if (pick(Color.red(c), Color.green(c), Color.blue(c))) n++
        return n
    }

    @Test
    fun bookmarksRoundTripAndHeadings() {
        val out = edit(sample()) { d ->
            Structure.setBookmarks(d, listOf(Bookmark("Report", 0, 0), Bookmark("Detail", 1, 1), Bookmark("End", 2, 0)))
        }
        val marks = PDDocument.load(out).use { Structure.bookmarks(it) }
        assertEquals(listOf("Report" to 0, "Detail" to 1, "End" to 2), marks.map { it.title to it.page })
        assertEquals(listOf(0, 1, 0), marks.map { it.level })
        val heads = PDDocument.load(out).use { Structure.headings(it) }
        assertEquals(3, heads.size)
        assertTrue(heads[0].title.startsWith("Section 1"))
    }

    @Test
    fun linksAddReadRemove() {
        val out = edit(sample()) { d ->
            Structure.addLink(d, 0, NRect(0.1f, 0.1f, 0.4f, 0.14f), "https://example.org/exo", 0)
            Structure.addLink(d, 0, NRect(0.1f, 0.2f, 0.4f, 0.24f), null, 2)
        }
        val links = PDDocument.load(out).use { Structure.links(it, 0) }
        assertEquals(2, links.size)
        assertEquals("https://example.org/exo", links[0].target)
        assertEquals(2, links[1].page)
        assertEquals(0.1f, links[0].rect.l, 0.002f)
        val fewer = edit(out) { Structure.removeAnnot(it, 0, links[0].annot) }
        assertEquals(1, PDDocument.load(fewer).use { Structure.links(it, 0) }.size)
    }

    @Test
    fun formFieldsLifecycle() {
        var out = edit(sample()) { d ->
            Structure.addField(d, 0, NRect(0.1f, 0.4f, 0.5f, 0.43f), NewField.TEXT, "Name")
            Structure.addField(d, 0, NRect(0.1f, 0.45f, 0.13f, 0.47f), NewField.CHECK, "Agree")
            Structure.addField(d, 0, NRect(0.1f, 0.5f, 0.13f, 0.52f), NewField.RADIO, "Size", "Small")
            Structure.addField(d, 0, NRect(0.2f, 0.5f, 0.23f, 0.52f), NewField.RADIO, "Size", "Large")
            Structure.addField(d, 0, NRect(0.1f, 0.55f, 0.4f, 0.58f), NewField.DROPDOWN, "Colour", options = listOf("Red", "Blue"))
            Structure.addField(d, 0, NRect(0.1f, 0.6f, 0.3f, 0.63f), NewField.DATE, "When")
            Structure.addField(d, 0, NRect(0.1f, 0.7f, 0.5f, 0.76f), NewField.SIGNATURE, "Sign")
            // Same name twice: the second gets a number.
            assertEquals("name 2", Structure.addField(d, 0, NRect(0.6f, 0.4f, 0.9f, 0.43f), NewField.TEXT, "name"))
        }
        PDDocument.load(out).use { d ->
            val boxes = Structure.fieldBoxes(d, 0)
            assertEquals(listOf("text", "check", "radio", "radio", "choice", "text", "signature", "text"), boxes.map { it.kind })
            assertEquals(listOf("Agree"), Structure.fieldNames(d).filter { it == "Agree" })
            assertEquals(listOf("Size"), Structure.radioGroups(d))
            assertEquals(0.1f, boxes[0].rect.l, 0.002f)
            // The fill sheet lists a group's choices from the buttons themselves.
            assertEquals(listOf("Small", "Large"), PdfTools.fields(d).first { it.kind == "radio" }.options)
        }
        // Fill, then export
        out = edit(out) { d -> PdfTools.setFields(d, mapOf("Name" to "Shanif", "Agree" to "on", "Size" to "Large", "Colour" to "Blue")) }
        val data = PDDocument.load(out).use { Structure.formData(it) }.associate { it.first to it.second }
        assertEquals("Shanif", data["Name"]); assertEquals("Yes", data["Agree"]); assertEquals("Large", data["Size"]); assertEquals("Blue", data["Colour"])
        // Move, rename, delete
        out = edit(out) { d ->
            Structure.moveField(d, 0, 0, 0.1f, 0f)
            assertEquals("Full name", Structure.renameField(d, 0, 0, "Full name"))
            Structure.deleteField(d, 0, 1)
        }
        PDDocument.load(out).use { d ->
            val boxes = Structure.fieldBoxes(d, 0)
            assertEquals(0.2f, boxes[0].rect.l, 0.003f)
            assertEquals("Full name", boxes[0].name)
            assertFalse(Structure.fieldNames(d).contains("Agree"))
        }
        // Clear answers
        out = edit(out) { Structure.resetForm(it) }
        val cleared = PDDocument.load(out).use { Structure.formData(it) }.associate { it.first to it.second }
        assertEquals("", cleared["Full name"]); assertEquals("", cleared["Size"])
        // The values show on screen through the display copy.
        val filled = edit(out) { d -> PdfTools.setFields(d, mapOf("Full name" to "WWWWWWWW")) }
        val shown = PDDocument.load(filled).use { d -> assertTrue(Display.needsCopy(d)); Display.flatten(d); d.toBytes() }
        assertTrue(text(shown, 0).contains("WWWWWWWW"))
    }

    @Test
    fun displayCopyDrawsAnnotations() {
        // A highlight made by another app (with its own appearance) must show on screen.
        val src = edit(sample()) { d ->
            val h = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
            h.rectangle = PDRectangle(72f, 715f, 200f, 20f)
            h.quadPoints = floatArrayOf(72f, 735f, 272f, 735f, 72f, 715f, 272f, 715f)
            h.color = com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor(floatArrayOf(1f, 0.85f, 0f), com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB.INSTANCE)
            h.contents = "Check this"
            h.constructAppearances(d)
            d.getPage(0).annotations.add(h)
        }
        val shown = PDDocument.load(src).use { d -> Display.flatten(d); d.toBytes() }
        val yellow = count(render(shown, 0)) { r, g, b -> r > 200 && g > 170 && b < 120 }
        assertTrue("yellow pixels: $yellow", yellow > 500)
        val comments = PDDocument.load(src).use { PageOps.fileComments(it) }
        assertEquals(1, comments.size)
        assertTrue(comments[0].third, comments[0].third.contains("Price") && comments[0].third.contains("Check this"))
        val none = edit(src) { PageOps.removeFileComments(it) }
        assertEquals(0, PDDocument.load(none).use { PageOps.fileComments(it) }.size)
    }

    @Test
    fun findAndReplace() {
        val src = sample()
        val hits = PDDocument.load(src).use { Find.search(it, "price", FindOptions()) }
        assertEquals(2, hits.size)
        assertTrue(hits.all { it.page == 0 })
        // The box covers the word, not the whole line.
        val g = PDDocument.load(src).use { it.getPage(0).geometry() }
        val wPt = hits[0].rect.w * g.displayW
        assertTrue("width $wPt", wPt in 20f..40f)
        assertEquals(1, PDDocument.load(src).use { Find.search(it, "Price", FindOptions(matchCase = true, wholeWord = true)) }.size - 1)
        val (n, skipped) = PDDocument.load(src).use { d -> Find.replaceAll(d, "Price", "Cost", FindOptions(matchCase = true)).also { File(ctx.cacheDir, "r.pdf").writeBytes(d.toBytes()) } }
        assertEquals(2, n); assertEquals(0, skipped)
        val t = text(File(ctx.cacheDir, "r.pdf").readBytes(), 0)
        assertTrue(t, t.contains("Cost list. The Cost stays private.") && !t.contains("Price"))
    }

    @Test
    fun cropResizeOrder() {
        var out = edit(sample()) { d -> assertEquals(listOf(0, 1), PageOps.crop(d, listOf(0, 1), NRect(0f, 0f, 0.5f, 0.5f))) }
        PDDocument.load(out).use { d ->
            assertEquals(297.6f, d.getPage(0).cropBox.width, 0.5f)
            assertEquals(842f - 421f, d.getPage(0).cropBox.lowerLeftY, 1f)
            assertEquals(595f, d.getPage(2).cropBox.width, 1f)
        }
        out = edit(out) { d -> assertEquals(listOf(0, 1), PageOps.uncrop(d, listOf(0, 1, 2))) }
        assertEquals(595f, PDDocument.load(out).use { it.getPage(0).cropBox.width }, 1f)
        out = edit(out) { d -> PageOps.resize(d, listOf(0), 612f, 792f) }
        PDDocument.load(out).use { d ->
            assertEquals(612f, d.getPage(0).mediaBox.width, 0.1f)
            assertTrue(PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(d).contains("Section 1"))
        }
        out = edit(out) { d -> PageOps.reorder(d, listOf(2, 1, 0)) }
        assertTrue(text(out, 0).contains("Section 3"))
        val other = sample()
        out = edit(out) { d -> PDDocument.load(other).use { o -> assertEquals(2, PageOps.importAll(d, o, listOf(0, 2))) } }
        assertEquals(5, PDDocument.load(out).use { it.numberOfPages })
        assertTrue(text(out, 4).contains("Section 3"))
        // Objects follow a crop: a point at the page centre lands at the centre-right edge of a left-half crop.
        val g0 = PDDocument.load(sample()).use { it.getPage(0).geometry() }
        val g1 = PDDocument.load(edit(sample()) { PageOps.crop(it, listOf(0), NRect(0f, 0f, 0.5f, 1f)) }).use { it.getPage(0).geometry() }
        val moved = NoteObj(rect = NRect(0.25f, 0.5f, 0.5f, 0.6f), text = "x").mapped { x, y -> val (ux, uy) = g0.toUser(x, y); g1.toDisplay(ux, uy) } as NoteObj
        assertEquals(0.5f, moved.rect.l, 0.01f); assertEquals(1f, moved.rect.r, 0.01f)
    }

    @Test
    fun headerFooterBackgroundWatermark() {
        val out = edit(sample()) { d ->
            assertEquals(3, PageOps.headerFooter(ctx, d, HeaderFooter(listOf("", "", "{file}", "", "Page {page} of {pages}", "{bates}"),
                batesPrefix = "EXO-", file = "test.pdf")))
            PageOps.background(d, listOf(1), 0xFFE03131.toInt())
            PageOps.watermark(ctx, d, listOf(2), Watermark("DRAFT"))
        }
        val t = text(out)
        assertTrue(t, t.contains("Page 1 of 3") && t.contains("Page 3 of 3") && t.contains("EXO-000001") && t.contains("EXO-000003") && t.contains("test.pdf"))
        val wm = text(out, 2)
        val pink = count(render(out, 2)) { r, g, b -> r > 230 && g in 150..225 && b in 150..225 }
        assertTrue("page 3 text [${wm.replace("\n", "|")}] pink $pink", wm.filterNot { it.isWhitespace() }.contains("DRAFT") || pink > 3000)
        val red = count(render(out, 1)) { r, g, b -> r > 200 && g < 80 && b < 80 }
        assertTrue("red $red", red > 100_000)
        // The background goes behind: the text is still drawn on it.
        val bmp = render(out, 1)
        val dark = count(bmp) { r, g, b -> r < 60 && g < 60 && b < 60 }
        val darkish = count(bmp) { r, g, b -> r < 140 && g < 60 && b < 60 }
        val src = PDDocument.load(out).use { d -> TextRuns.readSource(d, 1).take(300) }
        assertTrue("dark $dark darkish $darkish src $src", dark > 200)
    }

    @Test
    fun commentsBakeIntoThePage() {
        val g = PDDocument.load(sample()).use { it.getPage(0).geometry() }
        val out = edit(sample()) { d ->
            Baker(ctx, d).bakePage(d.getPage(0), listOf(
                NoteObj(rect = NRect(0.5f, 0.3f, 0.9f, 0.38f), text = "Boxed remark here", target = 0.3f to 0.2f),
                StampObj(rect = NRect(0.1f, 0.5f, 0.4f, 0.56f), text = "APPROVED", color = 0xFF2F9E44.toInt(), sub = "1 Jan 2027"),
                MarkObj(kind = MarkKind.HIGHLIGHT, lines = listOf(NRect(72f / g.displayW, 0.13f, 0.4f, 0.15f)), color = 0xFFFFD84A.toInt()),
                MarkObj(kind = MarkKind.SQUIGGLY, lines = listOf(NRect(72f / g.displayW, 0.16f, 0.4f, 0.18f)), color = 0xFFE5484D.toInt()),
            ))
        }
        val t = text(out, 0)
        assertTrue(t, t.contains("Boxed remark here") && t.contains("APPROVED") && t.contains("1 Jan 2027"))
        val b = render(out, 0)
        assertTrue(count(b) { r, gg, bb -> gg > 120 && r < 90 && bb < 110 } > 200)   // green stamp
        assertTrue(count(b) { r, gg, bb -> r > 200 && gg < 110 && bb < 110 } > 30)    // red squiggle
    }

    @Test
    fun passwordAndLimits() {
        val limited = PdfTools.protect(sample(), Protection(null, "boss1", Permissions(print = false, edit = false)))
        PDDocument.load(limited).use { d ->
            assertTrue(d.isEncrypted)
            val ap = d.currentAccessPermission
            assertFalse(ap.isOwnerPermission); assertFalse(ap.canPrint()); assertFalse(ap.canModify()); assertTrue(ap.canExtractContent())
            assertEquals(listOf("printing", "editing"), Permissions.of(ap).limits())
        }
        assertFalse(PdfTools.isOwnerPassword(limited, "nope"))
        assertTrue(PdfTools.isOwnerPassword(limited, "boss1"))
        val both = PdfTools.protect(sample(), Protection("open-me", "boss1", Permissions(copy = false)))
        assertTrue(runCatching { PDDocument.load(both).close() }.isFailure)
        PDDocument.load(both, "open-me").use { assertFalse(it.currentAccessPermission.canExtractContent()) }
    }

    @Test
    fun spreadsheetAndCsv() {
        val x = Export.sheet("Answers", listOf(listOf("Field", "Answer"), listOf("Name", "Zoë, \"Z\"")))
        val names = ArrayList<String>()
        var sheet = ""
        ZipInputStream(ByteArrayInputStream(x)).use { z ->
            var e = z.nextEntry
            while (e != null) { names.add(e.name); if (e.name.endsWith("sheet1.xml")) sheet = z.readBytes().decodeToString(); e = z.nextEntry }
        }
        assertTrue(names.containsAll(listOf("[Content_Types].xml", "xl/workbook.xml", "xl/worksheets/sheet1.xml")))
        assertTrue(sheet.contains("Zoë, &quot;Z&quot;") || sheet.contains("Zoë, \"Z\""))
        val csv = Export.csv(listOf(listOf("a", "b,c"), listOf("x\"y", "z"))).decodeToString()
        assertEquals("﻿a,\"b,c\"\r\n\"x\"\"y\",z\r\n", csv)
        assertNotNull(TextRuns)
    }

    @Test
    fun textRecognitionWorksWithoutInternet() {
        val pm = ctx.packageManager
        assertTrue("INTERNET must not be requested", pm.checkPermission(android.Manifest.permission.INTERNET, ctx.packageName) != android.content.pm.PackageManager.PERMISSION_GRANTED)
        val bmp = Bitmap.createBitmap(1400, 400, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 64f }
        c.drawText("Halden warehouse delivery", 60f, 180f, p)
        val lines = kotlinx.coroutines.runBlocking { app.exopdf.pdf.Ocr.recognize(bmp) }
        assertTrue(lines.joinToString { it.text }, lines.any { it.text.contains("warehouse", ignoreCase = true) })
    }
}
