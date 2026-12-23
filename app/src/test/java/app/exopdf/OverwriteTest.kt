package app.exopdf

import app.exopdf.pdf.writeReplacing
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * Some storage providers ignore the "truncate" part of an overwrite. A shorter new file then keeps the
 * old file's tail, and PDF readers (which start at the end) open the old, unprotected copy.
 */
class OverwriteTest {

    @Test
    fun shorterContentReplacesTheWholeFile() {
        val f = File.createTempFile("exo", ".pdf")
        try {
            f.writeBytes(ByteArray(5000) { 'A'.code.toByte() })
            val fresh = "new and shorter".toByteArray()
            // "rw" does not truncate, like a provider that ignores "wt".
            RandomAccessFile(f, "rw").use { raf -> writeReplacing(raf.channel, fresh) }
            assertArrayEquals(fresh, f.readBytes())
        } finally {
            f.delete()
        }
    }
}
