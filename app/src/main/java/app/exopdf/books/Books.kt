package app.exopdf.books

import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarFile
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel
import org.w3c.dom.Element
import java.io.Closeable
import java.io.File
import java.net.URLDecoder
import java.nio.channels.Channels
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import javax.xml.parsers.DocumentBuilderFactory

/** What a file is, by its content first and its name second. */
enum class BookFormat {
    PDF, EPUB, COMIC;

    companion object {
        private val comicExt = setOf("cbz", "cbr", "cb7", "cbt")
        private fun ext(name: String) = name.substringAfterLast('.', "").lowercase()

        private fun startsWith(b: ByteArray, sig: ByteArray, at: Int = 0) =
            b.size >= at + sig.size && sig.indices.all { b[at + it] == sig[it] }

        private val PDF_SIG = "%PDF".toByteArray()
        private val ZIP_SIG = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        private val RAR_SIG = "Rar!".toByteArray()
        private val SEVENZ_SIG = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        private val TAR_SIG = "ustar".toByteArray()
        private val CONTAINER = "META-INF/container.xml".toByteArray()

        /** [bytes] can be the whole file or, for big files, its start and end (zip names live at the end). */
        fun detect(bytes: ByteArray, name: String): BookFormat? {
            val e = ext(name)
            return when {
                startsWith(bytes, PDF_SIG) -> PDF
                startsWith(bytes, ZIP_SIG) -> if (e == "epub" || contains(bytes, CONTAINER)) EPUB else COMIC
                startsWith(bytes, RAR_SIG) || startsWith(bytes, SEVENZ_SIG) || startsWith(bytes, TAR_SIG, 257) -> COMIC
                e == "pdf" -> PDF
                e == "epub" -> EPUB
                e in comicExt -> COMIC
                else -> null
            }
        }

        /** Reads only the start and the end of [f], enough for [detect]. */
        fun detect(f: File, name: String): BookFormat? {
            val len = f.length()
            val head = 64 * 1024
            val bytes = if (len <= 2L * head) f.readBytes() else f.inputStream().use { input ->
                val a = ByteArray(head); input.read(a)
                input.skip(len - 2L * head)
                val b = ByteArray(head); input.read(b)
                a + b
            }
            return detect(bytes, name)
        }

        private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
            outer@ for (i in 0..hay.size - needle.size) {
                for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }
    }
}

/** Sorts "p2" before "p10", ignoring case: how people number pages. */
val naturalOrder: Comparator<String> = Comparator { a, b ->
    val ra = Regex("\\d+|\\D+").findAll(a.lowercase()).map { it.value }.toList()
    val rb = Regex("\\d+|\\D+").findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(ra.size, rb.size)) {
        val x = ra[i]; val y = rb[i]
        val c = if (x[0].isDigit() && y[0].isDigit()) x.toBigInteger().compareTo(y.toBigInteger()).let { if (it == 0) x.length - y.length else it } else x.compareTo(y)
        if (c != 0) return@Comparator c
    }
    ra.size - rb.size
}

private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
private fun isPage(name: String): Boolean {
    val n = name.replace('\\', '/')
    if (n.endsWith("/") || n.startsWith("__MACOSX/") || n.substringAfterLast('/').startsWith(".")) return false
    return n.substringAfterLast('.', "").lowercase() in IMAGE_EXT
}

/** The page images of a comic book archive (CBZ, CBR, CB7, CBT), in reading order. */
class ComicArchive private constructor(
    val pages: List<String>,
    private val reader: (String) -> ByteArray,
    private val closer: Closeable?,
) : Closeable {
    fun read(index: Int): ByteArray = reader(pages[index])
    override fun close() { closer?.close() }

    companion object {
        fun open(bytes: ByteArray): ComicArchive = open(SeekableInMemoryByteChannel(bytes))
        fun open(f: File): ComicArchive = open(Files.newByteChannel(f.toPath(), StandardOpenOption.READ))

        private fun open(ch: SeekableByteChannel): ComicArchive {
            val head = ByteArray(300)
            ch.position(0); val n = ch.read(java.nio.ByteBuffer.wrap(head)); ch.position(0)
            fun sig(vararg b: Int, at: Int = 0) = n >= at + b.size && b.indices.all { head[at + it] == b[it].toByte() }
            return when {
                sig(0x50, 0x4B, 0x03, 0x04) -> {
                    val z = ZipFile.builder().setSeekableByteChannel(ch).get()
                    val names = z.entries.toList().map { it.name }.filter(::isPage).sortedWith(naturalOrder)
                    ComicArchive(names, { name -> z.getInputStream(z.getEntry(name)).use { it.readBytes() } }, z)
                }
                sig(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> {
                    // 7z is often solid, so read every page once.
                    val pages = HashMap<String, ByteArray>()
                    SevenZFile.builder().setSeekableByteChannel(ch).get().use { z ->
                        var e = z.nextEntry
                        while (e != null) {
                            if (!e.isDirectory && isPage(e.name)) pages[e.name] = z.getInputStream(e).use { it.readBytes() }
                            e = z.nextEntry
                        }
                    }
                    ComicArchive(pages.keys.sortedWith(naturalOrder), { pages.getValue(it) }, null)
                }
                sig('R'.code, 'a'.code, 'r'.code, '!'.code) -> {
                    val pages = HashMap<String, ByteArray>()
                    try {
                        Archive(Channels.newInputStream(ch)).use { a ->
                            for (h in a.fileHeaders) {
                                val name = h.fileName.replace('\\', '/')
                                if (h.isDirectory || !isPage(name)) continue
                                pages[name] = java.io.ByteArrayOutputStream().also { a.extractFile(h, it) }.toByteArray()
                            }
                        }
                    } catch (e: com.github.junrar.exception.UnsupportedRarV5Exception) {
                        throw UnsupportedOperationException("This comic uses RAR 5, which ExoPdf can't open yet. Re-save it as CBZ.")
                    }
                    ComicArchive(pages.keys.sortedWith(naturalOrder), { pages.getValue(it) }, null)
                }
                sig('u'.code, 's'.code, 't'.code, 'a'.code, 'r'.code, at = 257) -> {
                    val t = TarFile(ch)
                    val entries = t.entries.filter { !it.isDirectory && isPage(it.name) }.associateBy { it.name }
                    ComicArchive(entries.keys.sortedWith(naturalOrder), { name -> t.getInputStream(entries.getValue(name)).use { it.readBytes() } }, t)
                }
                else -> throw IllegalArgumentException("Not a comic book archive")
            }
        }
    }
}

/** A DRM-free EPUB: its title, author, chapters in reading order, and any file inside it. */
class Epub private constructor(
    val title: String?,
    val author: String?,
    /** Paths of the chapter documents inside the archive, in reading order. */
    val chapters: List<String>,
    private val zip: ZipFile,
) : Closeable {
    fun resource(path: String): ByteArray? = zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
    fun text(path: String): String = resource(path)?.toString(Charsets.UTF_8).orEmpty()
    override fun close() = zip.close()

    companion object {
        fun open(bytes: ByteArray): Epub = open(SeekableInMemoryByteChannel(bytes))
        fun open(f: File): Epub = open(Files.newByteChannel(f.toPath(), StandardOpenOption.READ))

        private fun xml(bytes: ByteArray) = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        }.newDocumentBuilder().parse(bytes.inputStream())

        private fun open(ch: SeekableByteChannel): Epub {
            val zip = ZipFile.builder().setSeekableByteChannel(ch).get()
            fun read(p: String) = zip.getEntry(p)?.let { e -> zip.getInputStream(e).use { it.readBytes() } }
            val container = xml(read("META-INF/container.xml") ?: error("Not an EPUB: no container.xml"))
            val opfPath = (container.getElementsByTagNameNS("*", "rootfile").item(0) as? Element)?.getAttribute("full-path")
                ?: error("Not an EPUB: no package file")
            val opf = xml(read(opfPath) ?: error("Not an EPUB: package file missing"))
            fun first(tag: String) = opf.getElementsByTagNameNS("*", tag).item(0)?.textContent?.trim()?.ifEmpty { null }
            val manifest = HashMap<String, Pair<String, String>>()
            val items = opf.getElementsByTagNameNS("*", "item")
            for (i in 0 until items.length) {
                val e = items.item(i) as Element
                manifest[e.getAttribute("id")] = resolve(opfPath, e.getAttribute("href")) to e.getAttribute("media-type")
            }
            val spine = opf.getElementsByTagNameNS("*", "itemref")
            val chapters = (0 until spine.length).mapNotNull { i ->
                val e = spine.item(i) as Element
                if (e.getAttribute("linear") == "no") return@mapNotNull null
                manifest[e.getAttribute("idref")]?.takeIf { it.second.contains("html") }?.first
            }
            return Epub(first("title"), first("creator"), chapters, zip)
        }

        /** [href] as written in [from] (a path inside the archive), as a path inside the archive. */
        fun resolve(from: String, href: String): String {
            val clean = URLDecoder.decode(href.substringBefore('#').substringBefore('?'), "UTF-8")
            if (clean.startsWith("/")) return clean.trimStart('/')
            val parts = from.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }.toMutableList()
            for (p in clean.split('/')) when (p) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts.add(p)
            }
            return parts.joinToString("/")
        }
    }
}
