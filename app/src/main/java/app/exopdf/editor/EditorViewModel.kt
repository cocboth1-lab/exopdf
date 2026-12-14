package app.exopdf.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.exopdf.data.Store
import app.exopdf.data.displayName
import app.exopdf.pdf.Baker
import app.exopdf.pdf.Bookmark
import app.exopdf.pdf.Display
import app.exopdf.pdf.FieldBox
import app.exopdf.pdf.Find
import app.exopdf.pdf.FindHit
import app.exopdf.pdf.FindOptions
import app.exopdf.pdf.HeaderFooter
import app.exopdf.pdf.LinkInfo
import app.exopdf.pdf.MarkKind
import app.exopdf.pdf.MarkObj
import app.exopdf.pdf.NewField
import app.exopdf.pdf.NoteObj
import app.exopdf.pdf.PageOps
import app.exopdf.pdf.PaperSize
import app.exopdf.pdf.Permissions
import app.exopdf.pdf.Prims
import app.exopdf.pdf.Protection
import app.exopdf.pdf.StampObj
import app.exopdf.pdf.Structure
import app.exopdf.pdf.Watermark
import app.exopdf.pdf.mapped
import app.exopdf.data.SavedStamp
import app.exopdf.pdf.ExoFonts
import app.exopdf.pdf.FieldInfo
import app.exopdf.pdf.FontKind
import app.exopdf.pdf.ImageObj
import app.exopdf.pdf.InkKind
import app.exopdf.pdf.InkObj
import app.exopdf.pdf.NRect
import app.exopdf.pdf.Ocr
import app.exopdf.pdf.OcrLine
import app.exopdf.pdf.Paragraph
import app.exopdf.pdf.ShapeObj
import app.exopdf.pdf.TextEdit
import app.exopdf.pdf.PageGeometry
import app.exopdf.pdf.PageObject
import app.exopdf.pdf.PdfTools
import app.exopdf.pdf.ShapeKind
import app.exopdf.pdf.TextAlign
import app.exopdf.pdf.TextBlock
import app.exopdf.pdf.TextObj
import app.exopdf.pdf.TextRuns
import app.exopdf.pdf.decodeImage
import app.exopdf.pdf.geometry
import app.exopdf.pdf.newId
import app.exopdf.pdf.toBytes
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.rendering.PDFRenderer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

enum class Mode(val label: String) { EDIT("Edit content"), ANNOTATE("Annotate"), FILL("Fill & sign"), FORMS("Forms"), PAGES("Pages") }

enum class Tool(val label: String) {
    SELECT("Select"), TEXT("Text"), IMAGE("Image"), SHAPE("Shape"), LINK("Link"), CROP("Crop"), REDACT("Redact"),
    MARKUP("Mark text"), DRAW("Draw"), MARKER("Marker"), NOTE("Text box"), CALLOUT("Callout"), STAMP("Stamp"),
    SIGN("Sign"), FIELDS("Fields"),
    F_TEXT("Text field"), F_CHECK("Tick box"), F_RADIO("Radio"), F_LIST("List"), F_DATE("Date"), F_SIGN("Signature"),
    /** Not on a rail: picked from the menu. */
    SNAP("Snapshot");

    val newField: NewField? get() = when (this) {
        F_TEXT -> NewField.TEXT; F_CHECK -> NewField.CHECK; F_RADIO -> NewField.RADIO
        F_LIST -> NewField.DROPDOWN; F_DATE -> NewField.DATE; F_SIGN -> NewField.SIGNATURE
        else -> null
    }
    /** Tools that drag out an area which the screen then asks about. */
    val picksArea get() = this == LINK || this == CROP || this == SNAP || newField != null
}

fun Mode.tools(): List<Tool> = when (this) {
    Mode.EDIT -> listOf(Tool.SELECT, Tool.TEXT, Tool.IMAGE, Tool.SHAPE, Tool.LINK, Tool.CROP, Tool.REDACT)
    Mode.ANNOTATE -> listOf(Tool.SELECT, Tool.MARKUP, Tool.DRAW, Tool.MARKER, Tool.NOTE, Tool.CALLOUT, Tool.STAMP, Tool.SHAPE, Tool.TEXT)
    Mode.FILL -> listOf(Tool.SELECT, Tool.TEXT, Tool.SIGN, Tool.FIELDS)
    Mode.FORMS -> listOf(Tool.SELECT, Tool.F_TEXT, Tool.F_CHECK, Tool.F_RADIO, Tool.F_LIST, Tool.F_DATE, Tool.F_SIGN)
    Mode.PAGES -> emptyList()
}

sealed interface Sel {
    data class Obj(val id: Long) : Sel
    /** One line of the document's own text. */
    data class Block(val index: Int) : Sel
    /** A paragraph of the document's own text. */
    data class Para(val index: Int) : Sel
    /** A line recognized on a scanned page. */
    data class Ocr(val index: Int) : Sel
    /** A link on the page (index into [EditorViewModel.links]). */
    data class Link(val index: Int) : Sel
    /** A form field on the page (index into [EditorViewModel.fieldBoxes]). */
    data class Field(val index: Int) : Sel
}

/** Original text the user picked: one line or a whole paragraph. */
data class TextTarget(val text: String, val bounds: NRect, val head: TextBlock, val lineCount: Int, val isPara: Boolean)

sealed interface EditorSource {
    data class Open(val uri: Uri) : EditorSource
    data object Blank : EditorSource
}

/** Something to open straight away: a tool from the Tools tab. */
enum class StartAction { NONE, FIELDS, PROPERTIES, SOURCE, REDACT, OCR, FIND, BOOKMARKS, LINKS, STAMPS, COMMENTS, FORMS, HEADER, BATES, WATERMARK, BACKGROUND, CROP, RESIZE, PROTECT }

data class DocProps(val title: String, val author: String, val subject: String, val keywords: String, val producer: String)

private data class Snap(val bytes: ByteArray, val pageIds: List<Long>, val overlays: Map<Long, List<PageObject>>, val ocr: Map<Long, List<OcrLine>>)

class EditorViewModel(
    app: Application,
    val source: EditorSource,
    val startAction: StartAction,
) : AndroidViewModel(app) {

    private val ctx get() = getApplication<Application>()
    private val store = Store.get(app)
    private val pdf = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private var pd: PDDocument? = null
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var bytes = ByteArray(0)
    private val workDir = File(app.cacheDir, "work").apply { mkdirs() }
    private val workFile = File(workDir, "doc-${System.nanoTime()}.pdf")
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // ------------------------------------------------------------------ UI state
    var loading by mutableStateOf(true); private set
    var error by mutableStateOf<String?>(null); private set
    var needsPassword by mutableStateOf(false); private set
    var title by mutableStateOf(""); private set
    var docUri by mutableStateOf<Uri?>(null); private set
    var version by mutableIntStateOf(0); private set
    var pageIds by mutableStateOf(listOf<Long>()); private set
    var geoms by mutableStateOf(listOf<PageGeometry>()); private set
    var overlays by mutableStateOf(mapOf<Long, List<PageObject>>()); private set
    var current by mutableIntStateOf(0); private set
    var mode by mutableStateOf(Mode.EDIT); private set
    var tool by mutableStateOf(Tool.SELECT)
    var selection by mutableStateOf<Sel?>(null); private set
    var blocks by mutableStateOf<List<TextBlock>>(emptyList()); private set
    var paras by mutableStateOf<List<Paragraph>>(emptyList()); private set
    private var blocksFor by mutableStateOf(-1 to -1)
    /** Recognized lines per page id. */
    var ocr by mutableStateOf(mapOf<Long, List<OcrLine>>()); private set
    var ocrRunning by mutableStateOf(setOf<Long>()); private set
    /** The line the user last tapped, so a paragraph selection can narrow to it. */
    private var tappedBlock = -1
    var dirty by mutableStateOf(false); private set
    var busy by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null)
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    private var password: String? = null
    /** The file as it was read, to check an owner password against. */
    private var rawOriginal = ByteArray(0)
    /** Limits the file sets (no editing, printing...) until the owner password is given; null when there are none. */
    var restricted by mutableStateOf<Permissions?>(null); private set
    var askOwner by mutableStateOf(false)
    /** Password and limits to apply when saving, set from "Password and limits". */
    var protection by mutableStateOf<Protection?>(null); private set

    // Things on the current page that come from the file itself.
    var links by mutableStateOf<List<LinkInfo>>(emptyList()); private set
    var fieldBoxes by mutableStateOf<List<FieldBox>>(emptyList()); private set
    private var pageInfoFor = -1 to -1

    // Find and replace
    var findOpen by mutableStateOf(false)
    var findQuery by mutableStateOf("")
    var findOpts by mutableStateOf(FindOptions())
    var hits by mutableStateOf<List<FindHit>>(emptyList()); private set
    var hitIndex by mutableIntStateOf(-1); private set
    var searching by mutableStateOf(false); private set
    var readMode by mutableStateOf(false)

    // Tool defaults, remembered while the editor is open.
    var penColor by mutableIntStateOf(0xFF1F3AA8.toInt())
    var penWidth by mutableStateOf(2f)
    var markerColor by mutableIntStateOf(0xFFFFD84A.toInt())
    var shapeKind by mutableStateOf(ShapeKind.RECT)
    var shapeColor by mutableIntStateOf(0xFFB3261E.toInt())
    var textColor by mutableIntStateOf(0xFF23262E.toInt())
    var textSize by mutableStateOf(14f)
    var textFont by mutableStateOf(FontKind.SANS)
    var markKind by mutableStateOf(MarkKind.HIGHLIGHT)
    var markColor by mutableIntStateOf(0xFFFFD84A.toInt())
    var noteSize by mutableStateOf(11f)
    var noteBorder by mutableStateOf<Int?>(0xFF3346F0.toInt())
    var noteFill by mutableStateOf<Int?>(0xFFFFFFFF.toInt())
    var stampPick by mutableIntStateOf(0)
    var stampDated by mutableStateOf(true)

    private val undo = ArrayDeque<Snap>()
    private val redo = ArrayDeque<Snap>()

    val pageCount get() = pageIds.size
    val currentObjects: List<PageObject> get() = pageIds.getOrNull(current)?.let { overlays[it] }.orEmpty()
    val selectedObject: PageObject? get() = (selection as? Sel.Obj)?.let { s -> currentObjects.firstOrNull { it.id == s.id } }
    val selectedBlock: TextBlock? get() = (selection as? Sel.Block)?.let { blocks.getOrNull(it.index) }
    val selectedTarget: TextTarget? get() = when (val s = selection) {
        is Sel.Block -> blocks.getOrNull(s.index)?.let { TextTarget(it.text, it.bounds, it, 1, false) }
        is Sel.Para -> paras.getOrNull(s.index)?.let { TextTarget(it.text, it.bounds, it.first, it.lines.size, true) }
        else -> null
    }
    val currentOcr: List<OcrLine> get() = pageIds.getOrNull(current)?.let { ocr[it] }.orEmpty()
    val selectedOcr: OcrLine? get() = (selection as? Sel.Ocr)?.let { currentOcr.getOrNull(it.index) }
    val ocrRunningHere: Boolean get() = pageIds.getOrNull(current) in ocrRunning
    /** True when the page has no real text: a scan or photo. */
    val pageIsScanned: Boolean get() = blocksFor == (version to current) && blocks.none { !it.invisible }
    fun geometry(i: Int = current): PageGeometry = geoms.getOrNull(i) ?: PageGeometry(0f, 0f, 595f, 842f, 0)

    init {
        viewModelScope.launch { load(null) }
    }

    // ------------------------------------------------------------------ loading

    fun submitPassword(pw: String) {
        viewModelScope.launch { load(pw) }
    }

    private suspend fun load(pw: String?) {
        loading = true
        error = null
        try {
            val (name, raw) = withContext(pdf) {
                when (val s = source) {
                    is EditorSource.Open -> {
                        runCatching {
                            ctx.contentResolver.takePersistableUriPermission(s.uri,
                                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }.recoverCatching {
                            ctx.contentResolver.takePersistableUriPermission(s.uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        val data = ctx.contentResolver.openInputStream(s.uri)?.use { it.readBytes() }
                            ?: error("Can't read this file")
                        ctx.displayName(s.uri) to data
                    }
                    EditorSource.Blank -> "Untitled.pdf" to PdfTools.blank()
                }
            }
            val working = withContext(pdf) {
                val doc = try {
                    if (pw != null) PDDocument.load(raw, pw) else PDDocument.load(raw)
                } catch (e: InvalidPasswordException) {
                    null
                }
                if (doc == null) return@withContext null
                doc.use { d ->
                    if (d.isEncrypted) {
                        if (pw != null && pw.isNotEmpty()) password = pw
                        val ap = d.currentAccessPermission
                        restricted = if (ap.isOwnerPermission) null else Permissions.of(ap).takeIf { it.any }
                        d.isAllSecurityToBeRemoved = true
                        d.toBytes()
                    } else raw
                }
            }
            if (working == null) {
                needsPassword = true
                if (pw != null) message = "Wrong password"
                loading = false
                return
            }
            needsPassword = false
            rawOriginal = raw
            title = name
            docUri = (source as? EditorSource.Open)?.uri
            withContext(pdf) { reloadLocked(working) }
            pageIds = List(pd!!.numberOfPages) { newId() }
            geoms = pageGeoms()
            version++
            val r = docUri?.let { u -> store.recents.firstOrNull { it.uri == u.toString() } }
            current = (r?.lastPage ?: 0).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            if (source is EditorSource.Blank) dirty = true
            docUri?.let { u -> recordRecent(u, raw.size.toLong()) }
            when (startAction) {
                StartAction.REDACT -> { mode = Mode.EDIT; tool = Tool.REDACT }
                StartAction.FIELDS -> mode = Mode.FILL
                StartAction.OCR -> recognizeAll()
                StartAction.FIND -> findOpen = true
                StartAction.LINKS -> { mode = Mode.EDIT; tool = Tool.LINK }
                StartAction.STAMPS -> { mode = Mode.ANNOTATE; tool = Tool.STAMP }
                StartAction.FORMS -> { mode = Mode.FORMS; tool = Tool.F_TEXT }
                StartAction.CROP -> { mode = Mode.EDIT; tool = Tool.CROP }
                else -> Unit
            }
        } catch (e: Throwable) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            loading = false
        }
    }

    private suspend fun recordRecent(u: Uri, size: Long) {
        val thumb = renderPage(0, 240)
        store.touch(u, title, pageCount, size, current, thumb)
    }

    /** Must run on [pdf]. Replaces the working document with [newBytes]. */
    private fun reloadLocked(newBytes: ByteArray) {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        runCatching { pd?.close() }
        renderer = null; pfd = null
        bytes = newBytes
        pd = PDDocument.load(newBytes)
        // The screen copy has comments and filled-in fields drawn into the pages (see Display).
        val shown = if (runCatching { Display.needsCopy(pd!!) }.getOrDefault(false))
            runCatching { PDDocument.load(newBytes).use { d -> Display.flatten(d); d.toBytes() } }.getOrNull() else null
        workFile.writeBytes(shown ?: newBytes)
        renderer = runCatching {
            val f = ParcelFileDescriptor.open(workFile, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = f
            PdfRenderer(f).takeIf { it.pageCount == pd!!.numberOfPages }
        }.getOrNull()
        cache.evictAll()
    }

    private fun pageGeoms(): List<PageGeometry> = pd!!.pages.map { it.geometry() }

    // ------------------------------------------------------------------ rendering

    suspend fun renderPage(index: Int, widthPx: Int): Bitmap? {
        val key = "$version:$index:$widthPx"
        cache.get(key)?.let { return it }
        return withContext(pdf) { renderLocked(index, widthPx)?.also { cache.put(key, it) } }
    }

    /** Must run on [pdf]. A fresh bitmap the caller owns (not cached). */
    private fun renderLocked(index: Int, widthPx: Int): Bitmap? {
            val g = geoms.getOrNull(index) ?: pd?.getPage(index)?.geometry() ?: return null
            val w = widthPx.coerceIn(16, 4096)
            val h = (w * g.displayH / g.displayW).toInt().coerceIn(16, 6000)
            return runCatching {
                val r = renderer
                if (r != null) {
                    val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.WHITE)
                    r.openPage(index).use { it.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
                    b
                } else {
                    PDFRenderer(pd!!).renderImage(index, w / g.displayW)
                }
            }.getOrNull()
    }

    // ------------------------------------------------------------------ undo / redo

    private fun snap() = Snap(bytes, pageIds, overlays, ocr)

    fun pushUndo() {
        undo.addLast(snap())
        if (undo.size > 40) undo.removeFirst()
        redo.clear()
        canUndo = true; canRedo = false
    }

    fun undo() = restoreFrom(undo, redo)
    fun redo() = restoreFrom(redo, undo)

    private fun restoreFrom(from: ArrayDeque<Snap>, to: ArrayDeque<Snap>) {
        val s = from.removeLastOrNull() ?: return
        to.addLast(snap())
        viewModelScope.launch {
            if (s.bytes !== bytes) {
                withContext(pdf) { reloadLocked(s.bytes) }
                geoms = withContext(pdf) { pageGeoms() }
            }
            pageIds = s.pageIds
            overlays = s.overlays
            ocr = s.ocr
            selection = null
            invalidateBlocks()
            current = current.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            version++
            dirty = true
            canUndo = undo.isNotEmpty(); canRedo = redo.isNotEmpty()
        }
    }

    /** Applies [block] to the document on the PDF thread, then reloads rendering. */
    private suspend fun <T> mutate(label: String, block: (PDDocument) -> T): T? {
        busy = label
        return try {
            pushUndo()
            val result = withContext(pdf) {
                val d = pd!!
                val r = block(d)
                reloadLocked(d.toBytes())
                r
            }
            geoms = withContext(pdf) { pageGeoms() }
            invalidateBlocks()
            version++
            dirty = true
            result
        } catch (e: Throwable) {
            undo.removeLastOrNull()
            canUndo = undo.isNotEmpty()
            message = "$label failed: ${e.message ?: e.javaClass.simpleName}"
            null
        } finally {
            busy = null
        }
    }

    // ------------------------------------------------------------------ navigation & mode

    fun goTo(i: Int) {
        val n = i.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        if (n == current) return
        current = n
        selection = null
        docUri?.let { store.setLastPage(it, n) }
    }

    fun switchMode(m: Mode) {
        mode = m
        selection = null
        tool = m.tools().firstOrNull() ?: Tool.SELECT
    }

    fun select(s: Sel?) { selection = s }

    // ------------------------------------------------------------------ text blocks (existing PDF text)

    private fun invalidateBlocks() { blocksFor = -1 to -1; blocks = emptyList(); paras = emptyList() }

    suspend fun ensureBlocks() {
        val key = version to current
        if (blocksFor == key) return
        val page = current
        val g = geometry(page)
        val found = withContext(pdf) {
            runCatching { TextRuns.blocks(TextRuns.extract(pd!!, page, g), g.displayW) }.getOrDefault(emptyList())
        }
        val foundParas = withContext(Dispatchers.Default) {
            runCatching { TextRuns.paragraphs(found.filter { !it.invisible }, g.displayW, g.displayH) }.getOrDefault(emptyList())
        }
        if (version to current != key) return
        blocks = found
        paras = foundParas
        blocksFor = key
        val id = pageIds.getOrNull(page) ?: return
        if (id in ocr || id in ocrRunning || mode != Mode.EDIT) return
        val hidden = found.filter { it.invisible }
        when {
            // A hidden text layer from an earlier recognition: reuse it instead of reading the page again.
            hidden.isNotEmpty() && found.none { !it.invisible } -> layerToOcr(page, id, hidden)
            found.none { !it.invisible } && store.autoOcr -> runOcr(page, quiet = true)
        }
    }

    // ------------------------------------------------------------------ text recognition (scanned pages)

    private suspend fun layerToOcr(page: Int, id: Long, hidden: List<TextBlock>) {
        val g = geometry(page)
        val w = (g.displayW * 2f).toInt().coerceIn(600, 1800)
        val bmp = withContext(pdf) { renderLocked(page, w) } ?: return
        val lines = withContext(Dispatchers.Default) {
            hidden.map { b ->
                val (bg, ink) = Ocr.sampleColors(bmp, (b.bounds.l * bmp.width).toInt(), (b.bounds.t * bmp.height).toInt(), (b.bounds.r * bmp.width).toInt(), (b.bounds.b * bmp.height).toInt())
                OcrLine(b.text, b.bounds, bg, ink, fromLayer = true)
            }
        }
        bmp.recycle()
        ocr = ocr + (id to lines)
    }

    private suspend fun recognize(page: Int): List<OcrLine>? {
        val id = pageIds.getOrNull(page) ?: return null
        if (id in ocrRunning) return null
        ocrRunning = ocrRunning + id
        try {
            val g = geometry(page)
            // About 300 dpi, capped to keep memory reasonable.
            val w = (g.displayW * 4.2f).toInt().coerceIn(1200, 2600)
            val bmp = withContext(pdf) { renderLocked(page, w) } ?: error("Can't draw this page")
            val lines = try { Ocr.recognize(bmp) } finally { bmp.recycle() }
            ocr = ocr + (id to lines)
            return lines
        } finally {
            ocrRunning = ocrRunning - id
        }
    }

    /** Reads the text on a page image so it can be selected, copied and edited. */
    fun runOcr(page: Int = current, quiet: Boolean = false) {
        viewModelScope.launch {
            val lines = runCatching { recognize(page) }.onFailure { message = "Text recognition failed: ${it.message ?: it.javaClass.simpleName}" }.getOrNull() ?: return@launch
            if (!quiet || lines.isNotEmpty()) message = when {
                lines.isEmpty() -> "No text found on page ${page + 1}"
                else -> "Read ${lines.size} lines on page ${page + 1}. Tap a line to edit it."
            }
        }
    }

    /** Recognizes every page that has no real text yet. */
    fun recognizeAll() {
        viewModelScope.launch {
            var total = 0
            var pages = 0
            for (i in 0 until pageCount) {
                val id = pageIds[i]
                if (id in ocr) continue
                busy = "Reading text, page ${i + 1} of $pageCount"
                val g = geometry(i)
                val hasText = withContext(pdf) {
                    runCatching { TextRuns.extract(pd!!, i, g).any { !it.invisible && it.text.isNotBlank() } }.getOrDefault(false)
                }
                if (hasText) continue
                val lines = runCatching { recognize(i) }.getOrNull() ?: continue
                total += lines.size; pages++
            }
            busy = null
            message = if (pages == 0) "Every page already has selectable text" else "Read $total lines on $pages page${if (pages == 1) "" else "s"}"
        }
    }

    /** All text on the current page, in reading order. */
    fun pageText(): String {
        val real = blocks.filter { !it.invisible }
        return if (real.isNotEmpty()) paras.joinToString("\n\n") { it.text }.ifBlank { real.joinToString("\n") { it.text } }
        else currentOcr.joinToString("\n") { it.text }
    }

    /**
     * Turns a recognized line into editable objects: a patch in the page's background colour
     * over the original pixels, and a text box with the recognized words on top.
     */
    fun convertOcr(index: Int, onDone: () -> Unit = {}) {
        val line = currentOcr.getOrNull(index) ?: return
        val page = current
        val id = pageIds[page]
        val g = geometry(page)
        viewModelScope.launch {
            if (line.fromLayer) {
                val hidden = blocks.indexOfFirst { it.invisible && it.bounds == line.bounds }
                val b = blocks.getOrNull(hidden)
                if (b != null) mutate("Edit text") { TextRuns.editBlock(it, page, b, TextEdit(text = "")) } ?: return@launch
                else pushUndo()
            } else pushUndo()
            val r = line.bounds
            val hPt = r.h * g.displayH
            var size = (hPt / 1.18f).coerceIn(4f, 300f)
            val (wPt, _) = ExoFonts.measure(ctx, line.text, FontKind.SANS, line.bold, size)
            val targetW = r.w * g.displayW
            if (wPt > 0f) size = (size * (targetW / wPt)).coerceIn(size * 0.6f, size * 1.25f)
            val pad = r.h * 0.12f
            val cover = ShapeObj(kind = ShapeKind.RECT, x1 = r.l - pad, y1 = r.t - pad, x2 = r.r + pad, y2 = r.b + pad,
                color = line.background, fill = line.background, widthPt = 0.5f)
            val t0 = measured(TextObj(x = r.l, y = r.t, w = 0f, h = 0f, text = line.text, sizePt = size, color = line.ink, font = FontKind.SANS, bold = line.bold), page)
            val text = t0.copy(y = r.cy - t0.h / 2f)
            putObjects(id) { it + cover + text }
            ocr = ocr + (id to (ocr[id].orEmpty() - line))
            selection = Sel.Obj(text.id)
            onDone()
        }
    }

    /** Characters the original font cannot show; empty means the edit can stay in the original font. */
    suspend fun missingGlyphs(index: Int, text: String): List<String> {
        val b = blocks.getOrNull(index) ?: return emptyList()
        val page = current
        return withContext(pdf) { runCatching { TextRuns.missingGlyphs(pd!!, page, b, text) }.getOrDefault(emptyList()) }
    }

    fun editBlock(index: Int, text: String?, size: Float?, color: Int?) {
        val b = blocks.getOrNull(index) ?: return
        val page = current
        val anchor = b.bounds
        viewModelScope.launch {
            mutate("Edit text") { TextRuns.editBlock(it, page, b, TextEdit(text, size, color)) } ?: return@launch
            reselect(anchor, false)
        }
    }

    private suspend fun reselect(anchor: NRect, para: Boolean) {
        ensureBlocks()
        val again = blocks.indexOfFirst { !it.invisible && it.bounds.contains(anchor.l + 0.002f, anchor.t + minOf(anchor.h * 0.5f, 0.01f)) }
            .takeIf { it >= 0 } ?: blocks.indexOfFirst { !it.invisible && it.bounds.intersects(anchor) }
        selection = when {
            again < 0 -> null
            para -> paraOf(again)?.let { Sel.Para(it) } ?: Sel.Block(again)
            else -> Sel.Block(again)
        }
        tappedBlock = again
    }

    private fun paraOf(blockIndex: Int): Int? {
        val b = blocks.getOrNull(blockIndex) ?: return null
        return paras.indexOfFirst { p -> p.lines.any { it === b } }.takeIf { it >= 0 && paras[it].lines.size > 1 }
    }

    /** Rewrites the selected line or paragraph. A paragraph is reflowed to its width. */
    fun editTarget(text: String?, size: Float?, color: Int?) {
        when (val s = selection) {
            is Sel.Block -> editBlock(s.index, text, size, color)
            is Sel.Para -> {
                val p = paras.getOrNull(s.index) ?: return
                val page = current
                val g = geometry(page)
                viewModelScope.launch {
                    mutate("Edit paragraph") { TextRuns.editParagraph(it, page, p, TextEdit(text, size, color), g) } ?: return@launch
                    reselect(p.bounds, true)
                }
            }
            else -> Unit
        }
    }

    fun deleteTarget() = editTarget("", null, null)

    /** Moves the selected original text by a display-space offset (0..1 of the page). */
    fun moveTarget(dxN: Float, dyN: Float) {
        val page = current
        val g = geometry(page)
        val (x0, y0) = g.toUser(0f, 0f)
        val (x1, y1) = g.toUser(dxN, dyN)
        val edit = TextEdit(dx = x1 - x0, dy = y1 - y0)
        if (!edit.moves) return
        when (val s = selection) {
            is Sel.Block -> {
                val b = blocks.getOrNull(s.index) ?: return
                viewModelScope.launch {
                    mutate("Move text") { TextRuns.editBlock(it, page, b, edit) } ?: return@launch
                    reselect(b.bounds.offset(dxN, dyN), false)
                }
            }
            is Sel.Para -> {
                val p = paras.getOrNull(s.index) ?: return
                viewModelScope.launch {
                    mutate("Move paragraph") { TextRuns.editParagraph(it, page, p, edit, g) } ?: return@launch
                    reselect(p.bounds.offset(dxN, dyN), true)
                }
            }
            else -> Unit
        }
    }

    /** Switch between the whole paragraph and the single line that was tapped. */
    fun toggleLineOrParagraph() {
        selection = when (val s = selection) {
            is Sel.Para -> (tappedBlock.takeIf { it >= 0 } ?: blocks.indexOf(paras[s.index].first)).let { Sel.Block(it) }
            is Sel.Block -> paraOf(s.index)?.let { Sel.Para(it) } ?: s
            else -> s
        }
    }

    fun canToggleParagraph(): Boolean = when (val s = selection) {
        is Sel.Para -> true
        is Sel.Block -> paraOf(s.index) != null
        else -> false
    }

    suspend fun missingGlyphsFor(text: String): List<String> {
        val head = selectedTarget?.head ?: return emptyList()
        val page = current
        return withContext(pdf) { runCatching { TextRuns.missingGlyphs(pd!!, page, head, text) }.getOrDefault(emptyList()) }
    }

    /** Removes the selected original text and puts [text] in a system font in its place. */
    fun replaceTargetWithOverlay(text: String) {
        val t = selectedTarget ?: return
        val sel = selection
        val page = current
        val g = geometry(page)
        viewModelScope.launch {
            val ok = when (sel) {
                is Sel.Block -> mutate("Replace text") { TextRuns.editBlock(it, page, t.head, TextEdit(text = "")) }
                is Sel.Para -> paras.getOrNull(sel.index)?.let { p -> mutate("Replace text") { TextRuns.editParagraph(it, page, p, TextEdit(text = ""), g) } }
                else -> null
            }
            ok ?: return@launch
            val size = t.head.effSize.coerceAtLeast(4f)
            val body = if (t.isPara) wrapForBox(text, size, t.bounds.w * g.displayW) else text
            val (wPt, hPt) = ExoFonts.measure(ctx, body, FontKind.SANS, false, size)
            val top = if (t.isPara) t.bounds.t else t.bounds.b - hPt / g.displayH
            val obj = TextObj(x = t.bounds.l, y = top.coerceAtLeast(0f), w = wPt / g.displayW, h = hPt / g.displayH,
                text = body, sizePt = size, color = t.head.first.colorArgb)
            putObjects(pageIds[page]) { it + obj }
            selection = Sel.Obj(obj.id)
        }
    }

    private fun wrapForBox(text: String, size: Float, widthPt: Float): String = text.split('\n').joinToString("\n") { para ->
        val out = StringBuilder(); var line = StringBuilder()
        for (w in para.split(' ').filter { it.isNotEmpty() }) {
            val trial = if (line.isEmpty()) w else "$line $w"
            if (line.isNotEmpty() && ExoFonts.measure(ctx, trial, FontKind.SANS, false, size).first > widthPt) {
                out.append(line).append('\n'); line = StringBuilder(w)
            } else line = StringBuilder(trial)
        }
        out.append(line).toString()
    }

    /** Removes the original text and puts the new text in a system font at the same spot. */
    fun replaceBlockWithOverlay(index: Int, text: String) {
        val b = blocks.getOrNull(index) ?: return
        val page = current
        val g = geometry(page)
        viewModelScope.launch {
            mutate("Replace text") { TextRuns.editBlock(it, page, b, "", null, null) } ?: return@launch
            val size = b.effSize.coerceAtLeast(4f)
            val (wPt, hPt) = ExoFonts.measure(ctx, text, FontKind.SANS, false, size)
            val top = b.bounds.b - hPt / g.displayH
            val obj = TextObj(x = b.bounds.l, y = top.coerceAtLeast(0f), w = wPt / g.displayW, h = hPt / g.displayH,
                text = text, sizePt = size, color = b.first.colorArgb)
            putObjects(pageIds[page]) { it + obj }
            selection = Sel.Obj(obj.id)
        }
    }

    // ------------------------------------------------------------------ page objects (added by the user)

    private fun putObjects(pageId: Long, f: (List<PageObject>) -> List<PageObject>) {
        overlays = overlays + (pageId to f(overlays[pageId].orEmpty()))
        dirty = true
    }

    fun addObject(o: PageObject, page: Int = current) {
        pushUndo()
        putObjects(pageIds[page]) { it + o }
        selection = Sel.Obj(o.id)
    }

    fun updateObject(id: Long, recordUndo: Boolean = true, f: (PageObject) -> PageObject) {
        if (recordUndo) pushUndo()
        putObjects(pageIds[current]) { list -> list.map { if (it.id == id) f(it) else it } }
    }

    fun deleteObject(id: Long) {
        pushUndo()
        putObjects(pageIds[current]) { list -> list.filter { it.id != id } }
        if ((selection as? Sel.Obj)?.id == id) selection = null
    }

    fun duplicateObject(id: Long) {
        val o = currentObjects.firstOrNull { it.id == id } ?: return
        addObject(o.copyWithNewId())
    }

    /** Moves an object one step up (+1) or down (-1) in the stacking order. */
    fun restack(id: Long, delta: Int) {
        val list = currentObjects.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = (i + delta).coerceIn(0, list.size - 1)
        if (i < 0 || i == j) return
        pushUndo()
        val o = list.removeAt(i); list.add(j, o)
        putObjects(pageIds[current]) { list }
    }

    fun hit(nx: Float, ny: Float, slopX: Float, slopY: Float, includeLocked: Boolean = false): Sel? {
        if (restricted != null) {
            return links.indexOfFirst { it.rect.contains(nx, ny, slopX * 0.5f) }.takeIf { it >= 0 }?.let { Sel.Link(it) }
        }
        if (mode == Mode.FORMS || mode == Mode.FILL) {
            fieldBoxes.indexOfLast { it.rect.contains(nx, ny, slopX * 0.5f) }.takeIf { it >= 0 }?.let { return Sel.Field(it) }
        }
        currentObjects.asReversed().firstOrNull { o ->
            o.visible && (includeLocked || !o.locked) && o.bounds.normalized().let { b ->
                nx >= b.l - slopX && nx <= b.r + slopX && ny >= b.t - slopY && ny <= b.b + slopY
            }
        }?.let { return Sel.Obj(it.id) }
        if (mode == Mode.EDIT) {
            // A link usually sits on text: the first tap picks the link, a second tap the text under it.
            links.indexOfFirst { it.rect.contains(nx, ny) }.takeIf { it >= 0 }?.let { i -> if (selection != Sel.Link(i)) return Sel.Link(i) }
            blocks.indexOfFirst { !it.invisible && it.bounds.contains(nx, ny, slopX * 0.5f) }.takeIf { it >= 0 }?.let { i ->
                tappedBlock = i
                // Keep the current choice when tapping inside what is already selected.
                val cur = selection
                if (cur is Sel.Block && cur.index == i) return cur
                val p = paraOf(i)
                if (cur is Sel.Para && cur.index == p) return cur
                return if (p != null) Sel.Para(p) else Sel.Block(i)
            }
            currentOcr.indexOfFirst { it.bounds.contains(nx, ny, slopX * 0.5f) }.takeIf { it >= 0 }?.let { return Sel.Ocr(it) }
        }
        return null
    }

    // Text objects

    fun measured(o: TextObj, page: Int = current): TextObj {
        val g = geometry(page)
        val (w, h) = ExoFonts.measure(ctx, o.text.ifEmpty { " " }, o.font, o.bold, o.sizePt)
        return o.copy(w = w / g.displayW, h = h / g.displayH)
    }

    fun createText(nx: Float, ny: Float, text: String = "Text") {
        val o = measured(TextObj(x = nx, y = ny, w = 0f, h = 0f, text = text, sizePt = textSize, color = textColor, font = textFont))
        val fixed = o.copy(x = o.x.coerceIn(0f, (1f - o.w).coerceAtLeast(0f)), y = (o.y - o.h / 2f).coerceIn(0f, (1f - o.h).coerceAtLeast(0f)))
        addObject(fixed)
    }

    fun updateText(id: Long, recordUndo: Boolean = true, f: (TextObj) -> TextObj) {
        updateObject(id, recordUndo) { o -> if (o is TextObj) measured(f(o)) else o }
        (currentObjects.firstOrNull { it.id == id } as? TextObj)?.let {
            textSize = it.sizePt; textColor = it.color; textFont = it.font
        }
    }

    // Ink

    private var lastInkId = 0L
    private var lastInkAt = 0L
    private var lastInkPage = -1

    fun addStroke(points: List<Pair<Float, Float>>, kind: InkKind) {
        if (points.isEmpty()) return
        val now = System.currentTimeMillis()
        val existing = currentObjects.firstOrNull { it.id == lastInkId } as? InkObj
        if (existing != null && existing.kind == kind && lastInkPage == current && now - lastInkAt < 1800) {
            updateObject(existing.id) { (it as InkObj).copy(strokes = it.strokes + listOf(points)) }
        } else {
            val o = when (kind) {
                InkKind.MARKER -> InkObj(strokes = listOf(points), color = markerColor, widthPt = 12f, alpha = 0.4f, kind = kind)
                else -> InkObj(strokes = listOf(points), color = penColor, widthPt = penWidth, kind = kind)
            }
            addObject(o)
            selection = null
            lastInkId = o.id
        }
        lastInkAt = now
        lastInkPage = current
    }

    fun placeSignature() {
        val sig = store.signature ?: return
        val g = geometry()
        val w = 0.34f
        val h = w * sig.aspect * g.displayW / g.displayH
        val l = 0.5f - w / 2f
        val t = 0.62f
        val strokes = sig.strokes.map { s -> s.map { (x, y) -> (l + x * w) to (t + y / sig.aspect * h) } }
        addObject(InkObj(strokes = strokes, color = 0xFF1F3AA8.toInt(), widthPt = 1.6f, kind = InkKind.SIGNATURE))
    }

    fun addImage(uri: Uri) {
        viewModelScope.launch {
            busy = "Adding image"
            val path = withContext(pdf) {
                val bmp = decodeImage(ctx.contentResolver, uri, 2000) ?: return@withContext null
                val dir = File(ctx.filesDir, "images").apply { mkdirs() }
                val f = File(dir, "img-${newId()}.png")
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                Triple(f.absolutePath, bmp.width, bmp.height)
            }
            busy = null
            if (path == null) { message = "Can't read that image"; return@launch }
            val g = geometry()
            val w = 0.5f
            val h = w * path.third / path.second * g.displayW / g.displayH
            addObject(ImageObj(rect = NRect(0.25f, 0.5f - h / 2f, 0.75f, 0.5f + h / 2f), path = path.first))
            tool = Tool.SELECT
        }
    }

    // ------------------------------------------------------------------ pages

    /** Objects on pages that are about to be rotated get baked first, since they are laid out for the old orientation. */
    private fun bakeLocked(d: PDDocument, indices: Collection<Int>, ids: List<Long>, ov: Map<Long, List<PageObject>>) {
        val baker = Baker(ctx, d)
        for (i in indices) {
            val objs = ov[ids[i]].orEmpty().filter { it.visible && it !is app.exopdf.pdf.RedactObj }
            if (objs.isNotEmpty()) baker.bakePage(d.getPage(i), objs)
        }
    }

    fun movePage(from: Int, to: Int) {
        if (from == to) return
        viewModelScope.launch {
            mutate("Move page") { d ->
                val pages = d.pages
                val p = pages.get(from)
                pages.remove(from)
                if (to >= pages.count) pages.add(p) else pages.insertBefore(p, pages.get(to))
            } ?: return@launch
            pageIds = pageIds.toMutableList().also { val id = it.removeAt(from); it.add(to, id) }
            if (current == from) current = to
        }
    }

    fun rotatePages(indices: Set<Int>) {
        if (indices.isEmpty()) return
        val ids = pageIds
        val ov = overlays
        viewModelScope.launch {
            mutate("Rotate") { d ->
                bakeLocked(d, indices, ids, ov)
                indices.forEach { i -> val p = d.getPage(i); p.rotation = (p.rotation + 90) % 360 }
            } ?: return@launch
            overlays = overlays - indices.map { ids[it] }.toSet()
            ocr = ocr - indices.map { ids[it] }.toSet()
        }
    }

    fun duplicatePages(indices: Set<Int>) {
        if (indices.isEmpty()) return
        viewModelScope.launch {
            val sorted = indices.sortedDescending()
            mutate("Duplicate") { d ->
                for (i in sorted) {
                    val src = d.getPage(i)
                    val copy = PDPage(com.tom_roush.pdfbox.cos.COSDictionary(src.cosObject))
                    d.pages.insertAfter(copy, src)
                }
            } ?: return@launch
            val ids = pageIds.toMutableList()
            val ov = overlays.toMutableMap()
            for (i in sorted) {
                val nid = newId()
                ids.add(i + 1, nid)
                ov[pageIds[i]]?.let { list -> ov[nid] = list.map { it.copyWithNewId(0f, 0f) } }
                ocr[pageIds[i]]?.let { ocr = ocr + (nid to it) }
            }
            pageIds = ids
            overlays = ov
        }
    }

    fun deletePages(indices: Set<Int>) {
        if (indices.isEmpty()) return
        if (indices.size >= pageCount) { message = "A PDF needs at least one page"; return }
        viewModelScope.launch {
            mutate("Delete pages") { d -> indices.sortedDescending().forEach { d.removePage(it) } } ?: return@launch
            val gone = indices.map { pageIds[it] }.toSet()
            pageIds = pageIds.filterNot { it in gone }
            overlays = overlays - gone
            ocr = ocr - gone
            current = current.coerceIn(0, pageCount - 1)
        }
    }

    fun insertBlank(after: Int) {
        viewModelScope.launch {
            mutate("Insert page") { d ->
                val ref = d.getPage(after.coerceIn(0, d.numberOfPages - 1))
                val size = ref.mediaBox.let { PDRectangle(it.width, it.height) }
                val p = PDPage(size)
                if (ref.rotation != 0) p.rotation = ref.rotation
                d.pages.insertAfter(p, ref)
            } ?: return@launch
            pageIds = pageIds.toMutableList().also { it.add(after + 1, newId()) }
        }
    }

    fun insertFromFile(uri: Uri, after: Int) {
        viewModelScope.launch {
            val data = withContext(pdf) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() }
            if (data == null) { message = "Can't read that file"; return@launch }
            val src = withContext(pdf) { runCatching { PDDocument.load(data) }.getOrNull() }
            if (src == null) { message = "That file isn't a readable PDF"; return@launch }
            var added = 0
            try {
                mutate("Insert pages") { d ->
                    var anchor = d.getPage(after.coerceIn(0, d.numberOfPages - 1))
                    for (p in src.pages) {
                        val imported = d.importPage(p)
                        d.pages.remove(imported)
                        d.pages.insertAfter(imported, anchor)
                        anchor = imported
                        added++
                    }
                } ?: return@launch
            } finally {
                withContext(pdf) { runCatching { src.close() } }
            }
            pageIds = pageIds.toMutableList().also { list -> repeat(added) { list.add(after + 1, newId()) } }
        }
    }

    /** A new PDF holding only [indices], objects included. */
    suspend fun extractPages(indices: Set<Int>): ByteArray? {
        if (indices.isEmpty()) return null
        val baked = bakedBytes() ?: return null
        return withContext(pdf) {
            PDDocument.load(baked).use { full ->
                PDDocument().use { out ->
                    indices.sorted().forEach { out.importPage(full.getPage(it)) }
                    out.toBytes()
                }
            }
        }
    }

    suspend fun thumbnail(index: Int): Bitmap? = renderPage(index, 260)

    // ------------------------------------------------------------------ forms, properties, source

    suspend fun fields(): List<FieldInfo> = withContext(pdf) { runCatching { PdfTools.fields(pd!!) }.getOrDefault(emptyList()) }

    fun applyFields(values: Map<String, String>) {
        viewModelScope.launch {
            val failed = mutate("Fill form") { PdfTools.setFields(it, values) } ?: return@launch
            message = if (failed.isEmpty()) "Form fields updated" else "Couldn't set: ${failed.joinToString()}"
        }
    }

    suspend fun props(): DocProps = withContext(pdf) {
        val i = pd!!.documentInformation
        DocProps(i.title ?: "", i.author ?: "", i.subject ?: "", i.keywords ?: "", i.producer ?: "")
    }

    fun setProps(p: DocProps) {
        viewModelScope.launch {
            mutate("Update properties") { d ->
                val i = d.documentInformation
                i.title = p.title.ifBlank { null }
                i.author = p.author.ifBlank { null }
                i.subject = p.subject.ifBlank { null }
                i.keywords = p.keywords.ifBlank { null }
                d.documentInformation = i
            } ?: return@launch
            message = "Properties updated"
        }
    }

    suspend fun pageSource(index: Int = current): String = withContext(pdf) { TextRuns.readSource(pd!!, index) }

    fun setPageSource(index: Int, src: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = mutate("Apply source") { TextRuns.writeSource(it, index, src) } != null
            onDone(ok)
        }
    }

    // ------------------------------------------------------------------ saving

    /** The document with all objects written in, ready to save. */
    private suspend fun bakedBytes(): ByteArray? = withContext(pdf) {
        runCatching {
            // Limits not lifted with the owner password: the file goes out exactly as it came in.
            if (restricted != null) return@runCatching rawOriginal
            PDDocument.load(bytes).use { d ->
                Baker(ctx, d).bakeAll(pageIds, overlays, workDir, ocr)
                val p = protection
                if (p != null) PdfTools.applyProtection(d, p)
                else password?.let { pw ->
                    val policy = StandardProtectionPolicy(pw, pw, AccessPermission())
                    policy.encryptionKeyLength = 256
                    d.protect(policy)
                }
                d.toBytes()
            }
        }.onFailure { message = "Couldn't build the file: ${it.message}" }.getOrNull()
    }

    /** Saves over the opened file. Returns false if this needs a new location. */
    fun save(onNeedLocation: () -> Unit) {
        if (restricted != null && !dirty) { message = "Nothing has changed"; return }
        val u = docUri
        if (u == null) { onNeedLocation(); return }
        saveTo(u, onNeedLocation)
    }

    fun saveTo(uri: Uri, onFail: () -> Unit = {}) {
        viewModelScope.launch {
            busy = "Saving"
            val out = bakedBytes()
            if (out == null) { busy = null; return@launch }
            val ok = withContext(pdf) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(out) } ?: error("no stream")
                }.isSuccess
            }
            busy = null
            if (!ok) { message = "This location is read-only. Choose where to save a copy."; onFail(); return@launch }
            if (docUri == null || docUri != uri) {
                docUri = uri
                title = ctx.displayName(uri)
            }
            dirty = false
            message = "Saved"
            recordRecent(uri, out.size.toLong())
        }
    }

    suspend fun exportBytes(): ByteArray? = bakedBytes()

    /** Converts the document, with your edits, to Word or Excel and writes it to [uri]. */
    fun exportOffice(format: app.exopdf.pdf.OfficeFormat, uri: Uri, onSaved: () -> Unit) {
        viewModelScope.launch {
            busy = "Preparing"
            try {
                val baked = bakedBytes() ?: return@launch
                val out = runCatching { app.exopdf.pdf.Export.build(ctx, baked, format) { busy = it } }
                    .onFailure { message = "${format.label} export failed: ${it.message ?: it.javaClass.simpleName}" }.getOrNull() ?: return@launch
                val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(out) } ?: error("") }.isSuccess }
                if (!ok) { message = "Couldn't write to that location"; return@launch }
                message = "Exported to ${format.label}"
                onSaved()
            } finally {
                busy = null
            }
        }
    }

    fun shareFile(onReady: (File) -> Unit) {
        viewModelScope.launch {
            busy = "Preparing"
            val out = bakedBytes()
            busy = null
            out ?: return@launch
            val f = withContext(pdf) {
                val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
                File(dir, title.ifBlank { "document.pdf" }).also { it.writeBytes(out) }
            }
            onReady(f)
        }
    }

    // ================================================================== v0.0.8: features from the Windows version

    // ------------------------------------------------------------------ limits set by the file

    /** True when changes are allowed; otherwise asks for the owner password. */
    fun guard(): Boolean {
        if (restricted == null) return true
        askOwner = true
        return false
    }

    /** Lifts the file's limits when [pw] is its owner password. */
    fun unlock(pw: String, onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val ok = withContext(pdf) { PdfTools.isOwnerPassword(rawOriginal, pw) }
            if (ok) { restricted = null; askOwner = false; message = "Unlocked. When you save, the file keeps no limits." }
            onDone(ok)
        }
    }

    fun protect(p: Protection?) {
        protection = p
        dirty = true
        message = if (p == null) "The file will be saved without a password" else "Password and limits apply when you save"
    }

    // ------------------------------------------------------------------ links and fields on the current page

    suspend fun ensurePageInfo() {
        val key = version to current
        if (pageInfoFor == key) return
        val page = current
        val (l, f) = withContext(pdf) {
            runCatching { Structure.links(pd!!, page) }.getOrDefault(emptyList()) to
                runCatching { Structure.fieldBoxes(pd!!, page) }.getOrDefault(emptyList())
        }
        if (version to current != key) return
        links = l; fieldBoxes = f; pageInfoFor = key
    }

    val selectedLink: LinkInfo? get() = (selection as? Sel.Link)?.let { links.getOrNull(it.index) }
    val selectedField: FieldBox? get() = (selection as? Sel.Field)?.let { fieldBoxes.getOrNull(it.index) }

    fun addLink(r: NRect, url: String?, target: Int) {
        val page = current
        viewModelScope.launch {
            mutate("Add link") { Structure.addLink(it, page, r, url, target) } ?: return@launch
            message = if (url != null) "Link added" else "Link to page ${target + 1} added"
        }
    }

    fun removeLink(index: Int) {
        val l = links.getOrNull(index) ?: return
        val page = current
        selection = null
        viewModelScope.launch { mutate("Remove link") { Structure.removeAnnot(it, page, l.annot) } }
    }

    suspend fun radioGroups(): List<String> = withContext(pdf) { runCatching { Structure.radioGroups(pd!!) }.getOrDefault(emptyList()) }

    suspend fun suggestFieldName(kind: NewField): String {
        val names = withContext(pdf) { runCatching { Structure.fieldNames(pd!!) }.getOrDefault(emptySet()) }.map { it.lowercase() }.toSet()
        val stem = when (kind) {
            NewField.TEXT -> "Text"; NewField.CHECK -> "Tick"; NewField.RADIO -> "Choice"
            NewField.DROPDOWN -> "List"; NewField.DATE -> "Date"; NewField.SIGNATURE -> "Signature"
        }
        if (kind == NewField.RADIO) return stem
        var i = 1
        while ("$stem $i".lowercase() in names) i++
        return "$stem $i"
    }

    fun addField(r: NRect, kind: NewField, name: String, value: String, options: List<String>) {
        val page = current
        viewModelScope.launch {
            val final = mutate("Add field") { Structure.addField(it, page, r, kind, name, value, options) } ?: return@launch
            message = if (kind == NewField.RADIO) "Radio button added to group \"$final\"" else "\"$final\" added"
        }
    }

    fun moveField(index: Int, dxN: Float, dyN: Float) {
        val f = fieldBoxes.getOrNull(index) ?: return
        val page = current
        viewModelScope.launch {
            mutate("Move field") { Structure.moveField(it, page, f.annot, dxN, dyN) } ?: return@launch
            ensurePageInfo()
            fieldBoxes.indexOfFirst { it.annot == f.annot }.takeIf { it >= 0 }?.let { selection = Sel.Field(it) }
        }
    }

    fun renameField(index: Int, name: String) {
        val f = fieldBoxes.getOrNull(index) ?: return
        val page = current
        viewModelScope.launch {
            val final = mutate("Rename field") { Structure.renameField(it, page, f.annot, name) } ?: return@launch
            if (final != name) message = "That name is taken, so it's called \"$final\""
        }
    }

    fun deleteField(index: Int) {
        val f = fieldBoxes.getOrNull(index) ?: return
        val page = current
        selection = null
        viewModelScope.launch { mutate("Delete field") { Structure.deleteField(it, page, f.annot) } }
    }

    fun resetForm() {
        viewModelScope.launch {
            val n = mutate("Clear answers") { Structure.resetForm(it) } ?: return@launch
            message = if (n == 0) "There were no answers to clear" else "Cleared every answer"
        }
    }

    suspend fun formData(): List<Triple<String, String, Int>> = withContext(pdf) { runCatching { Structure.formData(pd!!) }.getOrDefault(emptyList()) }

    // ------------------------------------------------------------------ bookmarks

    suspend fun bookmarks(): List<Bookmark> = withContext(pdf) { runCatching { Structure.bookmarks(pd!!) }.getOrDefault(emptyList()) }

    suspend fun headingBookmarks(): List<Bookmark> {
        busy = "Looking for headings"
        return try { withContext(pdf) { runCatching { Structure.headings(pd!!) }.getOrDefault(emptyList()) } } finally { busy = null }
    }

    fun setBookmarks(list: List<Bookmark>) {
        viewModelScope.launch { mutate("Bookmarks") { Structure.setBookmarks(it, list) } }
    }

    // ------------------------------------------------------------------ find and replace

    fun find(query: String = findQuery) {
        findQuery = query
        if (query.isEmpty()) { hits = emptyList(); hitIndex = -1; return }
        val opts = findOpts
        viewModelScope.launch {
            searching = true
            val found = withContext(pdf) { runCatching { Find.search(pd!!, query, opts) }.getOrDefault(emptyList()) }
            searching = false
            if (query != findQuery) return@launch
            hits = found
            // Start at the first match on or after the page being read.
            hitIndex = found.indexOfFirst { it.page >= current }.takeIf { it >= 0 } ?: if (found.isEmpty()) -1 else 0
            hits.getOrNull(hitIndex)?.let { goTo(it.page) }
        }
    }

    fun nextHit(step: Int) {
        if (hits.isEmpty()) return
        hitIndex = ((hitIndex + step) % hits.size + hits.size) % hits.size
        goTo(hits[hitIndex].page)
    }

    fun closeFind() { findOpen = false; hits = emptyList(); hitIndex = -1 }

    /** Replaces the current match, or every match when [all]. One undo step either way. */
    fun replace(replacement: String, all: Boolean) {
        val q = findQuery
        if (q.isEmpty() || !guard()) return
        val opts = findOpts
        val hit = hits.getOrNull(hitIndex)
        if (!all && hit == null) return
        viewModelScope.launch {
            val (n, skipped) = mutate(if (all) "Replace all" else "Replace") { d ->
                if (all) Find.replaceAll(d, q, replacement, opts)
                else {
                    val g = d.getPage(hit!!.page).geometry()
                    val b = TextRuns.blocks(TextRuns.extract(d, hit.page, g), g.displayW).getOrNull(hit.block) ?: error("The text moved; search again")
                    val newText = b.text.substring(0, hit.start) + replacement + b.text.substring(hit.start + hit.length)
                    if (TextRuns.missingGlyphs(d, hit.page, b, newText).isNotEmpty()) 0 to 1
                    else { TextRuns.editBlock(d, hit.page, b, TextEdit(text = newText)); 1 to 0 }
                }
            } ?: return@launch
            message = when {
                n == 0 && skipped > 0 -> "The font there lacks some of those letters, so it wasn't changed"
                skipped > 0 -> "Replaced $n. $skipped line${if (skipped == 1) "" else "s"} kept as they were: the font lacks some letters."
                all -> "Replaced $n"
                else -> "Replaced"
            }
            find(q)
        }
    }

    // ------------------------------------------------------------------ comments, stamps, marks

    private fun putOn(page: Int, o: PageObject) {
        pushUndo()
        putObjects(pageIds[page]) { it + o }
        selection = Sel.Obj(o.id)
    }

    /** Marks the text between two points (normalized), in reading order like a text selection. */
    fun addMark(a: Pair<Float, Float>, b: Pair<Float, Float>) {
        val g = geometry()
        val lines = blocks.filter { !it.invisible }
        val (start, end) = if (a.second < b.second || (kotlin.math.abs(a.second - b.second) < 0.005f && a.first <= b.first)) a to b else b to a
        val rects = ArrayList<NRect>()
        val words = StringBuilder()
        // Lines whose middle lies between the two points, top to bottom.
        val hitLines = lines.filter { it.bounds.b >= start.second - 0.002f && it.bounds.t <= end.second + 0.002f }.sortedBy { it.bounds.t }
        for (ln in hitLines) {
            val boxes = Find.charBoxes(ln, g.displayW)
            val isFirst = ln === hitLines.first(); val isLast = ln === hitLines.last()
            val lo = if (hitLines.size == 1) minOf(start.first, end.first) else start.first
            val hi = if (hitLines.size == 1) maxOf(start.first, end.first) else end.first
            val idx = ln.text.indices.filter { i ->
                val c = boxes[i]
                (!isFirst || c.r >= lo) && (!isLast || c.l <= hi)
            }
            if (idx.isEmpty()) continue
            // Whole words: a drag that starts or ends inside a word takes all of it.
            var w0 = idx.first(); var w1 = idx.last()
            while (w0 > 0 && ln.text[w0 - 1].isLetterOrDigit() && ln.text[w0].isLetterOrDigit()) w0--
            while (w1 < ln.text.length - 1 && ln.text[w1 + 1].isLetterOrDigit() && ln.text[w1].isLetterOrDigit()) w1++
            while (w0 < w1 && ln.text[w0] == ' ') w0++
            while (w1 > w0 && ln.text[w1] == ' ') w1--
            val sel = (w0..w1).map { boxes[it] }
            rects.add(NRect(sel.minOf { it.l }, sel.minOf { it.t }, sel.maxOf { it.r }, sel.maxOf { it.b }))
            if (words.isNotEmpty()) words.append(' ')
            words.append(ln.text.substring(w0, w1 + 1).trim())
        }
        // Scanned pages: whole recognized lines.
        if (rects.isEmpty()) currentOcr.filter { it.bounds.b >= start.second && it.bounds.t <= end.second }.forEach { rects.add(it.bounds); words.append(it.text).append(' ') }
        if (rects.isEmpty()) { message = "Drag across the text to mark"; return }
        val color = when (markKind) { MarkKind.HIGHLIGHT -> markColor; else -> if (markColor == 0xFFFFD84A.toInt()) 0xFFE5484D.toInt() else markColor }
        putOn(current, MarkObj(kind = markKind, lines = rects, color = color, text = words.toString().trim()))
        selection = null
    }

    /** A new text box. With [target] it is a callout pointing there. Returns its id. */
    fun addNote(at: Pair<Float, Float>, widthN: Float?, target: Pair<Float, Float>? = null): Long {
        val g = geometry()
        val w = (widthN ?: (180f / g.displayW)).coerceIn(40f / g.displayW, 1f)
        val proto = NoteObj(rect = NRect(0f, 0f, w, 0.05f), text = "", sizePt = noteSize, border = noteBorder, fill = noteFill, target = target)
        val o = fitNote(proto.copy(rect = NRect(at.first, at.second, at.first + w, at.second + 0.05f)), g)
        val l = o.rect.l.coerceIn(0f, (1f - o.rect.w).coerceAtLeast(0f)); val t = o.rect.t.coerceIn(0f, (1f - o.rect.h).coerceAtLeast(0f))
        val placed = o.copy(rect = o.rect.offset(l - o.rect.l, t - o.rect.t))
        putOn(current, placed)
        return placed.id
    }

    /** Grows or shrinks a text box's height to fit its words. */
    fun fitNote(o: NoteObj, g: PageGeometry = geometry()): NoteObj {
        val hPt = Prims.noteHeight(ctx, o.copy(text = o.text.ifEmpty { " " }), g.displayW)
        return o.copy(rect = NRect(o.rect.l, o.rect.t, o.rect.r, o.rect.t + hPt / g.displayH))
    }

    fun updateNote(id: Long, recordUndo: Boolean = true, f: (NoteObj) -> NoteObj) =
        updateObject(id, recordUndo) { o -> if (o is NoteObj) fitNote(f(o)) else o }

    fun placeStamp(nx: Float, ny: Float, s: SavedStamp) {
        val g = geometry()
        val o = if (s.imagePath != null) {
            val wPt = 110f; val hPt = wPt / s.aspect.coerceAtLeast(0.2f)
            val (w, h) = if (hPt > 110f) (110f * s.aspect) to 110f else wPt to hPt
            StampObj(rect = NRect(nx - w / g.displayW / 2, ny - h / g.displayH / 2, nx + w / g.displayW / 2, ny + h / g.displayH / 2), text = s.text, color = s.color, imagePath = s.imagePath)
        } else {
            val sub = if (stampDated) java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date()) else null
            val (w, h) = Prims.stampSize(ctx, s.text, sub != null)
            StampObj(rect = NRect(nx - w / g.displayW / 2, ny - h / g.displayH / 2, nx + w / g.displayW / 2, ny + h / g.displayH / 2), text = s.text, color = s.color, sub = sub)
        }
        putOn(current, o)
    }

    /** Copies a picture for a saved stamp into app storage; returns its path and aspect. */
    suspend fun importStampPicture(uri: Uri): Pair<String, Float>? = withContext(pdf) {
        val bmp = decodeImage(ctx.contentResolver, uri, 800) ?: return@withContext null
        val dir = File(ctx.filesDir, "stamps").apply { mkdirs() }
        val f = File(dir, "stamp-${newId()}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        f.absolutePath to bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
    }

    data class CommentRow(val page: Int, val kind: String, val text: String, val fromFile: Boolean)

    /** Every comment: ones added here (not saved yet) and ones already in the file. */
    suspend fun comments(): List<CommentRow> {
        val mine = pageIds.flatMapIndexed { i, id ->
            overlays[id].orEmpty().mapNotNull { o ->
                when (o) {
                    is MarkObj -> CommentRow(i, o.kind.label, "\"${o.text}\"", false)
                    is NoteObj -> CommentRow(i, if (o.target != null) "Callout" else "Text box", o.text, false)
                    is StampObj -> CommentRow(i, "Stamp", o.text + (o.sub?.let { " ($it)" } ?: ""), false)
                    is InkObj -> if (o.kind == InkKind.SIGNATURE) null else CommentRow(i, if (o.kind == InkKind.MARKER) "Highlight (drawn)" else "Drawing", "", false)
                    else -> null
                }
            }
        }
        val file = withContext(pdf) { runCatching { PageOps.fileComments(pd!!) }.getOrDefault(emptyList()) }
            .map { (p, k, t) -> CommentRow(p, k, t, true) }
        return (mine + file).sortedBy { it.page }
    }

    fun removeAllComments() {
        if (!guard()) return
        val isComment = { o: PageObject -> o is MarkObj || o is NoteObj || o is StampObj || (o is InkObj && o.kind != InkKind.SIGNATURE) }
        viewModelScope.launch {
            val n = mutate("Delete comments") { PageOps.removeFileComments(it) } ?: return@launch
            var mine = 0
            overlays = overlays.mapValues { (_, l) -> l.filterNot { isComment(it).also { c -> if (c) mine++ } } }
            selection = null
            message = if (n + mine == 0) "There were no comments" else "Deleted ${n + mine} comment${if (n + mine == 1) "" else "s"}"
        }
    }

    // ------------------------------------------------------------------ snapshot

    /** A picture of [r] on the current page at about 200 dpi, written to a shareable file. */
    fun snapshot(r: NRect, onReady: (File) -> Unit) {
        val page = current
        val g = geometry(page)
        viewModelScope.launch {
            busy = "Taking snapshot"
            val f = withContext(pdf) {
                runCatching {
                    val w = (g.displayW * 200f / 72f).toInt().coerceIn(200, 4000)
                    val full = renderLocked(page, w) ?: return@runCatching null
                    val bmp = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
                    val c = android.graphics.Canvas(bmp)
                    c.drawBitmap(full, 0f, 0f, null)
                    // Objects not saved yet belong in the picture too.
                    val objs = overlays[pageIds[page]].orEmpty().filter { it.visible && it !is app.exopdf.pdf.RedactObj }
                    if (objs.isNotEmpty()) {
                        val tmp = PDDocument.load(bytes).use { d ->
                            Baker(ctx, d).bakePage(d.getPage(page), objs)
                            PDDocument().use { one -> one.importPage(d.getPage(page)); one.toBytes() }
                        }
                        val tf = File(workDir, "snap-${System.nanoTime()}.pdf").apply { writeBytes(tmp) }
                        try {
                            ParcelFileDescriptor.open(tf, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                                PdfRenderer(fd).use { pr -> pr.openPage(0).use { it.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) } }
                            }
                        } finally { tf.delete() }
                    }
                    full.recycle()
                    val l = (r.l * bmp.width).toInt().coerceIn(0, bmp.width - 1); val t = (r.t * bmp.height).toInt().coerceIn(0, bmp.height - 1)
                    val cw = (r.w * bmp.width).toInt().coerceIn(1, bmp.width - l); val ch = (r.h * bmp.height).toInt().coerceIn(1, bmp.height - t)
                    val cut = Bitmap.createBitmap(bmp, l, t, cw, ch)
                    val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
                    File(dir, "Snapshot ${java.text.SimpleDateFormat("yyyy-MM-dd HHmmss", java.util.Locale.US).format(java.util.Date())}.png").also { out ->
                        out.outputStream().use { cut.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }.getOrNull()
            }
            busy = null
            if (f == null) message = "That area couldn't be captured" else onReady(f)
        }
    }

    // ------------------------------------------------------------------ pages: crop, resize, order

    /** Maps objects and recognized lines on [pages] from the old page boxes to the new ones (crop changes no content). */
    private fun remapPages(pages: Collection<Int>, oldG: List<PageGeometry>, newG: List<PageGeometry>) {
        val ov = overlays.toMutableMap()
        val oc = ocr.toMutableMap()
        for (i in pages) {
            val a = oldG.getOrNull(i) ?: continue
            val b = newG.getOrNull(i) ?: continue
            val f = { x: Float, y: Float -> val (ux, uy) = a.toUser(x, y); b.toDisplay(ux, uy) }
            val id = pageIds[i]
            ov[id]?.let { list -> ov[id] = list.map { it.mapped(f) } }
            oc[id]?.let { list -> oc[id] = list.map { l -> l.copy(bounds = NRect.of(f(l.bounds.l, l.bounds.t).first, f(l.bounds.l, l.bounds.t).second, f(l.bounds.r, l.bounds.b).first, f(l.bounds.r, l.bounds.b).second)) } }
        }
        overlays = ov; ocr = oc
    }

    fun crop(area: NRect, pages: Collection<Int>) {
        if (!guard()) return
        val before = geoms
        viewModelScope.launch {
            val done = mutate("Crop") { PageOps.crop(it, pages, area) } ?: return@launch
            remapPages(done, before, geoms)
            message = when { done.isEmpty() -> "That area is too small to crop to"; done.size == 1 -> "Page cropped. Show whole pages again from Pages, More."; else -> "${done.size} pages cropped" }
        }
    }

    fun uncrop(pages: Collection<Int>) {
        if (!guard()) return
        val before = geoms
        viewModelScope.launch {
            val done = mutate("Show whole pages") { PageOps.uncrop(it, pages) } ?: return@launch
            remapPages(done, before, geoms)
            message = if (done.isEmpty()) "Those pages show in full already" else "Showing whole pages"
        }
    }

    fun resize(paper: PaperSize, pages: Collection<Int>) {
        if (!guard()) return
        val ids = pageIds; val ov = overlays
        viewModelScope.launch {
            mutate("Resize") { d ->
                // Added objects are laid out for the old size: write them in first.
                bakeLocked(d, pages, ids, ov)
                PageOps.resize(d, pages, paper.w, paper.h)
            } ?: return@launch
            overlays = overlays - pages.map { ids[it] }.toSet()
            ocr = ocr - pages.map { ids[it] }.toSet()
            message = "Resized to ${paper.label}"
        }
    }

    fun reorderPages(order: List<Int>, label: String) {
        if (!guard()) return
        viewModelScope.launch {
            mutate(label) { PageOps.reorder(it, order) } ?: return@launch
            val ids = pageIds
            pageIds = order.map { ids[it] }
            current = order.indexOf(current).coerceAtLeast(0)
        }
    }

    /** Reverses [sel] among themselves, or the whole document when fewer than two are picked. */
    fun reversePages(sel: Set<Int>) {
        val idx = if (sel.size >= 2) sel.sorted() else (0 until pageCount).toList()
        val order = (0 until pageCount).toMutableList()
        idx.zip(idx.reversed()).forEach { (at, from) -> order[at] = from }
        reorderPages(order, "Reverse pages")
    }

    fun swapPages(a: Int, b: Int) {
        val order = (0 until pageCount).toMutableList()
        order[a] = b; order[b] = a
        reorderPages(order, "Swap pages")
    }

    private suspend fun loadOther(uri: Uri): PDDocument? {
        val data = withContext(pdf) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() }
        if (data == null) { message = "Can't read that file"; return null }
        return withContext(pdf) { runCatching { PDDocument.load(data) }.getOrNull() } ?: run { message = "That file isn't a readable PDF, or it has a password"; null }
    }

    /** Takes pages one by one from this file and [uri]: 1, A, 2, B... [reverseOther] for back sides scanned last to first. */
    fun interleave(uri: Uri, reverseOther: Boolean) {
        if (!guard()) return
        viewModelScope.launch {
            val src = loadOther(uri) ?: return@launch
            val n0 = pageCount
            var added = 0
            try {
                mutate("Interleave") { d ->
                    added = PageOps.importAll(d, src)
                    val other = (n0 until n0 + added).toList().let { if (reverseOther) it.reversed() else it }
                    val order = ArrayList<Int>()
                    for (i in 0 until maxOf(n0, added)) { if (i < n0) order.add(i); if (i < added) order.add(other[i]) }
                    PageOps.reorder(d, order)
                    order
                }?.let { order ->
                    val ids = pageIds + List(added) { newId() }
                    pageIds = order.map { ids[it] }
                    message = "Interleaved $added pages"
                }
            } finally { withContext(pdf) { runCatching { src.close() } } }
        }
    }

    /** Swaps [sel] for pages of [uri] ([srcPages] 0-based, or all), placed where the first picked page was. */
    fun replacePages(sel: Set<Int>, uri: Uri, srcPages: List<Int>?) {
        if (!guard()) return
        if (sel.isEmpty()) { message = "Pick the pages to replace first"; return }
        viewModelScope.launch {
            val src = loadOther(uri) ?: return@launch
            val n0 = pageCount
            val gone = sel.sorted()
            try {
                var added = 0
                val order = mutate("Replace pages") { d ->
                    added = PageOps.importAll(d, src, srcPages)
                    val at = gone.first()
                    val keep = (0 until n0).filter { it !in sel }
                    val order = keep.filter { it < at } + (n0 until n0 + added) + keep.filter { it > at }
                    val all = order + gone
                    PageOps.reorder(d, all)
                    repeat(gone.size) { d.removePage(d.numberOfPages - 1) }
                    order
                } ?: return@launch
                val ids = pageIds + List(added) { newId() }
                val goneIds = gone.map { pageIds[it] }.toSet()
                pageIds = order.map { ids[it] }
                overlays = overlays - goneIds; ocr = ocr - goneIds
                current = gone.first().coerceIn(0, pageCount - 1)
                message = "Replaced ${gone.size} page${if (gone.size == 1) "" else "s"} with $added"
            } finally { withContext(pdf) { runCatching { src.close() } } }
        }
    }

    // ------------------------------------------------------------------ margin text, background, watermark

    fun headerFooter(spec: HeaderFooter) {
        if (!guard()) return
        viewModelScope.launch {
            val n = mutate("Header and footer") { PageOps.headerFooter(ctx, it, spec.copy(file = title)) } ?: return@launch
            message = "Added to $n page${if (n == 1) "" else "s"}"
        }
    }

    fun background(argb: Int, pages: Collection<Int>) {
        if (!guard()) return
        viewModelScope.launch {
            val n = mutate("Background") { PageOps.background(it, pages, argb) } ?: return@launch
            message = "Background on $n page${if (n == 1) "" else "s"}"
        }
    }

    fun watermark(w: Watermark, pages: Collection<Int>) {
        if (!guard()) return
        viewModelScope.launch {
            val n = mutate("Watermark") { PageOps.watermark(ctx, it, pages, w) } ?: return@launch
            message = "Watermark on $n page${if (n == 1) "" else "s"}"
        }
    }

    override fun onCleared() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        runCatching { pd?.close() }
        workFile.delete()
        pdf.close()
    }
}
