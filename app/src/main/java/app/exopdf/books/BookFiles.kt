package app.exopdf.books

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** File types the Open picker offers: PDFs, EPUBs and comic archives (which often come as plain zip or rar). */
val OPEN_TYPES = arrayOf(
    "application/pdf",
    "application/epub+zip",
    "application/vnd.comicbook+zip", "application/vnd.comicbook-rar",
    "application/x-cbz", "application/x-cbr", "application/x-cb7", "application/x-cbt",
    "application/zip", "application/x-zip-compressed",
    "application/vnd.rar", "application/x-rar-compressed", "application/x-7z-compressed", "application/x-tar",
    "application/octet-stream",
)

/** Only eBooks and comics, for the "eBook or comic to PDF" tool. */
val BOOK_TYPES = OPEN_TYPES.filter { it != "application/pdf" }.toTypedArray()

private val BOOK_EXT = setOf("epub", "cbz", "cbr", "cb7", "cbt")
private val BOOK_MIME = setOf("application/epub+zip", "application/vnd.comicbook+zip", "application/vnd.comicbook-rar",
    "application/x-cbz", "application/x-cbr", "application/x-cb7", "application/x-cbt")

fun Context.nameOf(uri: Uri): String = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
}.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

/** True when [uri] looks like an eBook or comic by its name or type (the reader checks the content). */
fun Context.isBook(uri: Uri): Boolean {
    val name = nameOf(uri)
    if (name.substringAfterLast('.', "").lowercase() in BOOK_EXT) return true
    val type = runCatching { contentResolver.getType(uri) }.getOrNull()
    if (type in BOOK_MIME) return true
    // A zip, rar or unlabelled file: look inside.
    if (type == null || type == "application/zip" || type == "application/x-zip-compressed" || type == "application/octet-stream" ||
        type == "application/vnd.rar" || type == "application/x-rar-compressed" || type == "application/x-7z-compressed") {
        val head = runCatching { contentResolver.openInputStream(uri)?.use { s -> ByteArray(4096).let { b -> val n = s.read(b); b.copyOf(maxOf(n, 0)) } } }.getOrNull()
        if (head != null) return BookFormat.detect(head, name).let { it == BookFormat.EPUB || it == BookFormat.COMIC }
    }
    return false
}

/** Copies [uri] into the app's cache, so archives can be read with random access. */
fun Context.cacheCopy(uri: Uri): File {
    val name = nameOf(uri)
    val dir = File(cacheDir, "books").apply { mkdirs() }
    val f = File(dir, Integer.toHexString(uri.toString().hashCode()) + "." + name.substringAfterLast('.', "bin"))
    contentResolver.openInputStream(uri)?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: error("Can't read $name")
    return f
}
