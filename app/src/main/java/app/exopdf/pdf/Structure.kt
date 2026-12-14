package app.exopdf.pdf

import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PageMode
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionGoTo
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDBorderStyleDictionary
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDCheckBox
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDChoice
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDRadioButton
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDSignatureField
import com.tom_roush.pdfbox.pdmodel.interactive.form.PDTerminalField
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** A bookmark in reading order. [level] 0 is the top; [page] is 0-based, -1 when it points nowhere. */
data class Bookmark(val title: String, val page: Int, val level: Int)

/** A clickable area. [target] is a web address, or "page:N" with N 0-based. */
data class LinkInfo(val rect: NRect, val target: String, val annot: Int) {
    val page: Int? get() = target.removePrefix("page:").toIntOrNull()?.takeIf { target.startsWith("page:") }
}

enum class NewField(val label: String) {
    TEXT("Text field"), CHECK("Tick box"), RADIO("Radio button"), DROPDOWN("List"), DATE("Date"), SIGNATURE("Signature")
}

/** A form field's box on one page. [annot] is its index in the page's annotation list. */
data class FieldBox(val name: String, val kind: String, val rect: NRect, val value: String, val annot: Int)

/** Bookmarks, links and form fields. */
object Structure {

    // ------------------------------------------------------------------ geometry

    /** A normalized display rectangle as a PDF rectangle in user space. */
    fun userRect(g: PageGeometry, r: NRect): PDRectangle {
        val pts = listOf(g.toUser(r.l, r.t), g.toUser(r.r, r.t), g.toUser(r.l, r.b), g.toUser(r.r, r.b))
        val l = pts.minOf { it.first }; val b = pts.minOf { it.second }
        val rr = pts.maxOf { it.first }; val t = pts.maxOf { it.second }
        return PDRectangle(l, b, rr - l, t - b)
    }

    fun displayRect(g: PageGeometry, r: PDRectangle): NRect = g.rectToDisplay(r.lowerLeftX, r.lowerLeftY, r.upperRightX, r.upperRightY)

    /** Size of [r] as the page shows it, in points (width, height). */
    private fun shownSize(g: PageGeometry, r: NRect) = (r.w * g.displayW) to (r.h * g.displayH)

    // ------------------------------------------------------------------ bookmarks

    fun bookmarks(doc: PDDocument): List<Bookmark> {
        val out = ArrayList<Bookmark>()
        val outline = doc.documentCatalog.documentOutline ?: return out
        val seen = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())
        fun walk(node: PDOutlineNode, level: Int) {
            var item: PDOutlineItem? = node.firstChild
            while (item != null && out.size < 5000 && seen.add(item.cosObject)) {
                val page = runCatching { item.findDestinationPage(doc)?.let { doc.pages.indexOf(it) } }.getOrNull() ?: -1
                out.add(Bookmark(item.title?.trim().orEmpty(), page, level))
                if (level < 16) walk(item, level + 1)
                item = item.nextSibling
            }
        }
        walk(outline, 0)
        return out
    }

    /** Replaces every bookmark with [marks]. A level can be at most one deeper than the one before it. */
    fun setBookmarks(doc: PDDocument, marks: List<Bookmark>) {
        val cat = doc.documentCatalog
        if (marks.isEmpty()) { cat.documentOutline = null; return }
        val outline = PDDocumentOutline()
        cat.documentOutline = outline
        val stack = arrayListOf<PDOutlineNode>(outline)
        val withKids = ArrayList<PDOutlineItem>()
        for (b in marks) {
            val item = PDOutlineItem()
            item.title = b.title.ifBlank { "Untitled" }
            val dest = PDPageFitDestination()
            dest.page = doc.getPage(b.page.coerceIn(0, doc.numberOfPages - 1))
            item.destination = dest
            val level = b.level.coerceIn(0, stack.size - 1)
            while (stack.size > level + 1) stack.removeAt(stack.size - 1)
            val parent = stack.last()
            parent.addLast(item)
            if (parent is PDOutlineItem && parent !in withKids) withKids.add(parent)
            stack.add(item)
        }
        withKids.forEach { runCatching { it.openNode() } }
        cat.pageMode = PageMode.USE_OUTLINES
    }

    /** Suggests bookmarks from headings: lines set clearly larger than the body text. */
    fun headings(doc: PDDocument): List<Bookmark> {
        data class Line(val page: Int, val y: Float, val size: Float, val text: String)
        val lines = ArrayList<Line>()
        val weights = HashMap<Float, Int>()
        for (i in 0 until doc.numberOfPages) {
            val g = doc.getPage(i).geometry()
            val blocks = runCatching { TextRuns.blocks(TextRuns.extract(doc, i, g), g.displayW) }.getOrDefault(emptyList())
            for (b in blocks) {
                if (b.invisible) continue
                val size = round(b.effSize * 2f) / 2f
                weights[size] = (weights[size] ?: 0) + b.text.length
                lines.add(Line(i, b.bounds.t * g.displayH, size, b.text.trim()))
            }
        }
        if (weights.isEmpty()) return emptyList()
        val body = weights.maxByOrNull { it.value }!!.key
        val heads = lines.filter { it.size >= body * 1.2f && it.size >= body + 1.5f && it.text.length in 3..90 && it.text.any(Char::isLetter) }
            .sortedWith(compareBy({ it.page }, { it.y }))
        val joined = ArrayList<Line>()
        for (h in heads) {
            val p = joined.lastOrNull()
            if (p != null && p.page == h.page && abs(p.size - h.size) < 0.6f && h.y > p.y && h.y - p.y < h.size * 1.6f) joined[joined.size - 1] = p.copy(y = h.y, text = p.text + " " + h.text)
            else joined.add(h)
        }
        val sizes = joined.map { it.size }.distinct().sortedDescending()
        val out = ArrayList<Bookmark>()
        for (h in joined.take(400)) out.add(Bookmark(h.text, h.page, if (sizes.indexOf(h.size) > 0 && out.isNotEmpty()) 1 else 0))
        return out
    }

    // ------------------------------------------------------------------ links

    fun links(doc: PDDocument, pageIndex: Int): List<LinkInfo> {
        val page = doc.getPage(pageIndex)
        val g = page.geometry()
        val out = ArrayList<LinkInfo>()
        runCatching { page.annotations }.getOrDefault(emptyList()).forEachIndexed { i, a ->
            if (a !is PDAnnotationLink) return@forEachIndexed
            val target = runCatching {
                when (val act = a.action) {
                    is PDActionURI -> act.uri
                    is PDActionGoTo -> pageOfDest(doc, act.destination)?.let { "page:$it" }
                    else -> pageOfDest(doc, a.destination)?.let { "page:$it" }
                }
            }.getOrNull() ?: return@forEachIndexed
            out.add(LinkInfo(displayRect(g, a.rectangle ?: return@forEachIndexed), target, i))
        }
        return out
    }

    private fun pageOfDest(doc: PDDocument, d: Any?): Int? = when (d) {
        is PDPageDestination -> d.page?.let { doc.pages.indexOf(it) }?.takeIf { it >= 0 } ?: d.pageNumber.takeIf { it >= 0 }
        is PDNamedDestination -> doc.documentCatalog.findNamedDestinationPage(d)?.let { pageOfDest(doc, it) }
        else -> null
    }

    /** Adds a clickable area that opens [url], or goes to page [target] (0-based) when [url] is null. */
    fun addLink(doc: PDDocument, pageIndex: Int, r: NRect, url: String?, target: Int) {
        val page = doc.getPage(pageIndex)
        val link = PDAnnotationLink()
        link.rectangle = userRect(page.geometry(), r)
        link.borderStyle = PDBorderStyleDictionary().apply { width = 0f }
        link.isPrinted = true
        if (url != null) link.action = PDActionURI().apply { uri = url }
        else link.destination = PDPageFitDestination().apply { this.page = doc.getPage(target.coerceIn(0, doc.numberOfPages - 1)) }
        annots(page).add(link.cosObject)
    }

    fun removeAnnot(doc: PDDocument, pageIndex: Int, annot: Int) {
        val arr = doc.getPage(pageIndex).cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return
        if (annot in 0 until arr.size()) arr.remove(annot)
    }

    private fun annots(page: PDPage): COSArray {
        val d = page.cosObject
        (d.getDictionaryObject(COSName.ANNOTS) as? COSArray)?.let { return it }
        return COSArray().also { d.setItem(COSName.ANNOTS, it) }
    }

    // ------------------------------------------------------------------ form fields

    private val HELV = COSName.getPDFName("Helv")
    private val ZADB = COSName.getPDFName("ZaDb")
    private val OFF = COSName.getPDFName("Off")

    private fun stdFont(name: String) = COSDictionary().apply {
        setItem(COSName.TYPE, COSName.FONT)
        setItem(COSName.SUBTYPE, COSName.TYPE1)
        setItem(COSName.BASE_FONT, COSName.getPDFName(name))
        if (name == "Helvetica") setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING)
    }

    private fun acroForm(doc: PDDocument): COSDictionary {
        val cat = doc.documentCatalog.cosObject
        val af = cat.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary ?: COSDictionary().also { cat.setItem(COSName.ACRO_FORM, it) }
        if (af.getDictionaryObject(COSName.FIELDS) !is COSArray) af.setItem(COSName.FIELDS, COSArray())
        val dr = af.getDictionaryObject(COSName.DR) as? COSDictionary ?: COSDictionary().also { af.setItem(COSName.DR, it) }
        val fonts = dr.getDictionaryObject(COSName.FONT) as? COSDictionary ?: COSDictionary().also { dr.setItem(COSName.FONT, it) }
        if (fonts.getDictionaryObject(HELV) == null) fonts.setItem(HELV, stdFont("Helvetica"))
        if (fonts.getDictionaryObject(ZADB) == null) fonts.setItem(ZADB, stdFont("ZapfDingbats"))
        if (af.getDictionaryObject(COSName.DA) == null) af.setString(COSName.DA, "/Helv 0 Tf 0 g")
        // Ask viewers to draw fields themselves, so typed values always show.
        af.setBoolean(COSName.NEED_APPEARANCES, true)
        return af
    }

    private fun f(v: Float) = String.format(Locale.US, "%.3f", v).trimEnd('0').trimEnd('.')

    private fun appearance(doc: PDDocument, w: Float, h: Float, content: String, font: COSBase? = null): COSStream {
        val s = doc.document.createCOSStream()
        s.setItem(COSName.TYPE, COSName.XOBJECT)
        s.setItem(COSName.SUBTYPE, COSName.FORM)
        s.setItem(COSName.BBOX, PDRectangle(0f, 0f, w, h).cosArray)
        val res = COSDictionary()
        if (font != null) res.setItem(COSName.FONT, COSDictionary().apply { setItem(HELV, font) })
        s.setItem(COSName.RESOURCES, res)
        s.createOutputStream().use { it.write(content.toByteArray(Charsets.ISO_8859_1)) }
        return s
    }

    private fun box(w: Float, h: Float, fill: Boolean = true) =
        (if (fill) "q 1 1 1 rg 0 0 ${f(w)} ${f(h)} re f Q " else "") + "q 0.55 0.6 0.7 RG 0.8 w 0.4 0.4 ${f(w - 0.8f)} ${f(h - 0.8f)} re S Q "

    private fun circle(cx: Float, cy: Float, r: Float): String {
        val k = 0.5523f * r
        return "${f(cx + r)} ${f(cy)} m ${f(cx + r)} ${f(cy + k)} ${f(cx + k)} ${f(cy + r)} ${f(cx)} ${f(cy + r)} c " +
            "${f(cx - k)} ${f(cy + r)} ${f(cx - r)} ${f(cy + k)} ${f(cx - r)} ${f(cy)} c " +
            "${f(cx - r)} ${f(cy - k)} ${f(cx - k)} ${f(cy - r)} ${f(cx)} ${f(cy - r)} c " +
            "${f(cx + k)} ${f(cy - r)} ${f(cx + r)} ${f(cy - k)} ${f(cx + r)} ${f(cy)} c "
    }

    private fun deref(b: COSBase?): COSBase? = if (b is COSObject) b.getObject() else b

    private fun allFields(arr: COSArray?, depth: Int = 0): List<COSDictionary> {
        if (arr == null || depth > 12) return emptyList()
        val out = ArrayList<COSDictionary>()
        for (i in 0 until arr.size()) {
            val d = deref(arr.get(i)) as? COSDictionary ?: continue
            out.add(d)
            out.addAll(allFields(d.getDictionaryObject(COSName.KIDS) as? COSArray, depth + 1))
        }
        return out
    }

    private fun uniqueName(af: COSDictionary, stem: String): String {
        val used = allFields(af.getDictionaryObject(COSName.FIELDS) as? COSArray).mapNotNull { it.getString(COSName.T)?.lowercase() }.toSet()
        if (stem.lowercase() !in used) return stem
        var i = 2
        while ("$stem $i".lowercase() in used) i++
        return "$stem $i"
    }

    /** Group names of radio buttons already on the form. */
    fun radioGroups(doc: PDDocument): List<String> {
        val af = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary ?: return emptyList()
        return allFields(af.getDictionaryObject(COSName.FIELDS) as? COSArray)
            .filter { it.getCOSName(COSName.FT) == COSName.BTN && (it.getInt(COSName.FF, 0) and 32768) != 0 }
            .mapNotNull { it.getString(COSName.T) }.distinct()
    }

    fun fieldNames(doc: PDDocument): Set<String> {
        val af = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary ?: return emptySet()
        return allFields(af.getDictionaryObject(COSName.FIELDS) as? COSArray).mapNotNull { it.getString(COSName.T) }.toSet()
    }

    private fun js(script: String) = COSDictionary().apply {
        setItem(COSName.S, COSName.JAVA_SCRIPT)
        setString(COSName.JS, script)
    }

    /**
     * Creates a fillable field in [r] (normalized display space) on [pageIndex] and returns its final name.
     * For radio buttons [name] is the group and [value] this button's choice.
     */
    fun addField(
        doc: PDDocument, pageIndex: Int, r: NRect, kind: NewField, name: String,
        value: String = "", options: List<String> = emptyList(), dateFormat: String = "dd/mm/yyyy",
    ): String {
        val page = doc.getPage(pageIndex)
        val g = page.geometry()
        val rect = userRect(g, r)
        // Appearances are drawn upright on the page as shown; /MK /R turns them for rotated pages.
        val (w, h) = shownSize(g, r)
        val af = acroForm(doc)
        val fields = af.getDictionaryObject(COSName.FIELDS) as COSArray
        val helv = ((af.getDictionaryObject(COSName.DR) as COSDictionary).getDictionaryObject(COSName.FONT) as COSDictionary).getItem(HELV)
        val widget = COSDictionary()
        widget.setItem(COSName.TYPE, COSName.ANNOT)
        widget.setItem(COSName.SUBTYPE, COSName.WIDGET)
        widget.setItem(COSName.RECT, rect.cosArray)
        widget.setInt(COSName.F, 4)
        widget.setItem(COSName.P, page.cosObject)
        val mk = COSDictionary()
        mk.setItem(COSName.BC, floats(0.55f, 0.6f, 0.7f))
        if (g.rotation != 0) mk.setInt(COSName.R, g.rotation)
        widget.setItem(COSName.MK, mk)
        widget.setItem(COSName.BS, COSDictionary().apply { setInt(COSName.W, 1); setItem(COSName.S, COSName.S) })
        val ap = COSDictionary()
        widget.setItem(COSName.AP, ap)
        var finalName = name
        when (kind) {
            NewField.TEXT, NewField.DATE -> {
                finalName = uniqueName(af, name)
                widget.setItem(COSName.FT, COSName.TX)
                widget.setString(COSName.T, finalName)
                widget.setString(COSName.DA, "/Helv ${f(if (h > 34f) 11f else (h * 0.6f).coerceIn(6f, 12f))} Tf 0 g")
                if (h > 34f && kind == NewField.TEXT) widget.setInt(COSName.FF, 4096)
                mk.setItem(COSName.BG, floats(1f, 1f, 1f))
                ap.setItem(COSName.N, appearance(doc, w, h, box(w, h)))
                if (kind == NewField.DATE) {
                    widget.setString(COSName.TU, "Date ($dateFormat)")
                    widget.setItem(COSName.AA, COSDictionary().apply {
                        setItem(COSName.F, js("AFDate_FormatEx(\"$dateFormat\");"))
                        setItem(COSName.K, js("AFDate_KeystrokeEx(\"$dateFormat\");"))
                    })
                }
                fields.add(widget)
            }
            NewField.CHECK -> {
                finalName = uniqueName(af, name)
                widget.setItem(COSName.FT, COSName.BTN)
                widget.setString(COSName.T, finalName)
                widget.setItem(COSName.V, OFF)
                widget.setItem(COSName.AS, OFF)
                widget.setString(COSName.DA, "/ZaDb 0 Tf 0 g")
                mk.setString(COSName.CA, "4")
                val s = min(w, h)
                val tick = "q 0.1 0.13 0.2 RG ${f(max(1f, s / 10f))} w 1 J 1 j ${f(w / 2 - s * 0.3f)} ${f(h / 2)} m ${f(w / 2 - s * 0.08f)} ${f(h / 2 - s * 0.22f)} l ${f(w / 2 + s * 0.32f)} ${f(h / 2 + s * 0.26f)} l S Q"
                ap.setItem(COSName.N, COSDictionary().apply {
                    setItem(COSName.getPDFName("Yes"), appearance(doc, w, h, box(w, h) + tick))
                    setItem(OFF, appearance(doc, w, h, box(w, h)))
                })
                fields.add(widget)
            }
            NewField.RADIO -> {
                val choice = value.ifBlank { "Choice" }
                var key = choice.filter { it.isLetterOrDigit() }.ifEmpty { "Choice" }
                var parent = allFields(fields).firstOrNull {
                    it.getString(COSName.T) == name && it.getCOSName(COSName.FT) == COSName.BTN && (it.getInt(COSName.FF, 0) and 32768) != 0
                }
                if (parent == null) {
                    parent = COSDictionary().apply {
                        setItem(COSName.FT, COSName.BTN)
                        setInt(COSName.FF, 49152)
                        setString(COSName.T, uniqueName(af, name))
                        setItem(COSName.V, OFF)
                        setItem(COSName.KIDS, COSArray())
                    }
                    fields.add(parent)
                }
                finalName = parent.getString(COSName.T) ?: name
                val kids = parent.getDictionaryObject(COSName.KIDS) as COSArray
                val taken = allFields(kids).mapNotNull { k ->
                    ((k.getDictionaryObject(COSName.AP) as? COSDictionary)?.getDictionaryObject(COSName.N) as? COSDictionary)?.keySet()?.firstOrNull { it != OFF }?.name
                }.toSet()
                val base = key
                var i = 2
                while (key in taken) key = base + i++
                widget.setItem(COSName.PARENT, parent)
                widget.setItem(COSName.AS, OFF)
                widget.setString(COSName.DA, "/ZaDb 0 Tf 0 g")
                mk.setString(COSName.CA, "l")
                val rad = min(w, h) / 2 - 0.8f
                val ring = "q 1 1 1 rg ${circle(w / 2, h / 2, rad)}f Q q 0.55 0.6 0.7 RG 0.8 w ${circle(w / 2, h / 2, rad)}S Q "
                ap.setItem(COSName.N, COSDictionary().apply {
                    setItem(COSName.getPDFName(key), appearance(doc, w, h, ring + "q 0.1 0.13 0.2 rg ${circle(w / 2, h / 2, rad * 0.5f)}f Q"))
                    setItem(OFF, appearance(doc, w, h, ring))
                })
                kids.add(widget)
            }
            NewField.DROPDOWN -> {
                finalName = uniqueName(af, name)
                widget.setItem(COSName.FT, COSName.CH)
                widget.setString(COSName.T, finalName)
                widget.setInt(COSName.FF, 131072)
                widget.setString(COSName.DA, "/Helv ${f((h * 0.6f).coerceIn(6f, 12f))} Tf 0 g")
                widget.setItem(COSName.OPT, COSArray().apply { options.forEach { add(COSString(it)) } })
                mk.setItem(COSName.BG, floats(1f, 1f, 1f))
                val arrow = "q 0.45 0.5 0.6 rg ${f(w - h * 0.75f)} ${f(h * 0.6f)} m ${f(w - h * 0.25f)} ${f(h * 0.6f)} l ${f(w - h * 0.5f)} ${f(h * 0.35f)} l f Q"
                ap.setItem(COSName.N, appearance(doc, w, h, box(w, h) + arrow))
                fields.add(widget)
            }
            NewField.SIGNATURE -> {
                finalName = uniqueName(af, name)
                widget.setItem(COSName.FT, COSName.SIG)
                widget.setString(COSName.T, finalName)
                val fs = (h * 0.3f).coerceIn(6f, 10f)
                val label = "q 0.97 0.97 1 rg 0 0 ${f(w)} ${f(h)} re f Q q 0.55 0.6 0.7 RG 0.8 w [3 2] 0 d 0.4 0.4 ${f(w - 0.8f)} ${f(h - 0.8f)} re S Q " +
                    "q 0.45 0.5 0.6 rg BT /Helv ${f(fs)} Tf 4 ${f(max(2f, fs * 0.5f))} Td (Sign here) Tj ET Q"
                ap.setItem(COSName.N, appearance(doc, w, h, label, helv))
                fields.add(widget)
            }
        }
        // Appearance streams are drawn upright; for turned pages the matrix turns them with the page.
        if (g.rotation != 0) {
            fun fix(s: COSBase?) {
                val st = deref(s) as? COSStream ?: return
                val m = when (g.rotation) {
                    90 -> floats(0f, 1f, -1f, 0f, h, 0f)
                    180 -> floats(-1f, 0f, 0f, -1f, w, h)
                    else -> floats(0f, -1f, 1f, 0f, 0f, w)
                }
                st.setItem(COSName.MATRIX, m)
            }
            when (val n = ap.getDictionaryObject(COSName.N)) {
                is COSStream -> fix(n)
                is COSDictionary -> n.keySet().forEach { fix(n.getItem(it)) }
            }
        }
        annots(page).add(widget)
        return finalName
    }

    private fun floats(vararg v: Float) = COSArray().apply { v.forEach { add(COSFloat(it)) } }

    private fun fieldOf(widget: COSDictionary): COSDictionary =
        if (widget.getItem(COSName.T) != null) widget else (widget.getDictionaryObject(COSName.PARENT) as? COSDictionary ?: widget)

    private fun inherited(d: COSDictionary, key: COSName): COSBase? {
        var cur: COSDictionary? = d
        var depth = 0
        while (cur != null && depth++ < 12) {
            cur.getDictionaryObject(key)?.let { return it }
            cur = cur.getDictionaryObject(COSName.PARENT) as? COSDictionary
        }
        return null
    }

    private fun widgetAt(doc: PDDocument, pageIndex: Int, annot: Int): COSDictionary? {
        val arr = doc.getPage(pageIndex).cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return null
        if (annot !in 0 until arr.size()) return null
        return (deref(arr.get(annot)) as? COSDictionary)?.takeIf { it.getCOSName(COSName.SUBTYPE) == COSName.WIDGET }
    }

    /** Form fields on one page, with the box each one occupies. */
    fun fieldBoxes(doc: PDDocument, pageIndex: Int): List<FieldBox> {
        val page = doc.getPage(pageIndex)
        val g = page.geometry()
        val arr = page.cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return emptyList()
        val out = ArrayList<FieldBox>()
        for (i in 0 until arr.size()) {
            val w = deref(arr.get(i)) as? COSDictionary ?: continue
            if (w.getCOSName(COSName.SUBTYPE) != COSName.WIDGET) continue
            val rectArr = w.getDictionaryObject(COSName.RECT) as? COSArray ?: continue
            val rect = runCatching { PDRectangle(rectArr) }.getOrNull() ?: continue
            val field = fieldOf(w)
            val ft = inherited(w, COSName.FT) as? COSName
            val ff = (inherited(w, COSName.FF) as? com.tom_roush.pdfbox.cos.COSNumber)?.intValue() ?: 0
            val kind = when (ft) {
                COSName.TX -> "text"
                COSName.CH -> "choice"
                COSName.SIG -> "signature"
                COSName.BTN -> when { ff and 65536 != 0 -> "button"; ff and 32768 != 0 -> "radio"; else -> "check" }
                else -> "field"
            }
            val v = inherited(w, COSName.V)
            val value = when (kind) {
                "check", "radio" -> (w.getDictionaryObject(COSName.AS) as? COSName)?.name?.takeIf { it != "Off" } ?: ""
                else -> when (v) { is COSString -> v.string; is COSName -> v.name; is COSArray -> (v.getObject(0) as? COSString)?.string ?: ""; else -> "" }
            }
            out.add(FieldBox(field.getString(COSName.T) ?: "", kind, displayRect(g, rect), value, i))
        }
        return out
    }

    /** Moves a field by a display-space offset (0..1 of the page). */
    fun moveField(doc: PDDocument, pageIndex: Int, annot: Int, dxN: Float, dyN: Float) {
        val w = widgetAt(doc, pageIndex, annot) ?: error("That field couldn't be found")
        val g = doc.getPage(pageIndex).geometry()
        val (x0, y0) = g.toUser(0f, 0f)
        val (x1, y1) = g.toUser(dxN, dyN)
        val r = PDRectangle(w.getDictionaryObject(COSName.RECT) as COSArray)
        w.setItem(COSName.RECT, PDRectangle(r.lowerLeftX + x1 - x0, r.lowerLeftY + y1 - y0, r.width, r.height).cosArray)
    }

    fun renameField(doc: PDDocument, pageIndex: Int, annot: Int, newName: String): String {
        val w = widgetAt(doc, pageIndex, annot) ?: error("That field couldn't be found")
        val field = fieldOf(w)
        val af = acroForm(doc)
        val cur = field.getString(COSName.T)
        val name = if (cur.equals(newName, ignoreCase = true)) newName else uniqueName(af, newName)
        field.setString(COSName.T, name)
        return name
    }

    fun deleteField(doc: PDDocument, pageIndex: Int, annot: Int) {
        val arr = doc.getPage(pageIndex).cosObject.getDictionaryObject(COSName.ANNOTS) as? COSArray ?: return
        val w = widgetAt(doc, pageIndex, annot) ?: error("That field couldn't be found")
        arr.remove(annot)
        fun drop(list: COSArray?, d: COSDictionary) {
            list ?: return
            for (i in list.size() - 1 downTo 0) if (deref(list.get(i)) === d) list.remove(i)
        }
        val af = acroForm(doc)
        val parent = if (w.getItem(COSName.T) == null) w.getDictionaryObject(COSName.PARENT) as? COSDictionary else null
        if (parent != null) {
            val kids = parent.getDictionaryObject(COSName.KIDS) as? COSArray
            drop(kids, w)
            if (kids == null || kids.size() == 0) drop(af.getDictionaryObject(COSName.FIELDS) as? COSArray, parent)
        } else drop(af.getDictionaryObject(COSName.FIELDS) as? COSArray, w)
    }

    /** Clears every answer: text emptied, ticks and radio choices off. */
    fun resetForm(doc: PDDocument): Int {
        val af = doc.documentCatalog.cosObject.getDictionaryObject(COSName.ACRO_FORM) as? COSDictionary ?: return 0
        var n = 0
        for (d in allFields(af.getDictionaryObject(COSName.FIELDS) as? COSArray)) {
            val ft = inherited(d, COSName.FT)
            if (d.getItem(COSName.V) != null) {
                if (ft == COSName.BTN) d.setItem(COSName.V, OFF) else d.removeItem(COSName.V)
                n++
            }
            if (d.getItem(COSName.AS) != null) d.setItem(COSName.AS, OFF)
        }
        af.setBoolean(COSName.NEED_APPEARANCES, true)
        return n
    }

    /** Field names and answers, one row per field: (name, answer, page 1-based). */
    fun formData(doc: PDDocument): List<Triple<String, String, Int>> {
        val form = doc.documentCatalog.acroForm ?: return emptyList()
        val rows = ArrayList<Triple<String, String, Int>>()
        for (field in form.fieldTree) {
            if (field !is PDTerminalField) continue
            val page = runCatching {
                field.widgets.firstOrNull()?.let { w ->
                    w.page?.let { doc.pages.indexOf(it) } ?: (0 until doc.numberOfPages).firstOrNull { i -> doc.getPage(i).annotations.any { it.cosObject === w.cosObject } }
                }
            }.getOrNull() ?: -1
            val value = runCatching {
                when (field) {
                    is PDCheckBox -> if (field.isChecked) "Yes" else "No"
                    is PDRadioButton -> field.value.takeIf { it != "Off" } ?: ""
                    is PDChoice -> field.value.joinToString(", ")
                    is PDSignatureField -> if (field.signature != null) "Signed" else ""
                    else -> field.valueAsString ?: ""
                }
            }.getOrDefault("")
            rows.add(Triple(field.fullyQualifiedName ?: "", value, page + 1))
        }
        return rows
    }
}
