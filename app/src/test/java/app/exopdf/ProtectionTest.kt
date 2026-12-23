package app.exopdf

import app.exopdf.pdf.PdfTools
import app.exopdf.pdf.Permissions
import app.exopdf.pdf.Protection
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** A user reported that a password set in ExoPdf didn't stick: the saved file opened without asking. */
class ProtectionTest {

    @Test
    fun openPasswordIsNeededToOpenTheSavedFile() {
        val out = PdfTools.protect(PdfTools.blank(), Protection("secret", "owner", Permissions()))
        try {
            PDDocument.load(out).close()
            fail("The protected file opened without a password")
        } catch (_: InvalidPasswordException) {
            // expected
        }
        PDDocument.load(out, "secret").use { assertTrue(it.isEncrypted) }
    }

    @Test
    fun limitsAreWrittenEvenWithoutAnOpenPassword() {
        val out = PdfTools.protect(PdfTools.blank(), Protection(null, "owner", Permissions(print = false, copy = false)))
        PDDocument.load(out).use { d ->
            assertTrue(d.isEncrypted)
            val ap = d.currentAccessPermission
            assertFalse(ap.canPrint())
            assertFalse(ap.canExtractContent())
        }
    }
}
