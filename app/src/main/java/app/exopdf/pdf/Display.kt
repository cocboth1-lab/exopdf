package app.exopdf.pdf

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationPopup
import com.tom_roush.pdfbox.util.Matrix

/**
 * Android's PdfRenderer draws page content only: comments, stamps and filled-in form fields
 * from other apps don't show. This makes a copy for the screen with their appearances drawn
 * into the pages. The saved file is never touched.
 */
object Display {

    /** True when any page has something only an annotation would draw. */
    fun needsCopy(doc: PDDocument): Boolean = (0 until doc.numberOfPages).any { i ->
        runCatching { doc.getPage(i).annotations.any { it !is PDAnnotationLink && it !is PDAnnotationPopup } }.getOrDefault(false)
    }

    /** Draws every visible annotation's appearance into its page and removes the annotations. */
    fun flatten(doc: PDDocument) {
        // Fields filled by apps that leave drawing to the viewer have no picture of their value yet.
        doc.documentCatalog.acroForm?.let { form ->
            for (f in runCatching { form.fieldTree.toList() }.getOrDefault(emptyList())) {
                if (f is com.tom_roush.pdfbox.pdmodel.interactive.form.PDTextField || f is com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice)
                    runCatching { form.refreshAppearances(listOf(f)) }
            }
        }
        for (i in 0 until doc.numberOfPages) {
            val page = doc.getPage(i)
            val annots = runCatching { page.annotations }.getOrNull() ?: continue
            if (annots.isEmpty()) continue
            val drawable = annots.filter { a ->
                a !is PDAnnotationPopup && !a.isHidden && !a.isNoView && a.rectangle != null
            }
            if (drawable.isNotEmpty()) PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                for (a in drawable) {
                    val ap = runCatching { a.normalAppearanceStream }.getOrNull() ?: continue
                    val bbox = ap.bBox ?: continue
                    if (bbox.width <= 0f || bbox.height <= 0f) continue
                    val rect = a.rectangle
                    // Map the appearance box (after its own matrix) onto the annotation rectangle.
                    val m = ap.matrix
                    val pts = listOf(
                        m.transformPoint(bbox.lowerLeftX, bbox.lowerLeftY), m.transformPoint(bbox.upperRightX, bbox.lowerLeftY),
                        m.transformPoint(bbox.lowerLeftX, bbox.upperRightY), m.transformPoint(bbox.upperRightX, bbox.upperRightY),
                    )
                    val x0 = pts.minOf { it.x }; val y0 = pts.minOf { it.y }
                    val w = pts.maxOf { it.x } - x0; val h = pts.maxOf { it.y } - y0
                    if (w <= 0f || h <= 0f) continue
                    val sx = rect.width / w; val sy = rect.height / h
                    runCatching {
                        cs.saveGraphicsState()
                        cs.transform(Matrix(sx, 0f, 0f, sy, rect.lowerLeftX - x0 * sx, rect.lowerLeftY - y0 * sy))
                        cs.drawForm(ap)
                        cs.restoreGraphicsState()
                    }
                }
            }
            page.cosObject.removeItem(COSName.ANNOTS)
        }
    }
}
