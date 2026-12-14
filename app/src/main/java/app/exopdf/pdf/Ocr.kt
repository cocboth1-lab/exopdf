package app.exopdf.pdf

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** A line of text recognized on a page image, in normalized display coordinates. */
data class OcrLine(
    val text: String,
    val bounds: NRect,
    /** Colour behind the text, used to cover the original pixels when the line is edited. */
    val background: Int,
    /** Colour of the letters. */
    val ink: Int,
    /** True if this line came from a hidden text layer already in the file (not recognized now). */
    val fromLayer: Boolean = false,
    /** Thick strokes: the line looks bold. */
    val bold: Boolean = false,
)

/** On-device text recognition (ML Kit, bundled model: no network, no Play services needed). */
object Ocr {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun recognize(page: Bitmap): List<OcrLine> {
        val result = recognizer.process(InputImage.fromBitmap(page, 0)).await()
        val w = page.width.toFloat()
        val h = page.height.toFloat()
        val out = ArrayList<OcrLine>()
        for (block in result.textBlocks) for (line in block.lines) {
            val box = line.boundingBox ?: continue
            if (line.text.isBlank()) continue
            val (bg, ink) = sampleColors(page, box.left, box.top, box.right, box.bottom)
            val bold = inkCoverage(page, box.left, box.top, box.right, box.bottom, bg) > 0.3f
            out.add(OcrLine(line.text, NRect(box.left / w, box.top / h, box.right / w, box.bottom / h), bg, ink, bold = bold))
        }
        return out
    }

    /** Share of the line box covered by letters (bold text covers noticeably more). */
    fun inkCoverage(bmp: Bitmap, l: Int, t: Int, r: Int, b: Int, bg: Int): Float {
        val x0 = max(0, l); val y0 = max(0, t); val x1 = min(bmp.width - 1, r); val y1 = min(bmp.height - 1, b)
        if (x1 <= x0 || y1 <= y0) return 0f
        val br = (bg shr 16) and 0xFF; val bgG = (bg shr 8) and 0xFF; val bb = bg and 0xFF
        var ink = 0; var n = 0
        val sx = max(1, (x1 - x0) / 200); val sy = max(1, (y1 - y0) / 40)
        for (y in y0..y1 step sy) for (x in x0..x1 step sx) {
            val c = bmp.getPixel(x, y)
            if (abs(((c shr 16) and 0xFF) - br) + abs(((c shr 8) and 0xFF) - bgG) + abs((c and 0xFF) - bb) > 160) ink++
            n++
        }
        return if (n == 0) 0f else ink / n.toFloat()
    }

    /** Background is the most common colour around the box; ink is the colour furthest from it inside. */
    fun sampleColors(bmp: Bitmap, l: Int, t: Int, r: Int, b: Int): Pair<Int, Int> {
        val x0 = max(0, l - 3); val y0 = max(0, t - 3)
        val x1 = min(bmp.width - 1, r + 3); val y1 = min(bmp.height - 1, b + 3)
        if (x1 <= x0 || y1 <= y0) return 0xFFFFFFFF.toInt() to 0xFF000000.toInt()
        val counts = HashMap<Int, Int>()
        fun quant(c: Int) = c and 0xF0F0F0
        val step = max(1, (x1 - x0) / 60)
        for (x in x0..x1 step step) { counts.merge(quant(bmp.getPixel(x, y0)), 1, Int::plus); counts.merge(quant(bmp.getPixel(x, y1)), 1, Int::plus) }
        for (y in y0..y1 step max(1, (y1 - y0) / 20)) { counts.merge(quant(bmp.getPixel(x0, y)), 1, Int::plus); counts.merge(quant(bmp.getPixel(x1, y)), 1, Int::plus) }
        val bgKey = counts.maxByOrNull { it.value }?.key ?: 0xF0F0F0
        // Average the real pixels that fall in the winning bucket.
        var br = 0L; var bgG = 0L; var bb = 0L; var n = 0
        var ir = 0L; var ig = 0L; var ib = 0L; var m = 0
        val sx = max(1, (x1 - x0) / 120); val sy = max(1, (y1 - y0) / 30)
        for (y in y0..y1 step sy) for (x in x0..x1 step sx) {
            val c = bmp.getPixel(x, y)
            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            if (quant(c) == bgKey) { br += cr; bgG += cg; bb += cb; n++ }
        }
        val bgR = if (n > 0) (br / n).toInt() else 255
        val bgGv = if (n > 0) (bgG / n).toInt() else 255
        val bgB = if (n > 0) (bb / n).toInt() else 255
        for (y in y0..y1 step sy) for (x in x0..x1 step sx) {
            val c = bmp.getPixel(x, y)
            val cr = (c shr 16) and 0xFF; val cg = (c shr 8) and 0xFF; val cb = c and 0xFF
            if (abs(cr - bgR) + abs(cg - bgGv) + abs(cb - bgB) > 160) { ir += cr; ig += cg; ib += cb; m++ }
        }
        val bg = (0xFF shl 24) or (bgR shl 16) or (bgGv shl 8) or bgB
        val ink = if (m > 0) (0xFF shl 24) or ((ir / m).toInt() shl 16) or ((ig / m).toInt() shl 8) or (ib / m).toInt()
        else if (bgR + bgGv + bgB > 384) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        return bg to ink
    }
}
