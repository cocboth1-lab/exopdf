package app.exopdf.pdf

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.File

/** Shared text layout constants so the on-screen preview and the written PDF line up. */
object TextMetrics {
    const val LINE = 1.2f
    const val ASCENT = 0.9f
}

/**
 * Fonts for user-added text. The same font file is used for the preview (Typeface)
 * and for the PDF (embedded subset), so what you see is what gets saved.
 */
object ExoFonts {
    private const val EXO_ASSET = "fonts/SchibstedGrotesk.ttf"

    private val candidates = mapOf(
        FontKind.SANS to listOf("Roboto-Regular.ttf", "RobotoStatic-Regular.ttf", "NotoSans-Regular.ttf", "DroidSans.ttf"),
        FontKind.SERIF to listOf("NotoSerif-Regular.ttf", "DroidSerif-Regular.ttf", "SourceSerifPro-Regular.ttf"),
        FontKind.MONO to listOf("DroidSansMono.ttf", "RobotoMono-Regular.ttf", "CutiveMono.ttf", "NotoSansMono-Regular.ttf"),
    )

    private val typefaces = HashMap<FontKind, Typeface>()

    fun systemFile(kind: FontKind): File? =
        candidates[kind]?.map { File("/system/fonts", it) }?.firstOrNull { it.canRead() }

    fun typeface(ctx: Context, kind: FontKind): Typeface = typefaces.getOrPut(kind) {
        runCatching {
            if (kind == FontKind.EXO) Typeface.createFromAsset(ctx.assets, EXO_ASSET)
            else systemFile(kind)?.let { Typeface.createFromFile(it) }
        }.getOrNull() ?: when (kind) {
            FontKind.SERIF -> Typeface.SERIF
            FontKind.MONO -> Typeface.MONOSPACE
            else -> Typeface.SANS_SERIF
        }
    }

    /** Loads an embeddable font into [doc]. Falls back to Helvetica if no file can be read. */
    fun pdfFont(ctx: Context, doc: PDDocument, kind: FontKind): PDFont = runCatching {
        if (kind == FontKind.EXO) ctx.assets.open(EXO_ASSET).use { PDType0Font.load(doc, it) }
        else {
            val f = systemFile(kind) ?: systemFile(FontKind.SANS)
            if (f != null) PDType0Font.load(doc, f)
            else ctx.assets.open(EXO_ASSET).use { PDType0Font.load(doc, it) }
        }
    }.getOrElse { PDType1Font.HELVETICA }

    fun paint(ctx: Context, kind: FontKind, bold: Boolean, sizePx: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = typeface(ctx, kind)
        textSize = sizePx
        isFakeBoldText = bold
        isSubpixelText = true
    }

    /** Size of a text block in PDF points: width of the longest line, height of all lines. */
    fun measure(ctx: Context, text: String, kind: FontKind, bold: Boolean, sizePt: Float): Pair<Float, Float> {
        val p = paint(ctx, kind, bold, sizePt)
        val lines = text.split('\n')
        val w = lines.maxOf { p.measureText(it) }.coerceAtLeast(sizePt * 0.5f)
        val h = sizePt * (TextMetrics.LINE * (lines.size - 1) + 1.15f)
        return w to h
    }
}
