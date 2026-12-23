package app.exopdf

import app.exopdf.books.BookFormat
import app.exopdf.books.ComicArchive
import app.exopdf.books.Epub
import app.exopdf.books.naturalOrder
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BooksTest {

    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        ZipOutputStream(bo).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }.toByteArray()

    private fun tar(vararg files: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bo ->
        TarArchiveOutputStream(bo).use { t ->
            for ((n, b) in files) { val e = TarArchiveEntry(n); e.size = b.size.toLong(); t.putArchiveEntry(e); t.write(b); t.closeArchiveEntry() }
        }
    }.toByteArray()

    private val img = byteArrayOf(1, 2, 3)

    private fun epub(): ByteArray = zip(
        "mimetype" to "application/epub+zip".toByteArray(),
        "META-INF/container.xml" to """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".toByteArray(),
        "OEBPS/content.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Harbour</dc:title><dc:creator>A. Writer</dc:creator></metadata><manifest><item id="c2" href="text/two.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="text/one.xhtml" media-type="application/xhtml+xml"/><item id="pic" href="img/a.jpg" media-type="image/jpeg"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""".toByteArray(),
        "OEBPS/text/one.xhtml" to "<html><body><h1>One</h1><p>First.</p></body></html>".toByteArray(),
        "OEBPS/text/two.xhtml" to "<html><body><p>Second.</p><img src=\"../img/a.jpg\"/></body></html>".toByteArray(),
        "OEBPS/img/a.jpg" to img,
    )

    @Test fun detectsFormatsByContent() {
        assertEquals(BookFormat.EPUB, BookFormat.detect(epub(), "x.zip"))
        assertEquals(BookFormat.COMIC, BookFormat.detect(zip("1.jpg" to img), "book.cbz"))
        assertEquals(BookFormat.COMIC, BookFormat.detect(tar("1.png" to img), "book.cbt"))
        assertEquals(BookFormat.COMIC, BookFormat.detect("Rar!\u001a\u0007\u0000".toByteArray() + ByteArray(20), "x.cbr"))
        assertEquals(BookFormat.PDF, BookFormat.detect("%PDF-1.7\n".toByteArray(), "x.pdf"))
        assertNull(BookFormat.detect("hello".toByteArray(), "notes.txt"))
    }

    @Test fun pagesSortLikePeopleCount() {
        val names = listOf("p10.jpg", "p2.jpg", "p1.jpg", "cover.jpg")
        assertEquals(listOf("cover.jpg", "p1.jpg", "p2.jpg", "p10.jpg"), names.sortedWith(naturalOrder))
    }

    @Test fun comicZipListsOnlyImagesInOrder() {
        val c = ComicArchive.open(zip("10.jpg" to img, "2.png" to img, "notes.txt" to img, "__MACOSX/._2.png" to img, "1.webp" to img))
        assertEquals(listOf("1.webp", "2.png", "10.jpg"), c.pages)
        assertEquals(img.toList(), c.read(0).toList())
    }

    @Test fun comicTarWorks() {
        val c = ComicArchive.open(tar("b/2.jpg" to img, "b/1.jpg" to img))
        assertEquals(listOf("b/1.jpg", "b/2.jpg"), c.pages)
    }

    @Test fun epubReadsTitleAuthorAndSpineOrder() {
        val e = Epub.open(epub())
        assertEquals("The Harbour", e.title)
        assertEquals("A. Writer", e.author)
        assertEquals(listOf("OEBPS/text/one.xhtml", "OEBPS/text/two.xhtml"), e.chapters)
        assertEquals("OEBPS/img/a.jpg", Epub.resolve("OEBPS/text/two.xhtml", "../img/a.jpg"))
        assertEquals(img.toList(), e.resource("OEBPS/img/a.jpg")!!.toList())
    }
}
