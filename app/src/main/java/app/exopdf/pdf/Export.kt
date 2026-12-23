package app.exopdf.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class OfficeFormat(val label: String, val ext: String, val mime: String) {
    WORD("Word", "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    EXCEL("Excel", "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
}

/** Converts PDFs to Word and Excel files. Scanned pages are read with OCR first. */
object Export {

    /** One line of text on a page, from the PDF or from OCR. */
    private class TLine(
        val text: String, val bounds: NRect, val baseline: Float, val sizePt: Float,
        val font: String, val bold: Boolean, val italic: Boolean, val color: Int,
        /** Pieces of the line separated by wide gaps: table cells. */
        val cells: List<Pair<String, NRect>>,
    )

    private class TPara(val lines: List<TLine>) {
        val first get() = lines.first()
        val bounds get() = NRect(lines.minOf { it.bounds.l }, lines.minOf { it.bounds.t }, lines.maxOf { it.bounds.r }, lines.maxOf { it.bounds.b })
        val text: String get() {
            val sb = StringBuilder()
            lines.forEachIndexed { i, l ->
                val t = l.text.trim()
                if (i > 0) { if (sb.endsWith("-") && t.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1) else sb.append(' ') }
                sb.append(t)
            }
            return sb.toString()
        }
    }

    private class PageContent(val geom: PageGeometry, val lines: List<TLine>, val paras: List<TPara>, val picture: ByteArray?, val pictureAspect: Float)

    // ------------------------------------------------------------------ reading pages

    suspend fun build(ctx: Context, pdf: ByteArray, format: OfficeFormat, progress: (String) -> Unit = {}): ByteArray = withContext(Dispatchers.IO) {
        val tmp = File(ctx.cacheDir, "export-${System.nanoTime()}.pdf").apply { writeBytes(pdf) }
        try {
            val pages = ArrayList<PageContent>()
            PDDocument.load(tmp).use { doc ->
                val renderer = runCatching { PdfRenderer(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)) }.getOrNull()
                try {
                    val n = doc.numberOfPages
                    for (i in 0 until n) {
                        progress("Reading page ${i + 1} of $n")
                        pages.add(readPage(doc, renderer, i, format))
                    }
                } finally {
                    runCatching { renderer?.close() }
                }
            }
            progress("Writing ${format.label} file")
            when (format) {
                OfficeFormat.WORD -> docx(pages)
                OfficeFormat.EXCEL -> xlsx(pages)
            }
        } finally {
            tmp.delete()
        }
    }

    private suspend fun readPage(doc: PDDocument, renderer: PdfRenderer?, i: Int, format: OfficeFormat): PageContent {
        val geom = doc.getPage(i).geometry()
        val blocks = runCatching { TextRuns.blocks(TextRuns.extract(doc, i, geom), geom.displayW) }.getOrDefault(emptyList())
        if (blocks.isNotEmpty()) {
            val lines = blocks.map { lineOf(it, geom) }.sortedWith(compareBy({ it.baseline }, { it.bounds.l }))
            return PageContent(geom, lines, paragraphs(lines, geom), null, 0f)
        }
        // No text at all: a scan or photo. Read it with OCR.
        val bmp = renderer?.let { render(it, i, geom, 2400) } ?: return PageContent(geom, emptyList(), emptyList(), null, 0f)
        try {
            val ocr = runCatching { Ocr.recognize(bmp) }.getOrDefault(emptyList())
            val lines = ocr.map { o ->
                val size = (o.bounds.h * geom.displayH / 1.18f).coerceIn(4f, 200f)
                TLine(o.text, o.bounds, o.bounds.b, size, "Calibri", false, false, o.ink, listOf(o.text to o.bounds))
            }.sortedWith(compareBy({ it.baseline }, { it.bounds.l }))
            val picture = if (lines.isEmpty() && format == OfficeFormat.WORD) {
                val out = ByteArrayOutputStream()
                val small = Bitmap.createScaledBitmap(bmp, min(bmp.width, 1600), (min(bmp.width, 1600) * bmp.height / bmp.width.toFloat()).roundToInt().coerceAtLeast(1), true)
                small.compress(Bitmap.CompressFormat.JPEG, 85, out)
                if (small !== bmp) small.recycle()
                out.toByteArray()
            } else null
            return PageContent(geom, lines, paragraphs(lines, geom), picture, bmp.height / bmp.width.toFloat())
        } finally {
            bmp.recycle()
        }
    }

    private fun render(r: PdfRenderer, i: Int, g: PageGeometry, maxW: Int): Bitmap? = runCatching {
        val w = min(maxW, (g.displayW * 4f).roundToInt()).coerceAtLeast(400)
        val h = (w * g.displayH / g.displayW).roundToInt().coerceIn(16, 6000)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        r.openPage(i).use { it.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT) }
        b
    }.getOrNull()

    private fun lineOf(b: TextBlock, g: PageGeometry): TLine {
        val raw = b.fontName
        val lower = raw.lowercase()
        val bold = listOf("bold", "black", "heavy", "semibold", "demi").any { it in lower }
        val italic = "italic" in lower || "oblique" in lower
        // Split into cells where glyphs are far apart.
        val cells = ArrayList<Pair<String, NRect>>()
        val sb = StringBuilder()
        var cl = Float.NaN; var ct = 0f; var cr = 0f; var cb = 0f
        var prevR = Float.NaN
        val gapLimit = b.effSize * 1.1f / g.displayW
        fun flush() {
            if (sb.isNotBlank()) cells.add(sb.toString().trim() to NRect(cl, ct, cr, cb))
            sb.setLength(0); cl = Float.NaN
        }
        for (run in b.runs) {
            val chars = run.text.codePoints().toArray().map { String(Character.toChars(it)) }
            val aligned = chars.size == run.glyphs.size
            if (!aligned) {
                if (!prevR.isNaN() && run.bounds.l - prevR > gapLimit) flush()
                if (cl.isNaN()) { cl = run.bounds.l; ct = run.bounds.t; cb = run.bounds.b }
                sb.append(run.text); cr = run.bounds.r; prevR = run.bounds.r
                continue
            }
            chars.forEachIndexed { k, ch ->
                val gl = run.glyphs[k]
                if (!prevR.isNaN() && gl.l - prevR > gapLimit) flush() else if (!prevR.isNaN() && gl.l - prevR > b.effSize * 0.2f / g.displayW && sb.isNotEmpty() && sb.last() != ' ' && ch != " ") sb.append(' ')
                if (cl.isNaN()) { cl = gl.l; ct = gl.t; cb = gl.b }
                sb.append(ch); cr = max(cr, gl.r); ct = min(ct, gl.t); cb = max(cb, gl.b)
                if (ch != " ") prevR = gl.r
            }
        }
        flush()
        return TLine(b.text, b.bounds, b.first.baseline, b.effSize, familyOf(raw), bold, italic, b.first.colorArgb,
            cells.ifEmpty { listOf(b.text to b.bounds) })
    }

    private fun familyOf(raw: String): String {
        val n = raw.substringAfter('+')
        val l = n.lowercase()
        return when {
            "times" in l -> "Times New Roman"
            "arial" in l || "helvetica" in l -> "Arial"
            "courier" in l -> "Courier New"
            "georgia" in l -> "Georgia"
            "calibri" in l -> "Calibri"
            "cambria" in l -> "Cambria"
            "verdana" in l -> "Verdana"
            "roboto" in l -> "Roboto"
            else -> n.substringBefore('-').substringBefore(',').replace(Regex("(PSMT|MT|PS)$"), "").ifBlank { "Calibri" }
        }
    }

    /** Groups lines into paragraphs: same size, regular spacing, aligned left edges. */
    private fun paragraphs(lines: List<TLine>, g: PageGeometry): List<TPara> {
        val out = ArrayList<TPara>()
        var cur = ArrayList<TLine>()
        for (l in lines) {
            val prev = cur.lastOrNull()
            val joins = prev != null && run {
                val gapPt = (l.baseline - prev.baseline) * g.displayH
                val sameSize = abs(prev.sizePt - l.sizePt) < 0.6f && prev.bold == l.bold
                val spacing = gapPt > l.sizePt * 0.8f && gapPt < l.sizePt * 1.9f
                val left = abs(l.bounds.l - cur.last().bounds.l) * g.displayW < l.sizePt * 0.8f ||
                    (cur.size == 1 && (prev.bounds.l - l.bounds.l) * g.displayW in 0f..(l.sizePt * 4f))
                val regular = cur.size < 2 || abs(gapPt - (cur[1].baseline - cur[0].baseline) * g.displayH) < l.sizePt * 0.3f
                sameSize && spacing && left && regular && l.cells.size == 1 && prev.cells.size == 1
            }
            if (!joins && cur.isNotEmpty()) { out.add(TPara(cur)); cur = ArrayList() }
            cur.add(l)
        }
        if (cur.isNotEmpty()) out.add(TPara(cur))
        return out
    }

    // ------------------------------------------------------------------ Word

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) when {
            c == '&' -> sb.append("&amp;")
            c == '<' -> sb.append("&lt;")
            c == '>' -> sb.append("&gt;")
            c == '"' -> sb.append("&quot;")
            c == '\t' || c == '\n' -> sb.append(' ')
            c < ' ' || c == '￾' || c == '￿' || c == '�' -> Unit
            else -> sb.append(c)
        }
        return sb.toString()
    }

    private fun hex(c: Int) = String.format("%06X", c and 0xFFFFFF)

    private fun docx(pages: List<PageContent>): ByteArray {
        val first = pages.firstOrNull()?.geom ?: PageGeometry(0f, 0f, 595f, 842f, 0)
        val allLefts = pages.flatMap { p -> p.paras.map { it.bounds.l * p.geom.displayW } }
        val marginPt = (allLefts.minOrNull() ?: 72f).coerceIn(18f, 108f)
        val body = StringBuilder()
        val media = ArrayList<ByteArray>()
        pages.forEachIndexed { pi, page ->
            val g = page.geom
            val usableW = g.displayW - 2 * marginPt
            var prevBottom = marginPt / g.displayH
            var firstOnPage = true
            fun pPrStart(): String = if (pi > 0 && firstOnPage) "<w:pageBreakBefore/>" else ""
            if (page.picture != null) {
                media.add(page.picture)
                val id = media.size
                val cx = (usableW * 12700).toLong()
                val cy = (usableW * page.pictureAspect * 12700).toLong()
                body.append("<w:p><w:pPr>${pPrStart()}</w:pPr><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$id\" name=\"Page $id\"/>")
                body.append("<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                body.append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"page$id.jpeg\"/><pic:cNvPicPr/></pic:nvPicPr>")
                body.append("<pic:blipFill><a:blip r:embed=\"rImg$id\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                body.append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>")
                body.append("</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")
                firstOnPage = false
            }
            if (page.paras.isEmpty() && page.picture == null) {
                body.append("<w:p><w:pPr>${pPrStart()}</w:pPr></w:p>")
                firstOnPage = false
            }
            for (para in page.paras) {
                val b = para.bounds
                val f = para.first
                val leftPt = b.l * g.displayW
                val beforePt = ((b.t - prevBottom) * g.displayH).coerceIn(0f, 200f)
                prevBottom = b.b
                val centered = abs(b.cx - 0.5f) < 0.03f && b.l > 0.12f
                val right = !centered && b.r > 0.82f && b.l > 0.5f
                val indent = if (centered || right) 0 else ((leftPt - marginPt) * 20).roundToInt().coerceAtLeast(0)
                val firstLine = if (para.lines.size > 1) ((para.lines[0].bounds.l - para.lines[1].bounds.l) * g.displayW * 20).roundToInt() else 0
                val linePt = if (para.lines.size > 1) (para.lines[1].baseline - para.lines[0].baseline) * g.displayH else f.sizePt * 1.2f
                body.append("<w:p><w:pPr>").append(pPrStart())
                body.append("<w:spacing w:before=\"${(beforePt * 20).roundToInt()}\" w:after=\"0\" w:line=\"${(linePt * 20).roundToInt().coerceAtLeast(120)}\" w:lineRule=\"atLeast\"/>")
                if (indent > 0 || firstLine != 0) {
                    body.append("<w:ind w:left=\"$indent\"")
                    if (firstLine > 0) body.append(" w:firstLine=\"$firstLine\"") else if (firstLine < 0) body.append(" w:hanging=\"${-firstLine}\"")
                    body.append("/>")
                }
                if (centered) body.append("<w:jc w:val=\"center\"/>") else if (right) body.append("<w:jc w:val=\"right\"/>")
                body.append("</w:pPr>")
                // A row of table cells becomes tab-separated text.
                val text = if (f.cells.size > 1 && para.lines.size == 1) f.cells.joinToString("\t") { it.first } else para.text
                body.append("<w:r><w:rPr><w:rFonts w:ascii=\"${esc(f.font)}\" w:hAnsi=\"${esc(f.font)}\" w:cs=\"${esc(f.font)}\"/>")
                if (f.bold) body.append("<w:b/>")
                if (f.italic) body.append("<w:i/>")
                if ((f.color and 0xFFFFFF) != 0) body.append("<w:color w:val=\"${hex(f.color)}\"/>")
                val hp = (f.sizePt * 2).roundToInt().coerceIn(2, 3276)
                body.append("<w:sz w:val=\"$hp\"/><w:szCs w:val=\"$hp\"/></w:rPr>")
                text.split('\t').forEachIndexed { k, piece ->
                    if (k > 0) body.append("<w:tab/>")
                    body.append("<w:t xml:space=\"preserve\">").append(esc(piece)).append("</w:t>")
                }
                body.append("</w:r></w:p>")
                firstOnPage = false
            }
        }
        val wTw = (first.displayW * 20).roundToInt()
        val hTw = (first.displayH * 20).roundToInt()
        val mTw = (marginPt * 20).roundToInt()
        val orient = if (first.displayW > first.displayH) " w:orient=\"landscape\"" else ""
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"><w:body>$body<w:sectPr><w:pgSz w:w="$wTw" w:h="$hTw"$orient/><w:pgMar w:top="$mTw" w:right="$mTw" w:bottom="$mTw" w:left="$mTw" w:header="0" w:footer="0" w:gutter="0"/></w:sectPr></w:body></w:document>"""
        val rels = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        media.indices.forEach { rels.append("""<Relationship Id="rImg${it + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="media/page${it + 1}.jpeg"/>""") }
        rels.append("</Relationships>")
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/><w:sz w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="0" w:line="240" w:lineRule="auto"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style></w:styles>"""
        return zip(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpeg" ContentType="image/jpeg"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""".toByteArray(),
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""".toByteArray(),
            "word/document.xml" to document.toByteArray(),
            "word/styles.xml" to styles.toByteArray(),
            "word/_rels/document.xml.rels" to rels.toString().toByteArray(),
            *media.mapIndexed { i, m -> "word/media/page${i + 1}.jpeg" to m }.toTypedArray(),
        )
    }

    // ------------------------------------------------------------------ Excel

    private val NUMBER = Regex("""^[-+(]?[$€£¥]?\s?\d{1,3}(,\d{3})*(\.\d+)?\)?$|^[-+(]?[$€£¥]?\s?\d+(\.\d+)?\)?$""")

    private fun numeric(s: String): Double? {
        val t = s.trim()
        if (!NUMBER.matches(t)) return null
        val neg = t.startsWith("-") || (t.startsWith("(") && t.endsWith(")"))
        val v = t.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: return null
        return if (neg) -v else v
    }

    private fun colName(i: Int): String {
        var n = i + 1
        val sb = StringBuilder()
        while (n > 0) { val r = (n - 1) % 26; sb.insert(0, ('A' + r)); n = (n - 1) / 26 }
        return sb.toString()
    }

    /**
     * Column bands for a page's table: the x-ranges of cells in rows that have two or more cells, merged where
     * they overlap. Right-aligned numbers end in the same place, so their ranges overlap and form one column.
     */
    internal fun columnBands(rows: List<List<Pair<Float, Float>>>): List<Pair<Float, Float>> {
        val spans = rows.filter { it.size >= 2 }.flatten().sortedBy { it.first }
        if (spans.isEmpty()) return listOf(0f to 1f)
        val bands = ArrayList<Pair<Float, Float>>()
        val tol = 0.004f
        for ((l, r) in spans) {
            val last = bands.lastOrNull()
            if (last != null && l <= last.second + tol) bands[bands.size - 1] = last.first to max(last.second, r)
            else bands.add(l to r)
        }
        return bands
    }

    /** The band a cell overlaps most; with no overlap, the nearest one. */
    internal fun columnOf(bands: List<Pair<Float, Float>>, cell: Pair<Float, Float>): Int {
        var best = 0; var bestOverlap = -1f
        bands.forEachIndexed { i, (l, r) ->
            val o = min(r, cell.second) - max(l, cell.first)
            if (o > bestOverlap) { bestOverlap = o; best = i }
        }
        if (bestOverlap > 0f) return best
        val c = (cell.first + cell.second) / 2
        return bands.indices.minByOrNull { abs((bands[it].first + bands[it].second) / 2 - c) } ?: 0
    }

    /** Excel's built-in number format that matches how the number was written: 0, 2 (0.00), 3 (#,##0), 4 (#,##0.00). */
    internal fun numberFormat(text: String): Int {
        val t = text.trim()
        val decimals = t.substringAfter('.', "").count { it.isDigit() }
        val thousands = ',' in t
        return when {
            thousands && decimals == 2 -> 4
            thousands && decimals == 0 -> 3
            !thousands && decimals == 2 -> 2
            else -> 0
        }
    }

    private fun xlsx(pages: List<PageContent>): ByteArray {
        val sheets = ArrayList<String>()
        for (page in pages) {
            val g = page.geom
            val cells = page.lines.flatMap { l -> l.cells.map { (t, r) -> Triple(t, r, l) } }
            // Rows: cells whose baselines are close.
            val rows = ArrayList<MutableList<Triple<String, NRect, TLine>>>()
            for (c in cells.sortedBy { it.third.baseline }) {
                val row = rows.lastOrNull()
                if (row != null && abs(row.first().third.baseline - c.third.baseline) * g.displayH < max(3f, c.third.sizePt * 0.5f)) row.add(c)
                else rows.add(mutableListOf(c))
            }
            // Columns: bands from the table rows, so right-aligned amounts stay in one column.
            val bands = columnBands(rows.map { row -> row.map { it.second.l to it.second.r } })
            fun colOf(row: List<Triple<String, NRect, TLine>>, c: Triple<String, NRect, TLine>): Int =
                if (row.size == 1) 0 else columnOf(bands, c.second.l to c.second.r)
            val cols = bands
            val widths = IntArray(max(1, cols.size)) { 8 }
            val xml = StringBuilder()
            rows.forEachIndexed { ri, row ->
                val byCol = sortedMapOf<Int, MutableList<Triple<String, NRect, TLine>>>()
                row.sortedBy { it.second.l }.forEach { byCol.getOrPut(colOf(row, it)) { mutableListOf() }.add(it) }
                xml.append("<row r=\"${ri + 1}\">")
                for ((ci, list) in byCol) {
                    val text = list.joinToString(" ") { it.first }.trim()
                    if (text.isEmpty()) continue
                    if (row.size > 1) widths[ci] = max(widths[ci], min(60, text.length + 2))
                    val ref = colName(ci) + (ri + 1)
                    val bold = list.first().third.bold
                    val num = numeric(text)
                    val fmt = if (num != null) numberFormat(text) else 0
                    val xf = when (fmt) { 2 -> 2; 3 -> 3; 4 -> 4; else -> 0 }.let { if (bold) (if (it == 0) 1 else it + 3) else it }
                    val style = if (xf != 0) " s=\"$xf\"" else ""
                    if (num != null) xml.append("<c r=\"$ref\"$style><v>${if (num == Math.floor(num) && abs(num) < 1e15) num.toLong().toString() else num.toString()}</v></c>")
                    else xml.append("<c r=\"$ref\" t=\"inlineStr\"$style><is><t xml:space=\"preserve\">${esc(text)}</t></is></c>")
                }
                xml.append("</row>")
            }
            val colsXml = widths.mapIndexed { i, w -> "<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"$w\" customWidth=\"1\"/>" }.joinToString("")
            sheets.add("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols>$colsXml</cols><sheetData>$xml</sheetData></worksheet>""")
        }
        if (sheets.isEmpty()) sheets.add("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData/></worksheet>""")
        val wb = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>""")
        val wbRels = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        val types = StringBuilder("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""")
        sheets.indices.forEach { i ->
            wb.append("<sheet name=\"Page ${i + 1}\" sheetId=\"${i + 1}\" r:id=\"rS${i + 1}\"/>")
            wbRels.append("""<Relationship Id="rS${i + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${i + 1}.xml"/>""")
            types.append("""<Override PartName="/xl/worksheets/sheet${i + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
        }
        wb.append("</sheets></workbook>"); wbRels.append("</Relationships>"); types.append("</Types>")
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="8"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/><xf numFmtId="2" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="3" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="2" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/><xf numFmtId="3" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/><xf numFmtId="4" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1" applyNumberFormat="1"/></cellXfs></styleSheet>"""
        return zip(
            "[Content_Types].xml" to types.toString().toByteArray(),
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""".toByteArray(),
            "xl/workbook.xml" to wb.toString().toByteArray(),
            "xl/_rels/workbook.xml.rels" to wbRels.toString().toByteArray(),
            "xl/styles.xml" to styles.toByteArray(),
            *sheets.mapIndexed { i, x -> "xl/worksheets/sheet${i + 1}.xml" to x.toByteArray() }.toTypedArray(),
        )
    }

    /** A one-sheet workbook; the first row is the header (bold). */
    fun sheet(name: String, rows: List<List<String>>): ByteArray {
        val widths = IntArray(rows.maxOfOrNull { it.size } ?: 1) { 8 }
        val xml = StringBuilder()
        rows.forEachIndexed { ri, row ->
            xml.append("<row r=\"${ri + 1}\">")
            row.forEachIndexed { ci, v ->
                widths[ci] = max(widths[ci], min(60, v.length + 2))
                val style = if (ri == 0) " s=\"1\"" else ""
                xml.append("<c r=\"${colName(ci)}${ri + 1}\" t=\"inlineStr\"$style><is><t xml:space=\"preserve\">${esc(v)}</t></is></c>")
            }
            xml.append("</row>")
        }
        val cols = widths.mapIndexed { i, w -> "<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"$w\" customWidth=\"1\"/>" }.joinToString("")
        val ws = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols>$cols</cols><sheetData>$xml</sheetData></worksheet>"""
        val styles = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs></styleSheet>"""
        return zip(
            "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/></Types>""".toByteArray(),
            "_rels/.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""".toByteArray(),
            "xl/workbook.xml" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="${esc(name.take(31))}" sheetId="1" r:id="rS1"/></sheets></workbook>""".toByteArray(),
            "xl/_rels/workbook.xml.rels" to """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/><Relationship Id="rS1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""".toByteArray(),
            "xl/styles.xml" to styles.toByteArray(),
            "xl/worksheets/sheet1.xml" to ws.toByteArray(),
        )
    }

    /** CSV with a byte order mark so spreadsheet apps read accents correctly. */
    fun csv(rows: List<List<String>>): ByteArray {
        val sb = StringBuilder("\uFEFF")
        for (r in rows) sb.append(r.joinToString(",") { v -> if (v.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + v.replace("\"", "\"\"") + "\"" else v }).append("\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
