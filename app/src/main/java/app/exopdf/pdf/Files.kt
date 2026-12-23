package app.exopdf.pdf

import android.content.Context
import android.net.Uri
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Writes [bytes] from the start of [ch] and cuts the file to exactly that length. */
fun writeReplacing(ch: FileChannel, bytes: ByteArray) {
    ch.truncate(0)
    ch.position(0)
    val buf = ByteBuffer.wrap(bytes)
    while (buf.hasRemaining()) ch.write(buf)
    ch.truncate(bytes.size.toLong())
    ch.force(true)
}

/**
 * Replaces the whole content at [uri]. Some providers ignore the "truncate" in "wt", which leaves the old
 * file's tail behind a shorter new one; PDF readers then find the old file's index and open the old version.
 * A file descriptor lets us cut the file ourselves; providers without one fall back to a plain stream.
 */
fun Context.writeReplacing(uri: Uri, bytes: ByteArray) {
    val viaFd = runCatching {
        contentResolver.openFileDescriptor(uri, "rwt")?.use { pfd ->
            FileOutputStream(pfd.fileDescriptor).use { writeReplacing(it.channel, bytes) }
            true
        } ?: false
    }.getOrDefault(false)
    if (!viaFd) contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("no stream for $uri")
}
