package app.exopdf.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import com.tom_roush.pdfbox.contentstream.PDFGraphicsStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImage
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** One image drawn by the page's own content stream. */
private class PlacedImage(val opIndex: Int, val name: COSName?, val image: PDImage, val ctm: Matrix)

/** Finds images drawn at the top level of a page, with the operator index of their Do (or BI). */
private class ImageLocator(page: PDPage) : PDFGraphicsStreamEngine(page) {
    private var depth = 0
    private var counter = 0
    private var curIndex = -1
    private var curName: COSName? = null
    val images = ArrayList<PlacedImage>()

    override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
        if (depth > 0) { runCatching { super.processOperator(operator, operands) }; return }
        curIndex = counter++
        curName = if (operator.name == "Do") operands.firstOrNull() as? COSName else null
        runCatching { super.processOperator(operator, operands) }
    }

    override fun showForm(form: PDFormXObject) { depth++; try { super.showForm(form) } finally { depth-- } }
    override fun showTransparencyGroup(form: PDTransparencyGroup) { depth++; try { super.showTransparencyGroup(form) } finally { depth-- } }

    override fun drawImage(pdImage: PDImage) {
        if (depth == 0) images.add(PlacedImage(curIndex, curName, pdImage, graphicsState.currentTransformationMatrix.clone()))
    }

    private val pt = PointF()
    override fun appendRectangle(p0: PointF, p1: PointF, p2: PointF, p3: PointF) {}
    override fun clip(windingRule: Path.FillType) {}
    override fun moveTo(x: Float, y: Float) { pt.set(x, y) }
    override fun lineTo(x: Float, y: Float) { pt.set(x, y) }
    override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) { pt.set(x3, y3) }
    override fun getCurrentPoint(): PointF = pt
    override fun closePath() {}
    override fun endPath() {}
    override fun strokePath() {}
    override fun fillPath(windingRule: Path.FillType) {}
    override fun fillAndStrokePath(windingRule: Path.FillType) {}
    override fun shadingFill(shadingName: COSName) {}
}

/** Text anywhere on the page (forms included) that still touches a box. */
private class Leftovers(private val geom: PageGeometry, private val rects: List<NRect>) : PDFTextStripper() {
    var count = 0
    override fun processTextPosition(text: TextPosition) {
        if (text.unicode.isNullOrBlank()) return
        val m = text.textMatrix
        val (x, y) = geom.toDisplay(m.translateX + geom.x0 + text.widthDirAdj / 2f, m.translateY + geom.y0 + text.heightDir / 3f)
        if (rects.any { it.contains(x, y) }) count++
    }
}

/**
 * True redaction: what sits under a box is removed from the file, not just covered.
 * Text glyphs are deleted from the content stream, image pixels are blacked out in a copy
 * of the image, and annotations touching a box are deleted. Black boxes are then drawn on top.
 */
object Redactor {

    /** Returns false if some text could not be removed (the caller should then rasterize the page). */
    fun redactPage(doc: PDDocument, pageIndex: Int, rects: List<NRect>): Boolean {
        val page = doc.getPage(pageIndex)
        val geom = page.geometry()
        TextRuns.redactGlyphs(doc, pageIndex, geom, rects)
        redactImages(doc, page, geom, rects)
        page.annotations = page.annotations.filter { a ->
            val r = a.rectangle ?: return@filter true
            val box = geom.rectToDisplay(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)
            rects.none { it.intersects(box) }
        }
        drawBoxes(doc, page, geom, rects)
        return remainingText(doc, pageIndex, geom, rects) == 0
    }

    fun remainingText(doc: PDDocument, pageIndex: Int, geom: PageGeometry, rects: List<NRect>): Int {
        val s = Leftovers(geom, rects.map { NRect(it.l + 0.001f, it.t + 0.001f, it.r - 0.001f, it.b - 0.001f) })
        s.startPage = pageIndex + 1; s.endPage = pageIndex + 1
        s.getText(doc)
        return s.count
    }

    private fun redactImages(doc: PDDocument, page: PDPage, geom: PageGeometry, rects: List<NRect>) {
        val loc = ImageLocator(page)
        loc.processPage(page)
        if (loc.images.isEmpty()) return
        val replaceName = HashMap<Int, COSName>()
        val dropOps = HashSet<Int>()
        for (img in loc.images) {
            val c = img.ctm
            val corners = listOf(c.transformPoint(0f, 0f), c.transformPoint(1f, 0f), c.transformPoint(0f, 1f), c.transformPoint(1f, 1f))
            val box = NRect.bounding(corners.map { geom.toDisplay(it.x, it.y) })
            val hits = rects.filter { it.intersects(box) }
            if (hits.isEmpty()) continue
            val xo = img.image as? PDImageXObject
            if (xo == null || img.name == null) { dropOps.add(img.opIndex); continue } // inline image: remove it
            val src = runCatching { xo.image }.getOrNull()
            if (src == null) { dropOps.add(img.opIndex); continue }
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val inv = invert(c)
            val canvas = Canvas(bmp)
            val paint = Paint().apply { color = Color.BLACK }
            for (r in hits) {
                val pts = listOf(r.l to r.t, r.r to r.t, r.l to r.b, r.r to r.b).map { (x, y) ->
                    val (ux, uy) = geom.toUser(x, y)
                    inv.transformPoint(ux, uy)
                }
                // Unit square: (0,0) bottom-left of the image; bitmap rows go down.
                val u0 = pts.minOf { it.x }; val u1 = pts.maxOf { it.x }
                val v0 = pts.minOf { it.y }; val v1 = pts.maxOf { it.y }
                canvas.drawRect(
                    floor(max(0f, u0) * bmp.width), floor(max(0f, 1f - v1) * bmp.height),
                    ceil(min(1f, u1) * bmp.width), ceil(min(1f, 1f - v0) * bmp.height), paint,
                )
            }
            src.takeIf { it !== bmp }?.recycle()
            val newImg = LosslessFactory.createFromImage(doc, bmp)
            bmp.recycle()
            replaceName[img.opIndex] = page.resources.add(newImg, "Rd")
        }
        if (replaceName.isEmpty() && dropOps.isEmpty()) return
        rewrite(doc, page) { index, op, operands ->
            when {
                index in dropOps -> emptyList()
                replaceName[index] != null && op.name == "Do" -> listOf(replaceName[index]!!, op)
                else -> operands + op
            }
        }
    }

    private fun invert(m: Matrix): Matrix {
        val a = m.scaleX; val b = m.shearY; val c = m.shearX; val d = m.scaleY; val e = m.translateX; val f = m.translateY
        val det = a * d - b * c
        if (det == 0f) return Matrix()
        return Matrix(d / det, -b / det, -c / det, a / det, (c * f - d * e) / det, (b * e - a * f) / det)
    }

    private fun rewrite(doc: PDDocument, page: PDPage, f: (Int, Operator, List<Any>) -> List<Any>) {
        val bytes = page.contents?.use { it.readBytes() } ?: return
        val parser = PDFStreamParser(bytes)
        val out = ArrayList<Any>()
        val pending = ArrayList<Any>()
        var count = 0
        while (true) {
            val tok = parser.parseNextToken() ?: break
            if (tok is Operator) { out.addAll(f(count++, tok, pending.toList())); pending.clear() } else pending.add(tok)
        }
        out.addAll(pending)
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(out) }
        page.setContents(stream)
    }

    private fun drawBoxes(doc: PDDocument, page: PDPage, geom: PageGeometry, rects: List<NRect>) {
        val m = geom.displayToUserMatrix()
        val wd = geom.displayW; val hd = geom.displayH
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.saveGraphicsState()
            cs.transform(Matrix(m[0], m[1], m[2], m[3], m[4], m[5]))
            cs.setNonStrokingColor(0f, 0f, 0f)
            for (r in rects) cs.addRect(r.l * wd, hd - r.b * hd, r.w * wd, r.h * hd)
            cs.fill()
            cs.restoreGraphicsState()
        }
    }
}
