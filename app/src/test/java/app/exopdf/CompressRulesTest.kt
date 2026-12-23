package app.exopdf

import app.exopdf.pdf.ImageFacts
import app.exopdf.pdf.PdfTools
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A user reported that Compress made files bigger and broke transparent PNGs. */
class CompressRulesTest {
    private val photo = ImageFacts(width = 3000, height = 2000, bits = 8, hasSoftMask = false, hasMask = false, stencil = false, streamBytes = 4_000_000)

    @Test fun bigPhotoIsReencoded() = assertTrue(PdfTools.worthReencoding(photo))
    @Test fun transparentImageIsLeftAlone() = assertFalse(PdfTools.worthReencoding(photo.copy(hasSoftMask = true)))
    @Test fun maskedImageIsLeftAlone() = assertFalse(PdfTools.worthReencoding(photo.copy(hasMask = true)))
    @Test fun stencilIsLeftAlone() = assertFalse(PdfTools.worthReencoding(photo.copy(stencil = true)))
    @Test fun oneBitScanIsLeftAlone() = assertFalse(PdfTools.worthReencoding(photo.copy(bits = 1)))
    @Test fun smallImageIsLeftAlone() = assertFalse(PdfTools.worthReencoding(photo.copy(width = 200, height = 200, streamBytes = 40_000)))
    @Test fun alreadyLeanImageIsLeftAlone() =
        // Under ~0.15 bytes a pixel it's already a well-compressed JPEG; re-encoding only loses quality.
        assertFalse(PdfTools.worthReencoding(photo.copy(streamBytes = 600_000)))

    @Test fun biggerResultKeepsTheOriginal() {
        val before = ByteArray(100)
        assertSame(before, PdfTools.smaller(before, ByteArray(120)))
    }

    @Test fun smallerResultIsUsed() {
        val after = ByteArray(80)
        assertSame(after, PdfTools.smaller(ByteArray(100), after))
    }
}
