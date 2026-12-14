package app.exopdf.pdf

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField
import java.io.ByteArrayOutputStream
import kotlin.math.max

fun PDDocument.toBytes(): ByteArray = ByteArrayOutputStream().also { save(it) }.toByteArray()

/** Decodes an image, honouring EXIF rotation, scaled so its long side is at most [maxSide]. */
fun decodeImage(cr: ContentResolver, uri: Uri, maxSide: Int = 2400): Bitmap? = runCatching {
    if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, uri)) { dec, info, _ ->
            val s = max(info.size.width, info.size.height)
            if (s > maxSide) {
                val k = maxSide.toFloat() / s
                dec.setTargetSize((info.size.width * k).toInt(), (info.size.height * k).toInt())
            }
            dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (max(opts.outWidth, opts.outHeight) / sample > maxSide) sample *= 2
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }
}.getOrNull()

/** What people may do with a protected file without the owner password. */
data class Permissions(
    val print: Boolean = true, val copy: Boolean = true, val edit: Boolean = true,
    val comment: Boolean = true, val fillForms: Boolean = true, val assemble: Boolean = true,
) {
    val any get() = !(print && copy && edit && comment && fillForms && assemble)
    fun access() = AccessPermission().apply {
        setCanPrint(print); setCanPrintFaithful(print)
        setCanExtractContent(copy); setCanExtractForAccessibility(true)
        setCanModify(edit); setCanModifyAnnotations(comment)
        setCanFillInForm(fillForms || comment); setCanAssembleDocument(assemble)
    }
    /** What is not allowed, in words; empty when everything is. */
    fun limits(): List<String> = listOfNotNull(
        "printing".takeIf { !print }, "copying text".takeIf { !copy }, "editing".takeIf { !edit },
        "comments".takeIf { !comment }, "filling forms".takeIf { !fillForms }, "changing pages".takeIf { !assemble },
    )
    companion object {
        fun of(a: AccessPermission) = Permissions(a.canPrint(), a.canExtractContent(), a.canModify(), a.canModifyAnnotations(), a.canFillInForm(), a.canAssembleDocument())
    }
}

/** A password to open the file (optional) and limits that only the owner password lifts. */
data class Protection(val openPassword: String?, val ownerPassword: String, val perms: Permissions)

data class FieldInfo(val name: String, val kind: String, val value: String, val options: List<String>, val readOnly: Boolean)

object PdfTools {

    fun blank(): ByteArray = PDDocument().use { d -> d.addPage(PDPage(PDRectangle.A4)); d.toBytes() }

    fun merge(inputs: List<ByteArray>): ByteArray {
        val m = PDFMergerUtility()
        inputs.forEach { m.addSource(it.inputStream()) }
        val out = ByteArrayOutputStream()
        m.destinationStream = out
        m.mergeDocuments(MemoryUsageSetting.setupMainMemoryOnly())
        return out.toByteArray()
    }

    /** One page per image; each page is A4 wide with the image's aspect ratio. */
    fun imagesToPdf(images: List<Bitmap>): ByteArray = PDDocument().use { d ->
        for (bmp in images) {
            val w = PDRectangle.A4.width
            val h = w * bmp.height / bmp.width
            val page = PDPage(PDRectangle(w, h))
            d.addPage(page)
            val img = JPEGFactory.createFromImage(d, bmp, 0.9f)
            PDPageContentStream(d, page).use { it.drawImage(img, 0f, 0f, w, h) }
        }
        d.toBytes()
    }

    /** Re-encodes large images as JPEG at [quality] and at most [maxSide] pixels. */
    fun compress(bytes: ByteArray, quality: Float = 0.6f, maxSide: Int = 1600): ByteArray = PDDocument.load(bytes).use { d ->
        for (page in d.pages) {
            val res = page.resources ?: continue
            for (name in res.xObjectNames.toList()) {
                val x = runCatching { res.getXObject(name) }.getOrNull() as? PDImageXObject ?: continue
                if (x.width * x.height < 300 * 300) continue
                val bmp = runCatching { x.image }.getOrNull() ?: continue
                val s = max(bmp.width, bmp.height)
                val scaled = if (s > maxSide) {
                    val k = maxSide.toFloat() / s
                    Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true)
                } else bmp
                val opaque = if (scaled.hasAlpha()) scaled.copy(Bitmap.Config.RGB_565, false) else scaled
                res.put(name, JPEGFactory.createFromImage(d, opaque, quality))
            }
        }
        d.toBytes()
    }

    fun protect(bytes: ByteArray, password: String): ByteArray = PDDocument.load(bytes).use { d ->
        val policy = StandardProtectionPolicy(password, password, AccessPermission())
        policy.encryptionKeyLength = 256
        d.protect(policy)
        d.toBytes()
    }

    fun applyProtection(d: PDDocument, p: Protection) {
        val policy = StandardProtectionPolicy(p.ownerPassword, p.openPassword.orEmpty(), p.perms.access())
        policy.encryptionKeyLength = 256
        d.protect(policy)
    }

    fun protect(bytes: ByteArray, p: Protection): ByteArray = PDDocument.load(bytes).use { d -> applyProtection(d, p); d.toBytes() }

    /** True when [password] is this file's owner password (the one that lifts its limits). */
    fun isOwnerPassword(raw: ByteArray, password: String): Boolean = runCatching {
        PDDocument.load(raw, password).use { it.currentAccessPermission.isOwnerPermission }
    }.getOrDefault(false)

    fun stripMetadata(bytes: ByteArray): ByteArray = PDDocument.load(bytes).use { d ->
        d.documentInformation = PDDocumentInformation()
        d.documentCatalog.metadata = null
        d.documentCatalog.cosObject.removeItem(COSName.PIECE_INFO)
        for (p in d.pages) p.metadata = null
        d.toBytes()
    }

    fun flattenForms(bytes: ByteArray): ByteArray = PDDocument.load(bytes).use { d ->
        d.documentCatalog.acroForm?.let { f ->
            runCatching { f.refreshAppearances() }
            f.flatten()
        }
        d.toBytes()
    }

    /** Loading is lenient and rebuilds a broken cross-reference table; saving writes a clean file. */
    fun repair(bytes: ByteArray): ByteArray = PDDocument.load(bytes).use { it.toBytes() }

    fun fields(doc: PDDocument): List<FieldInfo> {
        val form = doc.documentCatalog.acroForm ?: return emptyList()
        return form.fieldTree.mapNotNull { f: PDField ->
            when (f) {
                is PDTextField -> FieldInfo(f.fullyQualifiedName, "text", f.value ?: "", emptyList(), f.isReadOnly)
                is PDCheckBox -> FieldInfo(f.fullyQualifiedName, "check", if (f.isChecked) "on" else "", emptyList(), f.isReadOnly)
                // Buttons made by most apps (and ExoPdf) name their choices in their on-states, not in /Opt.
                is PDRadioButton -> FieldInfo(f.fullyQualifiedName, "radio", f.value?.takeIf { it != "Off" } ?: "",
                    f.exportValues.orEmpty().ifEmpty { runCatching { f.onValues.toList() }.getOrDefault(emptyList()) }, f.isReadOnly)
                is PDChoice -> FieldInfo(f.fullyQualifiedName, "choice", f.value.firstOrNull() ?: "", f.options ?: emptyList(), f.isReadOnly)
                else -> null
            }
        }.toList()
    }

    /** Returns the names of fields that could not be set. */
    fun setFields(doc: PDDocument, values: Map<String, String>): List<String> {
        val form = doc.documentCatalog.acroForm ?: return emptyList()
        val failed = ArrayList<String>()
        for ((name, v) in values) {
            val f = form.getField(name) ?: continue
            val ok = runCatching {
                when (f) {
                    is PDTextField -> f.setValue(v)
                    is PDCheckBox -> if (v.isNotEmpty()) f.check() else f.unCheck()
                    is PDRadioButton -> if (v.isNotEmpty()) f.setValue(v)
                    is PDChoice -> if (v.isNotEmpty()) f.setValue(v)
                    else -> Unit
                }
            }.isSuccess
            if (!ok) failed.add(name)
        }
        return failed
    }
}
