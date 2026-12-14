package app.exopdf.pdf

import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDVectorFont
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Matrix as (a b c d e f). */
typealias Mat = FloatArray

private fun Matrix.toMat(): Mat = floatArrayOf(getValue(0, 0), getValue(0, 1), getValue(1, 0), getValue(1, 1), getValue(2, 0), getValue(2, 1))

/** One text-showing operator (Tj, TJ, ' or ") in a page's own content stream. */
data class TextRun(
    val opIndex: Int,
    val op: String,
    val text: String,
    val bounds: NRect,
    /** Box of each glyph, in the order of the character codes in the operator. */
    val glyphs: List<NRect>,
    val fontName: String,
    val fontRes: String?,
    val tfSize: Float,
    /** Rendered size in points (Tf size times text/CTM scaling). */
    val effSize: Float,
    /** Baseline in normalized display space, used to group runs into lines. */
    val baseline: Float,
    val colorArgb: Int,
    /** Colour operator that can restore the original colour: g, rg or k. Null if not restorable. */
    val colorOp: String?,
    val colorComps: FloatArray?,
    /** Text matrices and state around the operator, used to move text without disturbing what follows. */
    val preTm: Mat, val preTlm: Mat, val postTm: Mat, val postTlm: Mat, val ctm: Mat,
    val hScale: Float, val charSpacing: Float, val wordSpacing: Float,
    /** Rendering mode 3: text that is in the file but not drawn (for example an OCR layer). */
    val invisible: Boolean,
)

/** Adjacent runs on one line with the same font: one line of text as the reader sees it. */
data class TextBlock(val runs: List<TextRun>, val text: String, val bounds: NRect) {
    val first get() = runs.first()
    val fontName get() = first.fontName.substringAfter('+')
    val subset get() = first.fontName.length > 7 && first.fontName[6] == '+'
    val effSize get() = first.effSize
    val canResize get() = first.fontRes != null && first.tfSize > 0f
    val canRecolor get() = runs.last().colorOp != null
    val invisible get() = runs.all { it.invisible }
}

/** Consecutive lines that read as one paragraph. */
data class Paragraph(val lines: List<TextBlock>, val text: String, val bounds: NRect) {
    val first get() = lines.first()
    val runs get() = lines.flatMap { it.runs }
}

private val TEXT_OPS = setOf("Tj", "TJ", "'", "\"")
private val COLOR_OPS = setOf("g", "rg", "k", "cs", "sc", "scn")
private val IDENTITY: Mat = floatArrayOf(1f, 0f, 0f, 1f, 0f, 0f)

private class RunExtractor(private val geom: PageGeometry) : PDFTextStripper() {
    private var depth = 0
    private var opCounter = 0
    private var lastTfName: COSName? = null
    private var lastTfSize = 0f
    private var cur: Builder? = null
    val runs = ArrayList<TextRun>()

    init {
        // The text stripper ignores colour; register the fill-colour operators so text colour is tracked.
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorSpace())
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColor())
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingColorN())
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceGrayColor())
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceRGBColor())
        addOperator(com.tom_roush.pdfbox.contentstream.operator.color.SetNonStrokingDeviceCMYKColor())
    }

    private inner class Builder(
        val idx: Int, val op: String, val text: String, val font: PDFont?,
        val tfName: COSName?, val tfSize: Float,
        val argb: Int, val colorOp: String?, val comps: FloatArray?,
        val preTm: Mat, val preTlm: Mat, val ctm: Mat,
        val hScale: Float, val tc: Float, val tw: Float, val invisible: Boolean,
    ) {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        var size = 0f
        var baseline = 0f
        val glyphs = ArrayList<NRect>()

        fun add(tp: TextPosition) {
            val m = tp.textMatrix
            val a = m.getValue(0, 0); val bb = m.getValue(0, 1)
            val c = m.getValue(1, 0); val d = m.getValue(1, 1)
            val e = m.getValue(2, 0) + geom.x0; val f = m.getValue(2, 1) + geom.y0
            val code = tp.characterCodes.firstOrNull()
            val adv = if (code != null) runCatching { tp.font.getWidth(code) / 1000f }.getOrDefault(0.5f) else 0.5f
            var gl = Float.MAX_VALUE; var gt = Float.MAX_VALUE; var gr = -Float.MAX_VALUE; var gb = -Float.MAX_VALUE
            for ((px, py) in arrayOf(0f to -0.22f, adv to -0.22f, 0f to 0.9f, adv to 0.9f)) {
                val (nx, ny) = geom.toDisplay(a * px + c * py + e, bb * px + d * py + f)
                gl = min(gl, nx); gt = min(gt, ny); gr = max(gr, nx); gb = max(gb, ny)
            }
            glyphs.add(NRect(gl, gt, gr, gb))
            l = min(l, gl); t = min(t, gt); r = max(r, gr); b = max(b, gb)
            size = max(size, kotlin.math.sqrt(c * c + d * d))
            if (glyphs.size == 1) baseline = geom.toDisplay(e, f).second
        }

        fun build(postTm: Mat, postTlm: Mat) = TextRun(
            opIndex = idx, op = op, text = text, bounds = NRect(l, t, r, b), glyphs = glyphs,
            fontName = font?.name ?: "Unknown", fontRes = tfName?.name, tfSize = tfSize,
            effSize = size, baseline = baseline, colorArgb = argb, colorOp = colorOp, colorComps = comps,
            preTm = preTm, preTlm = preTlm, postTm = postTm, postTlm = postTlm, ctm = ctm,
            hScale = hScale, charSpacing = tc, wordSpacing = tw, invisible = invisible,
        )
    }

    override fun processOperator(operator: Operator, operands: MutableList<COSBase>) {
        if (depth > 0) { super.processOperator(operator, operands); return }
        val idx = opCounter++
        val name = operator.name
        if (name == "Tf" && operands.size >= 2) {
            lastTfName = operands[0] as? COSName
            lastTfSize = (operands[1] as? COSNumber)?.floatValue() ?: 0f
        }
        if (name in TEXT_OPS) {
            val gs = graphicsState
            val ts = gs.textState
            val font = ts.font
            val text = font?.let { decodeOperands(it, name, operands) } ?: ""
            val color = gs.nonStrokingColor
            val cs = color?.colorSpace
            val colorOp = when {
                cs is PDDeviceGray -> "g"
                cs is PDDeviceRGB -> "rg"
                cs?.name == "DeviceCMYK" -> "k"
                else -> null
            }
            cur = Builder(
                idx, name, text, font, lastTfName, lastTfSize, toArgb(colorOp, color?.components), colorOp, color?.components?.clone(),
                textMatrix?.toMat() ?: IDENTITY, textLineMatrix?.toMat() ?: IDENTITY, gs.currentTransformationMatrix.toMat(),
                ts.horizontalScaling / 100f, ts.characterSpacing, ts.wordSpacing,
                ts.renderingMode == RenderingMode.NEITHER,
            )
        }
        try {
            if (name in COLOR_OPS) runCatching { super.processOperator(operator, operands) }
            else super.processOperator(operator, operands)
        } finally {
            cur?.let { if (it.glyphs.isNotEmpty()) runs.add(it.build(textMatrix?.toMat() ?: IDENTITY, textLineMatrix?.toMat() ?: IDENTITY)) }
            cur = null
        }
    }

    override fun processTextPosition(text: TextPosition) {
        if (depth == 0) cur?.add(text)
    }

    override fun showForm(form: PDFormXObject) {
        depth++
        try { super.showForm(form) } finally { depth-- }
    }

    override fun showTransparencyGroup(form: PDTransparencyGroup) {
        depth++
        try { super.showTransparencyGroup(form) } finally { depth-- }
    }
}

/** RGB from device colour components. PdfBox-Android's PDColor.toRGB() is unreliable. */
internal fun toArgb(op: String?, c: FloatArray?): Int {
    fun b(v: Float) = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    val rgb = when {
        c == null -> 0
        op == "g" && c.isNotEmpty() -> b(c[0]).let { (it shl 16) or (it shl 8) or it }
        op == "rg" && c.size >= 3 -> (b(c[0]) shl 16) or (b(c[1]) shl 8) or b(c[2])
        op == "k" && c.size >= 4 -> {
            val k = 1f - c[3]
            (b((1f - c[0]) * k) shl 16) or (b((1f - c[1]) * k) shl 8) or b((1f - c[2]) * k)
        }
        else -> 0
    }
    return 0xFF000000.toInt() or rgb
}

private fun decodeString(font: PDFont, s: COSString): String {
    val sb = StringBuilder()
    val input = ByteArrayInputStream(s.bytes)
    while (input.available() > 0) {
        val code = runCatching { font.readCode(input) }.getOrNull() ?: break
        sb.append(runCatching { font.toUnicode(code) }.getOrNull() ?: "�")
    }
    return sb.toString()
}

private fun decodeOperands(font: PDFont, op: String, operands: List<COSBase>): String = when (op) {
    "TJ" -> {
        val sb = StringBuilder()
        (operands.firstOrNull() as? COSArray)?.forEach { el ->
            when (el) {
                is COSString -> sb.append(decodeString(font, el))
                is COSNumber -> if (el.floatValue() <= -180f && sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
            }
        }
        sb.toString()
    }
    else -> (operands.lastOrNull() as? COSString)?.let { decodeString(font, it) } ?: ""
}

/** What to do with one text block or paragraph. */
data class TextEdit(
    val text: String? = null,
    val size: Float? = null,
    val color: Int? = null,
    /** Move in default user space (PDF points, y up). */
    val dx: Float = 0f,
    val dy: Float = 0f,
) {
    val moves get() = abs(dx) > 1e-3f || abs(dy) > 1e-3f
}

object TextRuns {

    fun extract(doc: PDDocument, pageIndex: Int, geom: PageGeometry): List<TextRun> {
        val ex = RunExtractor(geom)
        ex.startPage = pageIndex + 1
        ex.endPage = pageIndex + 1
        ex.getText(doc)
        return ex.runs
    }

    /** Groups runs that sit on the same line, share a font and size, and touch horizontally. */
    fun blocks(runs: List<TextRun>, pageW: Float): List<TextBlock> {
        val out = ArrayList<TextBlock>()
        var group = ArrayList<TextRun>()
        fun flush() {
            if (group.isEmpty()) return
            val sb = StringBuilder()
            group.forEachIndexed { i, r ->
                if (i > 0) {
                    val gapPt = (r.bounds.l - group[i - 1].bounds.r) * pageW
                    if (gapPt > r.effSize * 0.22f && sb.isNotEmpty() && sb.last() != ' ' && !r.text.startsWith(" ")) sb.append(' ')
                }
                sb.append(r.text)
            }
            val b = group.map { it.bounds }
            out.add(TextBlock(group, sb.toString(), NRect(b.minOf { it.l }, b.minOf { it.t }, b.maxOf { it.r }, b.maxOf { it.b })))
            group = ArrayList()
        }
        for (r in runs) {
            if (r.text.isBlank() && group.isEmpty()) continue
            val prev = group.lastOrNull()
            val joins = prev != null &&
                prev.fontName == r.fontName &&
                prev.invisible == r.invisible &&
                abs(prev.effSize - r.effSize) < 0.3f &&
                abs(prev.baseline - r.baseline) < (r.bounds.h * 0.3f) &&
                r.bounds.l >= prev.bounds.l &&
                (r.bounds.l - prev.bounds.r) * pageW < r.effSize * 1.6f
            if (!joins) flush()
            group.add(r)
        }
        flush()
        return out.filter { it.text.isNotBlank() }
    }

    /**
     * Joins consecutive lines into paragraphs: same font and size, regular line spacing,
     * left edges aligned (a first-line indent is allowed).
     */
    fun paragraphs(blocks: List<TextBlock>, pageW: Float, pageH: Float): List<Paragraph> {
        val out = ArrayList<Paragraph>()
        var cur = ArrayList<TextBlock>()
        fun flush() {
            if (cur.isEmpty()) return
            val sb = StringBuilder()
            cur.forEachIndexed { i, b ->
                val t = b.text.trim()
                if (i > 0) {
                    if (sb.endsWith("-") && t.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1) else sb.append(' ')
                }
                sb.append(t)
            }
            val bs = cur.map { it.bounds }
            out.add(Paragraph(cur, sb.toString(), NRect(bs.minOf { it.l }, bs.minOf { it.t }, bs.maxOf { it.r }, bs.maxOf { it.b })))
            cur = ArrayList()
        }
        for (b in blocks) {
            val prev = cur.lastOrNull()
            val joins = prev != null && run {
                val sizePt = b.effSize
                val gapPt = (b.first.baseline - prev.first.baseline) * pageH
                val sameStyle = prev.fontName == b.fontName && abs(prev.effSize - sizePt) < 0.3f && prev.invisible == b.invisible
                val spacingOk = gapPt > sizePt * 0.9f && gapPt < sizePt * 1.9f
                val regular = cur.size < 2 || run {
                    val g0 = (cur[1].first.baseline - cur[0].first.baseline) * pageH
                    abs(gapPt - g0) < sizePt * 0.25f
                }
                val leftOk = abs(b.bounds.l - cur.last().bounds.l) * pageW < sizePt * 0.6f ||
                    (cur.size == 1 && (prev.bounds.l - b.bounds.l) * pageW in 0f..(sizePt * 4f))
                sameStyle && spacingOk && regular && leftOk && b.first.opIndex > prev.runs.last().opIndex
            }
            if (!joins) flush()
            cur.add(b)
        }
        flush()
        return out
    }

    // ---------------------------------------------------------------- encoding

    private class Encoder(val font: PDFont) {
        private val reverse = HashMap<String, ByteArray>()

        init {
            if (font is PDType0Font) {
                for (code in 0..0xFFFF) {
                    val u = runCatching { font.toUnicode(code) }.getOrNull() ?: continue
                    reverse.putIfAbsent(u, byteArrayOf((code shr 8).toByte(), code.toByte()))
                }
            } else {
                for (code in 0..255) {
                    val u = runCatching { font.toUnicode(code) }.getOrNull() ?: continue
                    reverse.putIfAbsent(u, byteArrayOf(code.toByte()))
                }
            }
        }

        fun encode(ch: String): ByteArray? {
            reverse[ch]?.let { return it }
            val bytes = runCatching { font.encode(ch) }.getOrNull() ?: return null
            if (bytes.isEmpty()) return null
            val vf = font as? PDVectorFont ?: return bytes
            val code = runCatching { font.readCode(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
            return if (runCatching { vf.hasGlyph(code) }.getOrDefault(true)) bytes else null
        }

        /** Advance of [ch] in glyph units (1/1000 of the font size). */
        fun width(ch: String): Float {
            val bytes = encode(ch) ?: return if (ch == " ") spaceWidth else 0f
            val code = runCatching { font.readCode(ByteArrayInputStream(bytes)) }.getOrNull() ?: return 0f
            return runCatching { font.getWidth(code) }.getOrDefault(500f)
        }

        val spaceWidth: Float get() = runCatching { font.spaceWidth }.getOrDefault(250f).takeIf { it > 0f } ?: 250f
        val spaceAdjust: Float get() = -spaceWidth
    }

    private fun codepoints(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            out.add(String(Character.toChars(cp)))
            i += Character.charCount(cp)
        }
        return out
    }

    private fun fontFor(doc: PDDocument, pageIndex: Int, run: TextRun): PDFont? {
        val res = doc.getPage(pageIndex).resources ?: return null
        val name = run.fontRes ?: return null
        return runCatching { res.getFont(COSName.getPDFName(name)) }.getOrNull()
    }

    /** Characters of [newText] that the block's embedded font cannot show. */
    fun missingGlyphs(doc: PDDocument, pageIndex: Int, block: TextBlock, newText: String): List<String> {
        val font = fontFor(doc, pageIndex, block.first) ?: return emptyList()
        val enc = Encoder(font)
        return codepoints(newText).filter { it != " " && it != "\n" && enc.encode(it) == null }.distinct()
    }

    private fun buildArray(enc: Encoder, text: String): COSArray {
        val arr = COSArray()
        val buf = ByteArrayOutputStream()
        fun flush() { if (buf.size() > 0) { arr.add(COSString(buf.toByteArray())); buf.reset() } }
        for (ch in codepoints(text.replace('\n', ' '))) {
            val bytes = enc.encode(ch)
            when {
                bytes != null -> buf.write(bytes)
                ch == " " -> { flush(); arr.add(COSFloat(enc.spaceAdjust)) }
                else -> Unit // unsupported glyph: dropped (caller warned the user first)
            }
        }
        flush()
        return arr
    }

    // ---------------------------------------------------------------- rewriting machinery

    private fun readTokens(page: PDPage): MutableList<Any> {
        val bytes = page.contents?.use { it.readBytes() } ?: ByteArray(0)
        val parser = PDFStreamParser(bytes)
        val tokens = ArrayList<Any>()
        while (true) tokens.add(parser.parseNextToken() ?: break)
        return tokens
    }

    private fun writeTokens(doc: PDDocument, page: PDPage, tokens: List<Any>) {
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { ContentStreamWriter(it).writeTokens(tokens) }
        page.setContents(stream)
    }

    private fun op(name: String) = Operator.getOperator(name)

    /** Token edits keyed by operator index. */
    private class Plan {
        val before = HashMap<Int, MutableList<Any>>()
        val replace = HashMap<Int, (List<Any>) -> List<Any>>()
        val after = HashMap<Int, MutableList<Any>>()
        /** Tokens added at the very start and end of the stream. */
        val head = ArrayList<Any>()
        val tail = ArrayList<Any>()
        fun pre(i: Int) = before.getOrPut(i) { ArrayList() }
        fun post(i: Int) = after.getOrPut(i) { ArrayList() }
        val isEmpty get() = before.isEmpty() && replace.isEmpty() && after.isEmpty() && tail.isEmpty()
    }

    private fun applyPlan(doc: PDDocument, page: PDPage, plan: Plan) {
        if (plan.isEmpty) return
        val tokens = readTokens(page)
        val out = ArrayList<Any>(tokens.size + 32)
        out.addAll(plan.head)
        val pending = ArrayList<Any>()
        var count = 0
        for (tok in tokens) {
            if (tok !is Operator) { pending.add(tok); continue }
            val i = count++
            plan.before[i]?.let { out.addAll(it) }
            val r = plan.replace[i]
            if (r != null) out.addAll(r(pending.toList())) else { out.addAll(pending); out.add(tok) }
            pending.clear()
            plan.after[i]?.let { out.addAll(it) }
        }
        out.addAll(pending)
        out.addAll(plan.tail)
        writeTokens(doc, page, out)
    }

    private fun MutableList<Any>.mat(m: Mat, opName: String) { m.forEach { add(COSFloat(it)) }; add(op(opName)) }

    /**
     * Restores both text matrices: Tm sets the line matrix, then a TJ made of a single
     * number advances only the text matrix by the run's width.
     */
    private fun MutableList<Any>.setTextMatrices(tlm: Mat, tm: Mat, tfs: Float, th: Float) {
        mat(tlm, "Tm")
        val dx = tm[4] - tlm[4]; val dy = tm[5] - tlm[5]
        if ((abs(dx) > 1e-3f || abs(dy) > 1e-3f) && tfs * th != 0f) {
            val tx = when {
                abs(tlm[0]) > 1e-6f -> dx / tlm[0]
                abs(tlm[1]) > 1e-6f -> dy / tlm[1]
                else -> 0f
            }
            val arr = COSArray(); arr.add(COSFloat(-tx * 1000f / (tfs * th)))
            add(arr); add(op("TJ"))
        }
    }

    /** Replacement tokens for a text operator that should now show [arr]. */
    private fun showTokens(run: TextRun, arr: COSArray, operands: List<Any>): List<Any> {
        val out = ArrayList<Any>()
        when (run.op) {
            "'" -> out.add(op("T*"))
            "\"" -> {
                if (operands.size >= 3) { out.add(operands[0]); out.add(op("Tw")); out.add(operands[1]); out.add(op("Tc")) }
                out.add(op("T*"))
            }
        }
        out.add(arr); out.add(op("TJ"))
        return out
    }

    private fun MutableList<Any>.addSizeAndColor(first: TextRun, last: TextRun, e: TextEdit) {
        if (e.size != null && first.fontRes != null && first.tfSize > 0f) {
            val scale = first.effSize / first.tfSize
            add(COSName.getPDFName(first.fontRes)); add(COSFloat(e.size / scale)); add(op("Tf"))
        }
        if (e.color != null && last.colorOp != null) {
            add(COSFloat(((e.color shr 16) and 0xFF) / 255f))
            add(COSFloat(((e.color shr 8) and 0xFF) / 255f))
            add(COSFloat((e.color and 0xFF) / 255f))
            add(op("rg"))
        }
    }

    /**
     * Moves [runs] by taking them out of their place in the stream (the text that follows keeps
     * its position) and drawing them again at the end of the page, outside any clipping region,
     * so text can go anywhere on the page.
     */
    private fun planRelocate(plan: Plan, runs: List<TextRun>, e: TextEdit, textFor: (TextRun) -> COSArray?) {
        if (plan.head.isEmpty()) plan.head.add(op("q"))
        if (plan.tail.isEmpty()) plan.tail.add(op("Q"))
        for (run in runs) {
            plan.replace[run.opIndex] = { operands ->
                val out = ArrayList<Any>()
                if (run.op == "\"" && operands.size >= 3) { out.add(operands[0]); out.add(op("Tw")); out.add(operands[1]); out.add(op("Tc")) }
                out.setTextMatrices(run.postTlm, run.postTm, run.tfSize, run.hScale)
                val arr = textFor(run) ?: COSArray().also { a ->
                    when (run.op) {
                        "TJ" -> (operands.firstOrNull() as? COSArray)?.forEach { a.add(it) }
                        else -> (operands.lastOrNull() as? COSString)?.let { a.add(it) }
                    }
                }
                if (arr.size() > 0 && run.fontRes != null) plan.tail.apply {
                    add(op("q"))
                    mat(floatArrayOf(1f, 0f, 0f, 1f, e.dx, e.dy), "cm")
                    mat(run.ctm, "cm")
                    add(op("BT"))
                    val size = if (e.size != null && run.tfSize > 0f) e.size / (run.effSize / run.tfSize) else run.tfSize
                    add(COSName.getPDFName(run.fontRes)); add(COSFloat(size)); add(op("Tf"))
                    add(COSFloat(run.charSpacing)); add(op("Tc"))
                    add(COSFloat(run.wordSpacing)); add(op("Tw"))
                    add(COSFloat(run.hScale * 100f)); add(op("Tz"))
                    if (run.invisible) { add(COSFloat(3f)); add(op("Tr")) }
                    val c = e.color
                    when {
                        c != null -> { add(COSFloat(((c shr 16) and 0xFF) / 255f)); add(COSFloat(((c shr 8) and 0xFF) / 255f)); add(COSFloat((c and 0xFF) / 255f)); add(op("rg")) }
                        run.colorOp != null && run.colorComps != null -> { run.colorComps.forEach { add(COSFloat(it)) }; add(op(run.colorOp)) }
                        else -> { val a = run.colorArgb; add(COSFloat(((a shr 16) and 0xFF) / 255f)); add(COSFloat(((a shr 8) and 0xFF) / 255f)); add(COSFloat((a and 0xFF) / 255f)); add(op("rg")) }
                    }
                    // ' and " start a new line first, so their glyphs begin at the new line matrix.
                    mat(if (run.op == "'" || run.op == "\"") run.postTlm else run.preTm, "Tm")
                    add(arr); add(op("TJ"))
                    add(op("ET"))
                    add(op("Q"))
                }
                out
            }
        }
    }

    /** Size/colour/move for a group of runs that sit between [first] and [last]. */
    private fun planStyle(plan: Plan, first: TextRun, last: TextRun, e: TextEdit) {
        if (e.size == null && e.color == null) return
        plan.pre(first.opIndex).addSizeAndColor(first, last, e)
        plan.post(last.opIndex).apply {
            if (e.size != null && first.fontRes != null && first.tfSize > 0f) {
                add(COSName.getPDFName(first.fontRes)); add(COSFloat(first.tfSize)); add(op("Tf"))
            }
            if (e.color != null && last.colorOp != null && last.colorComps != null) {
                last.colorComps.forEach { add(COSFloat(it)) }
                add(op(last.colorOp))
            }
        }
    }

    // ---------------------------------------------------------------- public edits

    /** Rewrites one line of text: new text, size, colour and/or position. */
    fun editBlock(doc: PDDocument, pageIndex: Int, block: TextBlock, edit: TextEdit) {
        val page = doc.getPage(pageIndex)
        val first = block.first
        val last = block.runs.last()
        val plan = Plan()
        if (edit.moves) {
            val enc = if (edit.text != null) fontFor(doc, pageIndex, first)?.let { Encoder(it) } else null
            planRelocate(plan, block.runs, edit) { run ->
                when {
                    edit.text == null -> null
                    enc == null -> null
                    run === first -> buildArray(enc, edit.text)
                    else -> COSArray()
                }
            }
            applyPlan(doc, page, plan)
            return
        }
        planStyle(plan, first, last, edit)
        if (edit.text != null) {
            val enc = fontFor(doc, pageIndex, first)?.let { Encoder(it) }
            if (enc != null) block.runs.forEach { run ->
                val arr = buildArray(enc, if (run === first) edit.text else "")
                plan.replace[run.opIndex] = { operands -> showTokens(run, arr, operands) }
            }
        }
        applyPlan(doc, page, plan)
    }

    /** Back-compat helper used by older callers. */
    fun editBlock(doc: PDDocument, pageIndex: Int, block: TextBlock, newText: String?, newSize: Float?, newColor: Int?) =
        editBlock(doc, pageIndex, block, TextEdit(newText, newSize, newColor))

    /** Splits [text] into lines no wider than [maxWidthPt] with [enc] at [sizePt]. */
    private fun wrap(enc: Encoder, text: String, sizePt: Float, maxWidthPt: Float): List<String> {
        val out = ArrayList<String>()
        for (para in text.split('\n')) {
            var line = StringBuilder()
            var lineW = 0f
            for (word in para.split(' ').filter { it.isNotEmpty() }) {
                val ww = codepoints(word).sumOf { enc.width(it).toDouble() }.toFloat() / 1000f * sizePt
                val sw = enc.spaceWidth / 1000f * sizePt
                if (line.isNotEmpty() && lineW + sw + ww > maxWidthPt) {
                    out.add(line.toString()); line = StringBuilder(); lineW = 0f
                }
                if (line.isNotEmpty()) { line.append(' '); lineW += sw }
                line.append(word); lineW += ww
            }
            out.add(line.toString())
        }
        return out
    }

    /**
     * Rewrites a paragraph and reflows it to the paragraph's width. Extra lines are added
     * below the last line at the same spacing; leftover lines are emptied.
     */
    fun editParagraph(doc: PDDocument, pageIndex: Int, para: Paragraph, edit: TextEdit, pageGeom: PageGeometry) {
        val page = doc.getPage(pageIndex)
        val first = para.first.first
        val lastLine = para.lines.last()
        val last = lastLine.runs.last()
        val plan = Plan()
        if (edit.moves) {
            // Moving keeps the words; change text and position in separate steps.
            planRelocate(plan, para.runs, edit) { null }
            applyPlan(doc, page, plan)
            return
        }
        planStyle(plan, first, last, edit)
        val newText = edit.text
        val enc = fontFor(doc, pageIndex, first)?.let { Encoder(it) }
        if (newText != null && enc != null) {
            val sizePt = edit.size ?: first.effSize
            val widthPt = para.bounds.w * pageGeom.displayW * 1.001f
            val lines = wrap(enc, newText, sizePt, widthPt)
            para.lines.forEachIndexed { i, block ->
                block.runs.forEach { run ->
                    val text = if (run === block.first) lines.getOrNull(i) ?: "" else ""
                    val arr = buildArray(enc, text)
                    plan.replace[run.opIndex] = { operands -> showTokens(run, arr, operands) }
                }
            }
            val extra = lines.drop(para.lines.size)
            if (extra.isNotEmpty()) {
                // Line spacing in text space, from the first two lines' line matrices, else 1.2 x font size.
                val lead = if (para.lines.size >= 2) {
                    val a = para.lines[0].first.preTlm; val b = para.lines[1].first.preTlm
                    hypot(a[4] - b[4], a[5] - b[5]) / max(1e-6f, hypot(a[2], a[3]))
                } else 1.2f * first.tfSize
                val start = lastLine.first.preTlm
                plan.post(last.opIndex).apply {
                    extra.forEachIndexed { k, text ->
                        val ty = -lead * (k + 1)
                        mat(floatArrayOf(start[0], start[1], start[2], start[3], start[4] + ty * start[2], start[5] + ty * start[3]), "Tm")
                        add(buildArray(enc, text)); add(op("TJ"))
                    }
                    setTextMatrices(last.postTlm, last.postTm, last.tfSize, last.hScale)
                }
            }
        }
        applyPlan(doc, page, plan)
    }

    // ---------------------------------------------------------------- redaction

    /**
     * Removes every glyph whose box touches one of [rects] from the page content.
     * The removed glyphs are replaced by equal spacing so the remaining text keeps its place.
     */
    fun redactGlyphs(doc: PDDocument, pageIndex: Int, geom: PageGeometry, rects: List<NRect>): Int {
        val runs = extract(doc, pageIndex, geom)
        val plan = Plan()
        var removed = 0
        for (run in runs) {
            if (rects.none { r -> run.bounds.intersects(r) }) continue
            val hit = run.glyphs.map { g -> rects.any { r -> g.intersects(r) } }
            if (hit.none { it }) continue
            val font = fontFor(doc, pageIndex, run)
            plan.replace[run.opIndex] = replace@{ operands ->
                val arr = COSArray()
                if (font == null) return@replace showTokens(run, arr, operands) // can't tell glyphs apart: remove the whole run
                val source: List<COSBase> = when (run.op) {
                    "TJ" -> (operands.firstOrNull() as? COSArray)?.toList() ?: emptyList()
                    else -> listOfNotNull(operands.lastOrNull() as? COSString)
                }
                var gi = 0
                var aligned = true
                val buf = ByteArrayOutputStream()
                fun flush() { if (buf.size() > 0) { arr.add(COSString(buf.toByteArray())); buf.reset() } }
                for (el in source) {
                    if (el is COSNumber) { flush(); arr.add(el); continue }
                    if (el !is COSString) continue
                    val bytes = el.bytes
                    val input = ByteArrayInputStream(bytes)
                    while (input.available() > 0) {
                        val startPos = bytes.size - input.available()
                        val code = runCatching { font.readCode(input) }.getOrNull() ?: break
                        val endPos = bytes.size - input.available()
                        val isHit = hit.getOrNull(gi) ?: run { aligned = false; true }
                        if (isHit) {
                            flush()
                            val w = runCatching { font.getWidth(code) }.getOrDefault(500f)
                            val spacing = run.charSpacing + if (endPos - startPos == 1 && code == 32) run.wordSpacing else 0f
                            val tfs = if (run.tfSize != 0f) run.tfSize else 1f
                            arr.add(COSFloat(-(w + spacing * 1000f / tfs)))
                            removed++
                        } else buf.write(bytes, startPos, endPos - startPos)
                        gi++
                    }
                }
                flush()
                if (!aligned || gi != run.glyphs.size) showTokens(run, COSArray(), operands) else showTokens(run, arr, operands)
            }
        }
        applyPlan(doc, doc.getPage(pageIndex), plan)
        return removed
    }

    // ---------------------------------------------------------------- raw source

    fun readSource(doc: PDDocument, pageIndex: Int): String {
        val bytes = doc.getPage(pageIndex).contents?.use { it.readBytes() } ?: ByteArray(0)
        return String(bytes, Charsets.ISO_8859_1)
    }

    /** Parses [source] first so a broken edit is rejected instead of saved. */
    fun writeSource(doc: PDDocument, pageIndex: Int, source: String) {
        val bytes = source.toByteArray(Charsets.ISO_8859_1)
        val parser = PDFStreamParser(bytes)
        while (parser.parseNextToken() != null) { /* validate */ }
        val page = doc.getPage(pageIndex)
        val stream = PDStream(doc)
        stream.createOutputStream(COSName.FLATE_DECODE).use { it.write(bytes) }
        page.setContents(stream)
    }
}
