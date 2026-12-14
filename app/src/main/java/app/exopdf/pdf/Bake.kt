package app.exopdf.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import java.io.File
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

fun PDPage.geometry(): PageGeometry {
    val box = cropBox
    return PageGeometry(box.lowerLeftX, box.lowerLeftY, box.width, box.height, ((rotation % 360) + 360) % 360)
}

/** Writes user objects into page content streams. */
class Baker(private val ctx: Context, private val doc: PDDocument) {
    private val fonts = HashMap<FontKind, PDFont>()

    private fun font(kind: FontKind) = fonts.getOrPut(kind) { ExoFonts.pdfFont(ctx, doc, kind) }

    /**
     * Bakes [overlays] (keyed by page id, in the order of [pageIds]) into [doc].
     * Redactions remove the text, image pixels and annotations under each box. A page is
     * only flattened to an image if some text there could not be removed any other way.
     */
    fun bakeAll(pageIds: List<Long>, overlays: Map<Long, List<PageObject>>, workDir: File, ocr: Map<Long, List<OcrLine>> = emptyMap()) {
        val redactPages = ArrayList<Pair<Int, List<NRect>>>()
        pageIds.forEachIndexed { i, id ->
            val lines = ocr[id].orEmpty().filter { !it.fromLayer }
            if (lines.isNotEmpty()) bakeTextLayer(doc.getPage(i), lines)
            val objs = overlays[id].orEmpty().filter { it.visible }
            if (objs.isEmpty()) return@forEachIndexed
            val drawable = objs.filter { it !is RedactObj }
            if (drawable.isNotEmpty()) bakePage(doc.getPage(i), drawable)
            val reds = objs.filterIsInstance<RedactObj>().map { it.rect }
            if (reds.isNotEmpty()) redactPages.add(i to reds)
        }
        val stubborn = redactPages.filter { (i, rects) -> !Redactor.redactPage(doc, i, rects) }
        if (stubborn.isNotEmpty()) flattenRedactions(stubborn, workDir)
    }

    fun bakePage(page: PDPage, objs: List<PageObject>) {
        val g = page.geometry()
        val m = g.displayToUserMatrix()
        val wd = g.displayW
        val hd = g.displayH
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
            for (o in objs) {
                cs.saveGraphicsState()
                when (o) {
                    is TextObj -> drawText(cs, o, wd, hd)
                    is InkObj -> drawInk(cs, o, wd, hd)
                    is ShapeObj -> drawShape(cs, o, wd, hd)
                    is ImageObj -> drawImage(cs, o, wd, hd)
                    is RedactObj -> Unit
                    is NoteObj, is StampObj, is MarkObj -> drawPrims(cs, Prims.of(ctx, o, wd, hd), hd)
                }
                cs.restoreGraphicsState()
            }
            cs.restoreGraphicsState()
        }
    }

    /**
     * Writes recognized lines as invisible text over the page image, so the saved file can be
     * searched, selected and copied in any reader, and reopened here as editable lines.
     */
    fun bakeTextLayer(page: PDPage, lines: List<OcrLine>) {
        val g = page.geometry()
        val m = g.displayToUserMatrix()
        val wd = g.displayW
        val hd = g.displayH
        val f = font(FontKind.SANS)
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
            for (l in lines) {
                val text = sanitize(f, l.text)
                if (text.isBlank()) continue
                val size = (l.bounds.h * hd / 1.18f).coerceIn(2f, 300f)
                val natural = runCatching { f.getStringWidth(text) / 1000f * size }.getOrDefault(0f)
                if (natural <= 0f) continue
                val scale = (l.bounds.w * wd / natural * 100f).coerceIn(10f, 1000f)
                cs.beginText()
                cs.setRenderingMode(RenderingMode.NEITHER)
                cs.setFont(f, size)
                cs.setHorizontalScaling(scale)
                cs.newLineAtOffset(l.bounds.l * wd, hd - l.bounds.b * hd + size * 0.22f)
                cs.showText(text)
                cs.endText()
            }
            cs.restoreGraphicsState()
        }
    }

    private fun rgb(c: Int) = floatArrayOf(((c shr 16) and 0xFF) / 255f, ((c shr 8) and 0xFF) / 255f, (c and 0xFF) / 255f)

    private fun alpha(cs: PDPageContentStream, a: Float) {
        if (a >= 0.999f) return
        val gs = PDExtendedGraphicsState()
        gs.nonStrokingAlphaConstant = a
        gs.strokingAlphaConstant = a
        cs.setGraphicsStateParameters(gs)
    }

    private fun sanitize(font: PDFont, s: String): String {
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

    private fun drawText(cs: PDPageContentStream, o: TextObj, wd: Float, hd: Float) {
        val font = font(o.font)
        val (r, g, b) = rgb(o.color).let { Triple(it[0], it[1], it[2]) }
        cs.setNonStrokingColor(r, g, b)
        if (o.bold) {
            cs.setStrokingColor(r, g, b)
            cs.setLineWidth(o.sizePt * 0.035f)
        }
        val boxW = o.w * wd
        val left = o.x * wd
        val top = o.y * hd
        o.text.split('\n').forEachIndexed { i, raw ->
            val line = sanitize(font, raw)
            val lw = runCatching { font.getStringWidth(line) / 1000f * o.sizePt }.getOrDefault(0f)
            val x = when (o.align) {
                TextAlign.LEFT -> left
                TextAlign.CENTER -> left + (boxW - lw) / 2f
                TextAlign.RIGHT -> left + boxW - lw
            }
            val baselineDown = top + o.sizePt * (TextMetrics.ASCENT + TextMetrics.LINE * i)
            cs.beginText()
            if (o.bold) cs.setRenderingMode(RenderingMode.FILL_STROKE)
            cs.setFont(font, o.sizePt)
            cs.newLineAtOffset(x, hd - baselineDown)
            cs.showText(line)
            cs.endText()
        }
    }

    private fun drawInk(cs: PDPageContentStream, o: InkObj, wd: Float, hd: Float) {
        val c = rgb(o.color)
        alpha(cs, o.alpha)
        cs.setStrokingColor(c[0], c[1], c[2])
        cs.setLineWidth(o.widthPt)
        cs.setLineCapStyle(if (o.kind == InkKind.MARKER) 2 else 1)
        cs.setLineJoinStyle(1)
        for (s in o.strokes) {
            if (s.isEmpty()) continue
            val (x0, y0) = s.first()
            cs.moveTo(x0 * wd, hd - y0 * hd)
            if (s.size == 1) cs.lineTo(x0 * wd + 0.01f, hd - y0 * hd)
            for (k in 1 until s.size) {
                val (x, y) = s[k]
                cs.lineTo(x * wd, hd - y * hd)
            }
            cs.stroke()
        }
    }

    private fun drawShape(cs: PDPageContentStream, o: ShapeObj, wd: Float, hd: Float) {
        val c = rgb(o.color)
        cs.setStrokingColor(c[0], c[1], c[2])
        cs.setLineWidth(o.widthPt)
        cs.setLineCapStyle(1)
        cs.setLineJoinStyle(1)
        o.fill?.let { f -> val fc = rgb(f); cs.setNonStrokingColor(fc[0], fc[1], fc[2]) }
        val ax = o.x1 * wd; val ay = hd - o.y1 * hd
        val bx = o.x2 * wd; val by = hd - o.y2 * hd
        when (o.kind) {
            ShapeKind.RECT -> {
                cs.addRect(min(ax, bx), min(ay, by), kotlin.math.abs(bx - ax), kotlin.math.abs(by - ay))
                if (o.fill != null) cs.fillAndStroke() else cs.stroke()
            }
            ShapeKind.ELLIPSE -> {
                val cx = (ax + bx) / 2f; val cy = (ay + by) / 2f
                val rx = kotlin.math.abs(bx - ax) / 2f; val ry = kotlin.math.abs(by - ay) / 2f
                val k = 0.5523f
                cs.moveTo(cx + rx, cy)
                cs.curveTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
                cs.curveTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
                cs.curveTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
                cs.curveTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
                cs.closePath()
                if (o.fill != null) cs.fillAndStroke() else cs.stroke()
            }
            ShapeKind.LINE, ShapeKind.ARROW -> {
                cs.moveTo(ax, ay); cs.lineTo(bx, by); cs.stroke()
                if (o.kind == ShapeKind.ARROW) {
                    val ang = atan2(by - ay, bx - ax)
                    val len = (o.widthPt * 4f).coerceAtLeast(8f)
                    for (d in floatArrayOf(2.6f, -2.6f)) {
                        cs.moveTo(bx, by)
                        cs.lineTo(bx + len * cos(ang + d), by + len * sin(ang + d))
                    }
                    cs.stroke()
                }
            }
        }
    }

    private fun roundRect(cs: PDPageContentStream, l: Float, t: Float, r: Float, b: Float, rad: Float, hd: Float) {
        val x0 = l; val x1 = r; val y0 = hd - b; val y1 = hd - t
        val rr = rad.coerceIn(0f, minOf(x1 - x0, y1 - y0) / 2f)
        if (rr < 0.01f) { cs.addRect(x0, y0, x1 - x0, y1 - y0); return }
        val k = 0.5523f * rr
        cs.moveTo(x0 + rr, y0)
        cs.lineTo(x1 - rr, y0); cs.curveTo(x1 - rr + k, y0, x1, y0 + rr - k, x1, y0 + rr)
        cs.lineTo(x1, y1 - rr); cs.curveTo(x1, y1 - rr + k, x1 - rr + k, y1, x1 - rr, y1)
        cs.lineTo(x0 + rr, y1); cs.curveTo(x0 + rr - k, y1, x0, y1 - rr + k, x0, y1 - rr)
        cs.lineTo(x0, y0 + rr); cs.curveTo(x0, y0 + rr - k, x0 + rr - k, y0, x0 + rr, y0)
        cs.closePath()
    }

    /** Draws [Prims] (points, y down) into a content stream whose origin is the bottom-left of the page as shown. */
    fun drawPrims(cs: PDPageContentStream, prims: List<Prim>, hd: Float) {
        for (p in prims) {
            cs.saveGraphicsState()
            when (p) {
                is Prim.Box -> {
                    if (p.fill != null) {
                        if (p.fillAlpha < 0.999f || p.multiply) {
                            val gs = PDExtendedGraphicsState()
                            gs.nonStrokingAlphaConstant = p.fillAlpha
                            if (p.multiply) gs.setBlendMode(com.tom_roush.pdfbox.pdmodel.graphics.blend.BlendMode.MULTIPLY)
                            cs.setGraphicsStateParameters(gs)
                        }
                        val c = rgb(p.fill); cs.setNonStrokingColor(c[0], c[1], c[2])
                        roundRect(cs, p.l, p.t, p.r, p.b, p.radius, hd); cs.fill()
                    }
                    if (p.stroke != null) {
                        val c = rgb(p.stroke); cs.setStrokingColor(c[0], c[1], c[2])
                        cs.setLineWidth(p.strokeW)
                        val inset = p.strokeW / 2f
                        roundRect(cs, p.l + inset, p.t + inset, p.r - inset, p.b - inset, (p.radius - inset).coerceAtLeast(0f), hd); cs.stroke()
                    }
                }
                is Prim.Path -> {
                    if (p.points.isNotEmpty()) {
                        val c = rgb(p.color)
                        cs.setStrokingColor(c[0], c[1], c[2]); cs.setNonStrokingColor(c[0], c[1], c[2])
                        cs.setLineWidth(p.width); cs.setLineCapStyle(1); cs.setLineJoinStyle(1)
                        p.points.forEachIndexed { i, (x, y) -> if (i == 0) cs.moveTo(x, hd - y) else cs.lineTo(x, hd - y) }
                        if (p.closed) cs.closePath()
                        if (p.filled) cs.fillAndStroke() else cs.stroke()
                    }
                }
                is Prim.Text -> {
                    val font = font(p.font)
                    val line = sanitize(font, p.text)
                    val c = rgb(p.color)
                    cs.setNonStrokingColor(c[0], c[1], c[2])
                    cs.beginText()
                    if (p.bold) { cs.setStrokingColor(c[0], c[1], c[2]); cs.setLineWidth(p.size * 0.035f); cs.setRenderingMode(RenderingMode.FILL_STROKE) }
                    cs.setFont(font, p.size)
                    cs.newLineAtOffset(p.x, hd - p.baseline)
                    cs.showText(line)
                    cs.endText()
                }
                is Prim.Picture -> BitmapFactory.decodeFile(p.path)?.let { bmp ->
                    val img = if (bmp.hasAlpha()) LosslessFactory.createFromImage(doc, bmp) else JPEGFactory.createFromImage(doc, bmp, 0.92f)
                    cs.drawImage(img, p.l, hd - p.b, p.r - p.l, p.b - p.t)
                }
            }
            cs.restoreGraphicsState()
        }
    }

    private fun drawImage(cs: PDPageContentStream, o: ImageObj, wd: Float, hd: Float) {
        val bmp = BitmapFactory.decodeFile(o.path) ?: return
        val img = if (bmp.hasAlpha()) LosslessFactory.createFromImage(doc, bmp) else JPEGFactory.createFromImage(doc, bmp, 0.92f)
        alpha(cs, o.opacity)
        val r = o.rect
        cs.drawImage(img, r.l * wd, hd - r.b * hd, r.w * wd, r.h * hd)
    }

    private fun flattenRedactions(pages: List<Pair<Int, List<NRect>>>, workDir: File) {
        workDir.mkdirs()
        val tmp = File(workDir, "redact-${System.nanoTime()}.pdf")
        doc.save(tmp)
        try {
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for ((index, rects) in pages) {
                        val page = doc.getPage(index)
                        val g = page.geometry()
                        val scale = min(2.5f, 3000f / maxOf(g.displayW, g.displayH))
                        val w = (g.displayW * scale).toInt().coerceAtLeast(1)
                        val h = (g.displayH * scale).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        renderer.openPage(index).use { it.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT) }
                        val canvas = Canvas(bmp)
                        val paint = Paint().apply { color = Color.BLACK }
                        for (r in rects) canvas.drawRect(r.l * w, r.t * h, r.r * w, r.b * h, paint)
                        val img = JPEGFactory.createFromImage(doc, bmp, 0.88f)
                        bmp.recycle()
                        val box = PDRectangle(g.displayW, g.displayH)
                        page.rotation = 0
                        page.mediaBox = box
                        page.cropBox = box
                        page.bleedBox = null
                        page.trimBox = null
                        page.artBox = null
                        page.resources = PDResources()
                        page.annotations = emptyList()
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true).use {
                            it.drawImage(img, 0f, 0f, box.width, box.height)
                        }
                    }
                }
            }
        } finally {
            tmp.delete()
        }
    }
}
