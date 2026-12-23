package app.exopdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.exopdf.books.BookToPdf
import app.exopdf.books.ComicArchive
import app.exopdf.books.Epub
import app.exopdf.pdf.PdfTools
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** eBooks and comics, converted to PDF on a real Android. */
@RunWith(AndroidJUnit4::class)
class BooksDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun setUp() = PDFBoxResourceLoader.init(ctx)

    private fun picture(w: Int, h: Int, color: Int, format: Bitmap.CompressFormat, alpha: Boolean = false): ByteArray {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(if (alpha) Color.TRANSPARENT else Color.WHITE)
        c.drawCircle(w / 2f, h / 2f, w / 3f, Paint().apply { this.color = color })
        return ByteArrayOutputStream().also { b.compress(format, 90, it) }.toByteArray()
    }

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    fun sampleComic() = zip(
        "pages/003.png" to picture(800, 1200, Color.BLUE, Bitmap.CompressFormat.PNG, alpha = true),
        "pages/001.jpg" to picture(800, 1200, Color.RED, Bitmap.CompressFormat.JPEG),
        "pages/002.webp" to picture(800, 1200, Color.GREEN, Bitmap.CompressFormat.WEBP),
    )

    fun sampleEpub(): ByteArray {
        val longText = (1..60).joinToString("") { "<p>Paragraph $it of the harbour story, long enough to wrap across the narrow page of the book.</p>" }
        return zip(
            "mimetype" to "application/epub+zip".toByteArray(),
            "META-INF/container.xml" to """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
            "OEBPS/content.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Harbour</dc:title><dc:creator>A. Writer</dc:creator></metadata><manifest><item id="c1" href="one.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="two.xhtml" media-type="application/xhtml+xml"/><item id="p" href="pic.png" media-type="image/png"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""".toByteArray(),
            "OEBPS/one.xhtml" to "<?xml version=\"1.0\"?><html><head><title>x</title><style>p{color:red}</style></head><body><h1>Chapter One</h1>$longText</body></html>".toByteArray(),
            "OEBPS/two.xhtml" to "<html><body><h1>Chapter Two</h1><p>With a picture:</p><img src=\"pic.png\"/></body></html>".toByteArray(),
            "OEBPS/pic.png" to picture(600, 400, Color.MAGENTA, Bitmap.CompressFormat.PNG),
        )
    }

    @Test
    fun comicBecomesOnePagePerPicture() {
        val pdf = ComicArchive.open(sampleComic()).use { BookToPdf.comic(it) }
        PDDocument.load(pdf).use { d ->
            assertEquals(3, d.numberOfPages)
            val p = d.getPage(0).mediaBox
            assertEquals(1.5f, p.height / p.width, 0.01f)
        }
    }

    @Test
    fun epubBecomesPagedPdfWithItsText() {
        val pdf = Epub.open(sampleEpub()).use { BookToPdf.epub(ctx, it) }
        PDDocument.load(pdf).use { d ->
            // Title page, at least two pages of chapter one, and chapter two.
            assertTrue("pages: ${d.numberOfPages}", d.numberOfPages >= 4)
            val text = PDFTextStripper().getText(d)
            assertTrue(text.contains("The Harbour"))
            assertTrue(text.contains("Chapter One"))
            assertTrue(text.contains("Paragraph 60"))
            assertTrue(text.contains("Chapter Two"))
            // Style sheets and titles from <head> are not printed as text.
            assertTrue(!text.contains("color:red"))
        }
    }

    @Test
    fun convertDetectsTheFormatFromTheFile() {
        val f = File(ctx.cacheDir, "sample.cbz").apply { writeBytes(sampleComic()) }
        try {
            PDDocument.load(BookToPdf.convert(ctx, f, "sample.cbz")).use { assertEquals(3, it.numberOfPages) }
        } finally { f.delete() }
    }

    /** Leaves sample files in the app's files folder for a manual look in the reader. */
    @Test
    fun writeSamplesForTheReader() {
        File(ctx.filesDir, "samples").apply { mkdirs() }.let { dir ->
            File(dir, "harbour.epub").writeBytes(sampleEpub())
            File(dir, "comic.cbz").writeBytes(sampleComic())
        }
        assertTrue(PdfTools.blank().isNotEmpty())
    }
}
