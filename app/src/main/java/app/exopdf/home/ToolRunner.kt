package app.exopdf.home

import app.exopdf.books.BOOK_TYPES
import app.exopdf.books.BookToPdf
import app.exopdf.books.cacheCopy
import app.exopdf.books.nameOf
import app.exopdf.pdf.writeReplacing
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.exopdf.AppViewModel
import app.exopdf.data.displayName
import app.exopdf.data.formatSize
import app.exopdf.editor.StartAction
import app.exopdf.pdf.Export
import app.exopdf.pdf.OfficeFormat
import app.exopdf.pdf.PdfTools
import app.exopdf.pdf.decodeImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One file waiting in the merge list. */
data class MergeItem(val uri: Uri, val name: String, val size: Long, val pages: Int?, val thumb: Bitmap?)

enum class FileTool(val opens: StartAction? = null) {
    TO_WORD, TO_EXCEL, OCR, MERGE, IMAGES, BOOK_TO_PDF, COMPRESS, PROTECT, STRIP, FLATTEN, REPAIR, TO_IMAGES, FIELDS, PROPERTIES, SOURCE, REDACT,
    // Tools that open the file in the editor, ready to use.
    FIND(StartAction.FIND), BOOKMARKS(StartAction.BOOKMARKS), LINKS(StartAction.LINKS), STAMPS(StartAction.STAMPS),
    COMMENTS(StartAction.COMMENTS), FORMS(StartAction.FORMS), HEADER(StartAction.HEADER), BATES(StartAction.BATES),
    WATERMARK(StartAction.WATERMARK), BACKGROUND(StartAction.BACKGROUND), CROP(StartAction.CROP), RESIZE(StartAction.RESIZE),
}

/**
 * Runs the file-in, file-out tools: pick input, process on a background thread,
 * ask where to save, then open the result.
 */
class ToolRunner(private val ctx: Context, private val scope: CoroutineScope, private val appVm: AppViewModel) {
    var busy by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    var askPassword by mutableStateOf(false)

    /** Merge works as a list: pick one PDF, then add more from anywhere with +. */
    val mergeItems = mutableStateListOf<MergeItem>()
    var showMerge by mutableStateOf(false)

    internal var pending: FileTool? = null
    internal var pickedPdf: Uri? = null
    private var output: ByteArray? = null
    private var outputName = "document.pdf"
    private var outputMime = "application/pdf"
    internal var reportAfterSave: String? = null

    internal lateinit var launchPdf: () -> Unit
    internal lateinit var launchPdfs: () -> Unit
    internal lateinit var launchImages: () -> Unit
    internal lateinit var launchBook: () -> Unit
    internal lateinit var launchCreate: (String) -> Unit
    internal lateinit var launchCreateOffice: (OfficeFormat, String) -> Unit
    internal lateinit var launchTree: () -> Unit

    fun start(tool: FileTool) {
        pending = tool
        when (tool) {
            FileTool.MERGE -> { mergeItems.clear(); launchPdf() }
            FileTool.IMAGES -> launchImages()
            FileTool.BOOK_TO_PDF -> launchBook()
            else -> launchPdf()
        }
    }

    private fun read(uri: Uri): ByteArray = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("Can't read file")

    private fun baseName(uri: Uri) = ctx.displayName(uri).removeSuffix(".pdf").removeSuffix(".PDF")

    private fun process(label: String, name: String, report: ((ByteArray) -> String)? = null, office: OfficeFormat? = null, work: suspend () -> ByteArray) {
        scope.launch {
            busy = label
            val result = withContext(Dispatchers.IO) { runCatching { work() } }
            busy = null
            result.onSuccess { bytes ->
                output = bytes
                outputName = name
                outputMime = office?.mime ?: "application/pdf"
                reportAfterSave = report?.invoke(bytes)
                if (office != null) launchCreateOffice(office, name) else launchCreate(name)
            }.onFailure { message = "$label failed: ${it.message ?: it.javaClass.simpleName}" }
        }
    }

    internal fun onPdfPicked(uri: Uri?) {
        uri ?: return
        val tool = pending ?: return
        pickedPdf = uri
        val base = baseName(uri)
        tool.opens?.let { appVm.open(uri, it); return }
        when (tool) {
            FileTool.COMPRESS -> {
                val before = runCatching { read(uri).size.toLong() }.getOrDefault(0L)
                process("Compressing", "$base-compressed.pdf", { if (it.size.toLong() >= before) "This file is already as small as it gets, so the original was kept" else "Compressed from ${formatSize(before)} to ${formatSize(it.size.toLong())}" }) { PdfTools.compress(read(uri)) }
            }
            FileTool.PROTECT -> askPassword = true
            FileTool.STRIP -> process("Removing metadata", "$base-clean.pdf") { PdfTools.stripMetadata(read(uri)) }
            FileTool.FLATTEN -> process("Flattening", "$base-flat.pdf") { PdfTools.flattenForms(read(uri)) }
            FileTool.REPAIR -> process("Repairing", "$base-repaired.pdf") { PdfTools.repair(read(uri)) }
            FileTool.TO_IMAGES -> launchTree()
            FileTool.FIELDS -> appVm.open(uri, StartAction.FIELDS)
            FileTool.PROPERTIES -> appVm.open(uri, StartAction.PROPERTIES)
            FileTool.SOURCE -> appVm.open(uri, StartAction.SOURCE)
            FileTool.REDACT -> appVm.open(uri, StartAction.REDACT)
            FileTool.MERGE -> addToMerge(listOf(uri))
            FileTool.TO_WORD, FileTool.TO_EXCEL -> {
                val f = if (tool == FileTool.TO_WORD) OfficeFormat.WORD else OfficeFormat.EXCEL
                process("Converting to ${f.label}", "$base.${f.ext}", office = f) {
                    Export.build(ctx, read(uri), f) { busy = it }
                }
            }
            FileTool.OCR -> appVm.open(uri, StartAction.OCR)
            else -> Unit
        }
    }

    internal fun onProtection(p: app.exopdf.pdf.Protection?) {
        askPassword = false
        val uri = pickedPdf ?: return
        p ?: return
        process("Encrypting", "${baseName(uri)}-protected.pdf") { PdfTools.protect(read(uri), p) }
    }

    /** Opens the file picker again; every file picked is added to the end of the merge list. */
    fun addMoreToMerge() { pending = FileTool.MERGE; launchPdfs() }

    internal fun onPdfsPicked(uris: List<Uri>) {
        if (uris.isNotEmpty()) addToMerge(uris)
    }

    private fun addToMerge(uris: List<Uri>) {
        scope.launch {
            val items = withContext(Dispatchers.IO) { uris.map { mergeInfo(it) } }
            mergeItems.addAll(items)
            showMerge = true
        }
    }

    private fun mergeInfo(uri: Uri): MergeItem {
        val size = runCatching { ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L }.getOrDefault(-1L)
        var pages: Int? = null
        var thumb: Bitmap? = null
        runCatching {
            ctx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                PdfRenderer(pfd).use { r ->
                    pages = r.pageCount
                    if (r.pageCount > 0) r.openPage(0).use { p ->
                        val scale = 120f / maxOf(p.width, p.height)
                        val bmp = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        thumb = bmp
                    }
                }
            }
        }
        return MergeItem(uri, ctx.displayName(uri), size, pages, thumb)
    }

    fun moveMergeItem(from: Int, to: Int) {
        if (from !in mergeItems.indices || to !in mergeItems.indices) return
        mergeItems.add(to, mergeItems.removeAt(from))
    }

    fun closeMerge() { showMerge = false; mergeItems.clear() }

    fun runMerge() {
        val uris = mergeItems.map { it.uri }
        if (uris.size < 2) { message = "Add at least one more PDF to merge"; return }
        showMerge = false
        process("Merging ${uris.size} files", "${baseName(uris.first())}-merged.pdf") { PdfTools.merge(uris.map { read(it) }) }
        mergeItems.clear()
    }

    internal fun onBookPicked(uri: Uri?) {
        uri ?: return
        val name = ctx.nameOf(uri)
        process("Converting", name.substringBeforeLast('.') + ".pdf") {
            val f = ctx.cacheCopy(uri)
            try { BookToPdf.convert(ctx, f, name) { busy = it } } finally { f.delete() }
        }
    }

    internal fun onImagesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        process("Building PDF", "Images.pdf") {
            val bitmaps = uris.mapNotNull { decodeImage(ctx.contentResolver, it) }
            if (bitmaps.isEmpty()) error("No readable images")
            PdfTools.imagesToPdf(bitmaps)
        }
    }

    internal fun onCreated(uri: Uri?) {
        val bytes = output ?: return
        output = null
        if (uri == null) return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.writeReplacing(uri, bytes) }.isSuccess
            }
            if (!ok) { message = "Couldn't write to that location"; return@launch }
            message = reportAfterSave ?: "Saved $outputName"
            if (outputMime == "application/pdf") appVm.open(uri)
            else openElsewhere(ctx, uri, outputMime)?.let { message = it }
        }
    }

    internal fun onTree(tree: Uri?) {
        val src = pickedPdf ?: return
        tree ?: return
        scope.launch {
            busy = "Exporting pages"
            val n = withContext(Dispatchers.IO) {
                runCatching {
                    val base = baseName(src)
                    val tmp = File(ctx.cacheDir, "export-${System.nanoTime()}.pdf").apply { writeBytes(read(src)) }
                    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                    var count = 0
                    ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        PdfRenderer(pfd).use { r ->
                            for (i in 0 until r.pageCount) {
                                r.openPage(i).use { page ->
                                    val scale = 2.5f
                                    val bmp = Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888)
                                    bmp.eraseColor(Color.WHITE)
                                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                                    val doc = DocumentsContract.createDocument(ctx.contentResolver, parent, "image/png", "$base-p${i + 1}.png")
                                    if (doc != null) {
                                        ctx.contentResolver.openOutputStream(doc)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                        count++
                                    }
                                    bmp.recycle()
                                }
                            }
                        }
                    }
                    tmp.delete()
                    count
                }
            }
            busy = null
            message = n.fold({ "Exported $it page images" }, { "Export failed: ${it.message}" })
        }
    }
}

/** Opens a saved file in another app. Returns a message if no app can open it. */
fun openElsewhere(ctx: Context, uri: Uri, mime: String): String? = try {
    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    null
} catch (e: android.content.ActivityNotFoundException) {
    "Saved. Install Word, Excel or Google Docs/Sheets to open it."
}

@Composable
fun rememberToolRunner(appVm: AppViewModel): ToolRunner {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val runner = remember { ToolRunner(ctx, scope, appVm) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { runner.onPdfPicked(it) }
    val pdfs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { runner.onPdfsPicked(it) }
    val images = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { runner.onImagesPicked(it) }
    val book = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { runner.onBookPicked(it) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { runner.onCreated(it) }
    val docx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(OfficeFormat.WORD.mime)) { runner.onCreated(it) }
    val xlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(OfficeFormat.EXCEL.mime)) { runner.onCreated(it) }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { runner.onTree(it) }
    runner.launchPdf = { pdf.launch(arrayOf("application/pdf")) }
    runner.launchPdfs = { pdfs.launch(arrayOf("application/pdf")) }
    runner.launchImages = { images.launch("image/*") }
    runner.launchBook = { book.launch(BOOK_TYPES) }
    runner.launchCreate = { create.launch(it) }
    runner.launchCreateOffice = { f, name -> if (f == OfficeFormat.WORD) docx.launch(name) else xlsx.launch(name) }
    runner.launchTree = { tree.launch(null) }
    return runner
}
