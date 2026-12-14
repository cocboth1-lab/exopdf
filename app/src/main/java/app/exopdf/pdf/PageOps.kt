package app.exopdf.pdf

import android.content.Context
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Header and footer text. [slots] are header left, centre, right, then footer left, centre, right.
 * Tokens: {page} {pages} {date} {file} {bates}.
 */
data class HeaderFooter(
    val slots: List<String>,
    val size: Float = 10f,
    val color: Int = 0xFF23262E.toInt(),
    val margin: Float = 28f,
    val first: Int = 0,
    val last: Int = -1,
    val pageStart: Int = 1,
    val batesPrefix: String = "",
    val batesSuffix: String = "",
    val batesStart: Int = 1,
    val batesDigits: Int = 6,
    val file: String = "",
)

data class Watermark(val text: String, val size: Float = 64f, val color: Int = 0xFFE5484D.toInt(), val opacity: Float = 0.18f, val diagonal: Boolean = true)

/** Page sizes offered by Resize, in points (portrait). */
enum class PaperSize(val label: String, val w: Float, val h: Float) {
    A4("A4", 595.28f, 841.89f), LETTER("Letter", 612f, 792f), LEGAL("Legal", 612f, 1008f), A3("A3", 841.89f, 1190.55f), A5("A5", 419.53f, 595.28f)
}

object PageOps {

    // ------------------------------------------------------------------ crop and resize

    /**
     * Crops [pages] to [area], given as a fraction of the page as shown, so pages of other sizes crop proportionally.
     * Returns the pages that were cropped (a crop smaller than 18 pt is skipped).
     */
    fun crop(doc: PDDocument, pages: Collection<Int>, area: NRect): List<Int> {
        val a = NRect(area.l.coerceIn(0f, 1f), area.t.coerceIn(0f, 1f), area.r.coerceIn(0f, 1f), area.b.coerceIn(0f, 1f))
        val done = ArrayList<Int>()
        for (i in pages.distinct()) {
            val page = doc.getPage(i)
            val g = page.geometry()
            if (a.w * g.displayW < 18f || a.h * g.displayH < 18f) continue
            page.cropBox = Structure.userRect(g, a)
            done.add(i)
        }
        return done
    }

    /** Shows whole pages again: the crop box goes back to the paper size. */
    fun uncrop(doc: PDDocument, pages: Collection<Int>): List<Int> = pages.distinct().filter { i ->
        val p = doc.getPage(i)
        val m = p.mediaBox
        val c = p.cropBox
        val changed = c.lowerLeftX != m.lowerLeftX || c.lowerLeftY != m.lowerLeftY || c.width != m.width || c.height != m.height
        if (changed) p.cosObject.removeItem(COSName.CROP_BOX)
        changed
    }

    /** Scales each page's content to fit [wPt] x [hPt] (as shown), centred, and sets the paper to that size. */
    fun resize(doc: PDDocument, pages: Collection<Int>, wPt: Float, hPt: Float) {
        for (i in pages.distinct()) {
            val page = doc.getPage(i)
            val g = page.geometry()
            val (nw, nh) = if (g.rotation % 180 == 0) wPt to hPt else hPt to wPt
            val k = min(nw / g.w, nh / g.h)
            val tx = -g.x0 * k + (nw - g.w * k) / 2f
            val ty = -g.y0 * k + (nh - g.h * k) / 2f
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.PREPEND, true).use { cs ->
                cs.saveGraphicsState()
                cs.transform(Matrix(k, 0f, 0f, k, tx, ty))
                cs.addRect(g.x0, g.y0, g.w, g.h)
                cs.clip()
            }
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true).use { it.restoreGraphicsState() }
            for (a in runCatching { page.annotations }.getOrDefault(emptyList())) {
                val r = a.rectangle ?: continue
                a.rectangle = PDRectangle(r.lowerLeftX * k + tx, r.lowerLeftY * k + ty, r.width * k, r.height * k)
            }
            val box = PDRectangle(0f, 0f, nw, nh)
            page.mediaBox = box
            page.cropBox = box
            page.bleedBox = null; page.trimBox = null; page.artBox = null
        }
    }

    // ------------------------------------------------------------------ order

    /** Puts the pages in [order] (old indices). Every page must appear once. */
    fun reorder(doc: PDDocument, order: List<Int>) {
        val pages = (0 until doc.numberOfPages).map { doc.getPage(it) }
        require(order.sorted() == pages.indices.toList()) { "Every page must appear once" }
        for (p in pages) doc.pages.remove(p)
        for (i in order) doc.pages.add(pages[i])
    }

    /** Appends every page of [src] (or only [srcPages], 0-based) and returns how many were added. */
    fun importAll(doc: PDDocument, src: PDDocument, srcPages: List<Int>? = null): Int {
        val idx = srcPages?.filter { it in 0 until src.numberOfPages } ?: (0 until src.numberOfPages).toList()
        require(idx.isNotEmpty()) { "Those page numbers aren't in the other file" }
        for (i in idx) doc.importPage(src.getPage(i))
        return idx.size
    }

    // ------------------------------------------------------------------ margin text, background, watermark

    private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    private fun width(font: PDFont, s: String, size: Float) = runCatching { font.getStringWidth(s) / 1000f * size }.getOrDefault(s.length * size * 0.5f)

    private fun safe(font: PDFont, s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val ch = String(Character.toChars(cp))
            sb.append(if (runCatching { font.encode(ch) }.isSuccess) ch else "?")
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    /** Opens an over-the-page stream whose origin is the bottom-left of the page as shown, in points. */
    private fun shown(doc: PDDocument, page: PDPage, mode: PDPageContentStream.AppendMode = PDPageContentStream.AppendMode.APPEND, body: (PDPageContentStream, PageGeometry) -> Unit) {
        val g = page.geometry()
        val m = g.displayToUserMatrix()
        PDPageContentStream(doc, page, mode, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
            body(cs, g)
            cs.restoreGraphicsState()
        }
    }

    fun headerFooter(ctx: Context, doc: PDDocument, spec: HeaderFooter): Int {
        val n = doc.numberOfPages
        val first = spec.first.coerceIn(0, n - 1)
        val last = (if (spec.last < 0) n - 1 else spec.last).coerceIn(first, n - 1)
        val total = last - first + spec.pageStart
        val date = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date())
        val font = ExoFonts.pdfFont(ctx, doc, FontKind.SANS)
        val c = rgb(spec.color)
        var done = 0
        for (i in first..last) {
            val num = i - first + spec.pageStart
            val bates = spec.batesPrefix + (spec.batesStart + i - first).toString().padStart(spec.batesDigits.coerceIn(1, 12), '0') + spec.batesSuffix
            shown(doc, doc.getPage(i)) { cs, g ->
                for (slot in 0 until 6) {
                    val raw = spec.slots.getOrNull(slot).orEmpty()
                    if (raw.isBlank()) continue
                    val text = safe(font, raw.replace("{page}", "$num").replace("{pages}", "$total").replace("{date}", date)
                        .replace("{file}", spec.file).replace("{bates}", bates))
                    val tw = width(font, text, spec.size)
                    val x = when (slot % 3) { 0 -> spec.margin; 1 -> (g.displayW - tw) / 2f; else -> g.displayW - spec.margin - tw }
                    val y = if (slot < 3) g.displayH - spec.margin - spec.size * 0.8f else spec.margin
                    cs.beginText()
                    cs.setNonStrokingColor(c[0], c[1], c[2])
                    cs.setFont(font, spec.size)
                    cs.newLineAtOffset(x, y)
                    cs.showText(text)
                    cs.endText()
                }
            }
            done++
        }
        return done
    }

    /** Fills behind the page content with [argb] (its alpha is used). */
    fun background(doc: PDDocument, pages: Collection<Int>, argb: Int): Int {
        val a = ((argb ushr 24) and 0xFF) / 255f
        val c = rgb(argb)
        for (i in pages.distinct()) shown(doc, doc.getPage(i), PDPageContentStream.AppendMode.PREPEND) { cs, g ->
            if (a < 0.999f) cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = a })
            cs.setNonStrokingColor(c[0], c[1], c[2])
            cs.addRect(0f, 0f, g.displayW, g.displayH)
            cs.fill()
        }
        return pages.distinct().size
    }

    fun watermark(ctx: Context, doc: PDDocument, pages: Collection<Int>, w: Watermark): Int {
        val font = ExoFonts.pdfFont(ctx, doc, FontKind.EXO)
        val text = safe(font, w.text)
        val c = rgb(w.color)
        for (i in pages.distinct()) shown(doc, doc.getPage(i)) { cs, g ->
            cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = w.opacity })
            val ang = if (w.diagonal) kotlin.math.atan2(g.displayH, g.displayW) else 0f
            // Shrink to fit along the line it is set on.
            val room = if (w.diagonal) kotlin.math.hypot(g.displayW, g.displayH) * 0.8f else g.displayW * 0.85f
            val size = min(w.size, room / (width(font, text, 1f).coerceAtLeast(0.01f)))
            val tw = width(font, text, size)
            cs.beginText()
            cs.setNonStrokingColor(c[0], c[1], c[2])
            cs.setFont(font, size)
            val cx = g.displayW / 2f; val cy = g.displayH / 2f
            val ca = cos(ang); val sa = sin(ang)
            val ox = -tw / 2f; val oy = -size * 0.35f
            cs.setTextMatrix(Matrix(ca, sa, -sa, ca, cx + ox * ca - oy * sa, cy + ox * sa + oy * ca))
            cs.showText(text)
            cs.endText()
        }
        return pages.distinct().size
    }

    // ------------------------------------------------------------------ comments in the file

    private val NOT_COMMENTS = setOf("Link", "Widget", "Popup")

    /** Comments already in the file (not ones added in this session): page, kind, text. */
    fun fileComments(doc: PDDocument): List<Triple<Int, String, String>> {
        val out = ArrayList<Triple<Int, String, String>>()
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            val annots = runCatching { page.annotations }.getOrDefault(emptyList()).filter { it.subtype !in NOT_COMMENTS }
            if (annots.isEmpty()) continue
            val g = page.geometry()
            val blocks by lazy { runCatching { TextRuns.blocks(TextRuns.extract(doc, i, g), g.displayW) }.getOrDefault(emptyList()) }
            for (a in annots) {
                var text = a.contents.orEmpty().trim()
                if (a.subtype in setOf("Highlight", "Underline", "StrikeOut", "Squiggly")) {
                    val r = a.rectangle?.let { Structure.displayRect(g, it) }
                    val marked = r?.let { Find.textIn(blocks, it, g.displayW) }.orEmpty()
                    if (marked.isNotBlank()) text = if (text.isEmpty()) "\"$marked\"" else "\"$marked\": $text"
                }
                out.add(Triple(i, friendly(a.subtype), text))
            }
        }
        return out
    }

    private fun friendly(subtype: String?) = when (subtype) {
        "Text" -> "Note"; "FreeText" -> "Text box"; "StrikeOut" -> "Strikethrough"; "Square" -> "Rectangle"; "Circle" -> "Ellipse"
        "Ink" -> "Drawing"; "PolyLine" -> "Lines"; "Polygon" -> "Shape"; "Stamp" -> "Stamp"; "FileAttachment" -> "Attachment"; "Caret" -> "Insert mark"
        null -> "Comment"; else -> subtype
    }

    /** Removes every comment-type annotation from the file. Links and form fields stay. */
    fun removeFileComments(doc: PDDocument): Int {
        var n = 0
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            val arr = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: continue
            for (k in arr.size() - 1 downTo 0) {
                val d = arr.getObject(k) as? COSDictionary ?: continue
                if (d.getNameAsString(COSName.SUBTYPE) in setOf("Link", "Widget")) continue
                arr.remove(k); n++
            }
        }
        return n
    }
}
