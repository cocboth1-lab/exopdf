package app.exopdf.books

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.text.HtmlCompat
import app.exopdf.pdf.toBytes
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Turns comics and EPUBs into PDF files. */
object BookToPdf {

    /** Opens [f] by its content and converts it. [name] is only a hint for the format. */
    fun convert(ctx: Context, f: File, name: String, progress: (String) -> Unit = {}): ByteArray = when (BookFormat.detect(f, name)) {
        BookFormat.COMIC -> ComicArchive.open(f).use { comic(it, progress) }
        BookFormat.EPUB -> Epub.open(f).use { epub(ctx, it, progress) }
        BookFormat.PDF -> f.readBytes()
        null -> error("This isn't an eBook or comic ExoPdf can read")
    }

    /** One page per picture, A4 wide with the picture's own proportions. JPEG pages go in untouched. */
    fun comic(c: ComicArchive, progress: (String) -> Unit = {}): ByteArray = PDDocument().use { d ->
        if (c.pages.isEmpty()) error("This comic has no pages")
        c.pages.indices.forEach { i ->
            progress("Page ${i + 1} of ${c.pages.size}")
            val bytes = c.read(i)
            val jpeg = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
            val img = if (jpeg) JPEGFactory.createFromByteArray(d, bytes) else {
                val bmp = decode(bytes, 4000) ?: return@forEach
                if (bmp.hasAlpha()) LosslessFactory.createFromImage(d, bmp) else JPEGFactory.createFromImage(d, bmp, 0.92f)
            }
            if (img.width <= 0 || img.height <= 0) return@forEach
            val w = PDRectangle.A4.width
            val h = w * img.height / img.width
            val page = PDPage(PDRectangle(w, h))
            d.addPage(page)
            PDPageContentStream(d, page).use { it.drawImage(img, 0f, 0f, w, h) }
        }
        if (d.numberOfPages == 0) error("None of this comic's pages could be read")
        d.toBytes()
    }

    // ------------------------------------------------------------------ EPUB

    private const val PAGE_W = 420   // A5, in points
    private const val PAGE_H = 595
    private const val MARGIN = 44

    /** Lays the book out on A5 pages: a title page, then each chapter starting on a new page. */
    fun epub(ctx: Context, book: Epub, progress: (String) -> Unit = {}): ByteArray {
        val doc = PdfDocument()
        try {
            val cw = PAGE_W - 2 * MARGIN
            val ch = PAGE_H - 2 * MARGIN
            val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK; typeface = Typeface.SERIF }
            var pageNo = 0
            fun newPage(): PdfDocument.Page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, ++pageNo).create())

            // Title page
            newPage().also { p ->
                val c = p.canvas
                val t = TextPaint(body).apply { textSize = 24f; typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD) }
                val title = layout(book.title ?: "Untitled", t, cw, Layout.Alignment.ALIGN_CENTER)
                c.save(); c.translate(MARGIN.toFloat(), PAGE_H * 0.32f); title.draw(c); c.restore()
                book.author?.let { a ->
                    val al = layout(a, TextPaint(body).apply { textSize = 13f }, cw, Layout.Alignment.ALIGN_CENTER)
                    c.save(); c.translate(MARGIN.toFloat(), PAGE_H * 0.32f + title.height + 18f); al.draw(c); c.restore()
                }
                doc.finishPage(p)
            }

            book.chapters.forEachIndexed { i, path ->
                progress("Chapter ${i + 1} of ${book.chapters.size}")
                val text = chapterText(ctx, book, path, cw, ch)
                if (text.isBlank()) return@forEachIndexed
                val l = StaticLayout.Builder.obtain(text, 0, text.length, body, cw)
                    .setLineSpacing(0f, 1.3f).setIncludePad(true).build()
                // Break into pages on whole lines.
                var first = 0
                while (first < l.lineCount) {
                    val top = l.getLineTop(first)
                    var last = first
                    while (last + 1 < l.lineCount && l.getLineBottom(last + 1) - top <= ch) last++
                    val bottom = l.getLineBottom(last)
                    val p = newPage()
                    val c = p.canvas
                    c.save()
                    c.translate(MARGIN.toFloat(), (MARGIN - top).toFloat())
                    c.clipRect(0, top, cw, bottom)
                    l.draw(c)
                    c.restore()
                    footer(c, pageNo, body)
                    doc.finishPage(p)
                    first = last + 1
                }
            }
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun footer(c: Canvas, n: Int, body: TextPaint) {
        val p = TextPaint(body).apply { textSize = 8f; color = Color.GRAY; textAlign = android.graphics.Paint.Align.CENTER }
        c.drawText("$n", PAGE_W / 2f, PAGE_H - MARGIN / 2f, p)
    }

    private fun layout(s: CharSequence, p: TextPaint, w: Int, align: Layout.Alignment) =
        StaticLayout.Builder.obtain(s, 0, s.length, p, w).setAlignment(align).build()

    /** A chapter as styled text, its pictures scaled to fit the page. Also used by the reader. */
    fun chapterText(ctx: Context, book: Epub, path: String, maxW: Int, maxH: Int): Spanned {
        val html = cleanHtml(book.text(path))
        return HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_LEGACY, { src ->
            val bytes = book.resource(Epub.resolve(path, src)) ?: return@fromHtml null
            val bmp = decode(bytes, 1600) ?: return@fromHtml null
            picture(ctx, bmp, maxW, maxH)
        }, null)
    }

    private fun picture(ctx: Context, bmp: Bitmap, maxW: Int, maxH: Int): Drawable {
        val k = min(1f, min(maxW.toFloat() / bmp.width, maxH.toFloat() / bmp.height))
        return BitmapDrawable(ctx.resources, bmp).apply { setBounds(0, 0, max(1, (bmp.width * k).toInt()), max(1, (bmp.height * k).toInt())) }
    }

    /** Drops the head, scripts and styles, which HtmlCompat would print as text. */
    fun cleanHtml(s: String): String = s
        .replace(Regex("(?is)<head.*?</head>"), "")
        .replace(Regex("(?is)<(script|style)\\b.*?</\\1>"), "")
        .replace(Regex("(?is)<\\?xml.*?\\?>|<!DOCTYPE.*?>"), "")
        // SVG-wrapped covers: keep the picture.
        .replace(Regex("(?is)<image\\b[^>]*?(?:xlink:)?href=\"([^\"]+)\"[^>]*/?>"), "<img src=\"$1\"/>")

    /** Decodes a picture, scaled down so its longest side is at most [maxSide] pixels. */
    fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
