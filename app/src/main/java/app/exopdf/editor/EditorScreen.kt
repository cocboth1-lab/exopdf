package app.exopdf.editor

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.exopdf.data.SavedStamp
import app.exopdf.data.StampPresets
import app.exopdf.data.Store
import app.exopdf.data.displayName
import app.exopdf.home.BusyPill
import app.exopdf.home.PasswordDialog
import app.exopdf.home.shareFile
import app.exopdf.pdf.NRect
import app.exopdf.pdf.ShapeKind
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PhIcon
import app.exopdf.ui.PrimaryButton
import app.exopdf.ui.SystemBars
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@DrawableRes
private fun Tool.icon(): Int = when (this) {
    Tool.SELECT -> Ph.cursor
    Tool.TEXT -> Ph.textT
    Tool.IMAGE -> Ph.imageSquare
    Tool.SHAPE -> Ph.shapes
    Tool.LINK -> Ph.link
    Tool.CROP -> Ph.crop
    Tool.REDACT -> Ph.rectangle
    Tool.MARKUP -> Ph.textUnderline
    Tool.DRAW -> Ph.penNib
    Tool.MARKER -> Ph.marker
    Tool.NOTE -> Ph.chatCenteredText
    Tool.CALLOUT -> Ph.chatCircleText
    Tool.STAMP -> Ph.stamp
    Tool.SIGN -> Ph.signature
    Tool.FIELDS -> Ph.textbox
    Tool.F_TEXT -> Ph.textbox
    Tool.F_CHECK -> Ph.checkSquare
    Tool.F_RADIO -> Ph.radioButton
    Tool.F_LIST -> Ph.caretCircleDown
    Tool.F_DATE -> Ph.calendarBlank
    Tool.F_SIGN -> Ph.signature
    Tool.SNAP -> Ph.camera
}

/** Sheets and dialogs the editor can show; one at a time. */
private sealed interface Panel {
    data object Bookmarks : Panel
    data object Comments : Panel
    data class Header(val bates: Boolean) : Panel
    data object Watermark : Panel
    data object Background : Panel
    data object Protect : Panel
    data class Resize(val pages: Set<Int>) : Panel
    data class Area(val tool: Tool, val rect: NRect) : Panel
    data class RenameField(val index: Int) : Panel
    data class Snapshot(val file: File) : Panel
    data object NewStamp : Panel
    data class OpenLink(val url: String) : Panel
    data class Replace(val sel: Set<Int>, val uri: Uri, val name: String, val pages: Int) : Panel
    data class Interleave(val uri: Uri, val name: String) : Panel
}

@Composable
fun EditorScreen(vm: EditorViewModel, onClose: () -> Unit) {
    SystemBars(darkBackground = Exo.dark || vm.readMode)
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    val scope = rememberCoroutineScope()

    var inspector by remember { mutableStateOf(false) }
    var focusText by remember { mutableStateOf(false) }
    var fieldsSheet by remember { mutableStateOf(false) }
    var propsSheet by remember { mutableStateOf(false) }
    var sourceOpen by remember { mutableStateOf(false) }
    var sigPad by remember { mutableStateOf(false) }
    var sigMenu by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }
    var closeAfterSave by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var startHandled by rememberSaveable { mutableStateOf(false) }
    var extractBytes by remember { mutableStateOf<ByteArray?>(null) }
    var insertAfter by remember { mutableStateOf(0) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var otherFor by remember { mutableStateOf<Pair<String, Set<Int>>?>(null) }
    var pendingExport by remember { mutableStateOf<ByteArray?>(null) }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) vm.saveTo(uri) else closeAfterSave = false
    }
    val exportWord = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(app.exopdf.pdf.OfficeFormat.WORD.mime)) { uri ->
        uri?.let { u -> vm.exportOffice(app.exopdf.pdf.OfficeFormat.WORD, u) { app.exopdf.home.openElsewhere(ctx, u, app.exopdf.pdf.OfficeFormat.WORD.mime)?.let { vm.message = it } } }
    }
    val exportExcel = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(app.exopdf.pdf.OfficeFormat.EXCEL.mime)) { uri ->
        uri?.let { u -> vm.exportOffice(app.exopdf.pdf.OfficeFormat.EXCEL, u) { app.exopdf.home.openElsewhere(ctx, u, app.exopdf.pdf.OfficeFormat.EXCEL.mime)?.let { vm.message = it } } }
    }
    fun writeExport(uri: Uri?) {
        val b = pendingExport
        pendingExport = null
        if (uri != null && b != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(b) } ?: error("") }.isSuccess }
            vm.message = if (ok) "Saved ${ctx.displayName(uri)}" else "Couldn't write to that location"
        }
    }
    val saveTxt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain"), ::writeExport)
    val saveCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv"), ::writeExport)
    val saveXlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(app.exopdf.pdf.OfficeFormat.EXCEL.mime), ::writeExport)
    fun export(name: String, bytes: ByteArray, mime: String) {
        pendingExport = bytes
        when (mime) { "text/csv" -> saveCsv.launch(name); "text/plain" -> saveTxt.launch(name); else -> saveXlsx.launch(name) }
    }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { it?.let(vm::addImage) }
    val pickStampPicture = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val r = vm.importStampPicture(uri) ?: run { vm.message = "Can't read that picture"; return@launch }
            store.addStamp(SavedStamp(ctx.displayName(uri).substringBeforeLast('.'), 0xFF3346F0.toInt(), r.first, r.second))
            vm.stampPick = StampPresets.size + store.stamps.size - 1
            vm.message = "Picture stamp saved. Tap the page to place it."
        }
    }
    val insertFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let { u -> vm.insertFromFile(u, insertAfter) } }
    val pickOther = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val what = otherFor
        otherFor = null
        if (uri == null || what == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = ctx.displayName(uri)
            if (what.first == "interleave") { panel = Panel.Interleave(uri, name); return@launch }
            val n = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openInputStream(uri)?.use { PDDocument.load(it).use { d -> d.numberOfPages } } }.getOrNull() ?: 0 }
            if (n == 0) { vm.message = "That file isn't a readable PDF, or it has a password"; return@launch }
            panel = Panel.Replace(what.second, uri, name, n)
        }
    }
    val extractTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val b = extractBytes
        extractBytes = null
        if (uri != null && b != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(b) } }.isSuccess }
            vm.message = if (ok) "Pages extracted" else "Couldn't write to that location"
        }
    }

    fun requestSave() = vm.save(onNeedLocation = { saveAs.launch(vm.title.ifBlank { "Document.pdf" }) })
    fun show(p: Panel, edits: Boolean = true) { if (!edits || vm.guard()) panel = p }

    fun back() {
        when {
            vm.readMode -> vm.readMode = false
            sourceOpen -> sourceOpen = false
            vm.findOpen -> vm.closeFind()
            vm.selection != null -> vm.select(null)
            vm.tool != Tool.SELECT && vm.mode != Mode.PAGES -> vm.tool = Tool.SELECT
            vm.mode == Mode.PAGES -> vm.switchMode(Mode.EDIT)
            vm.dirty -> askDiscard = true
            else -> onClose()
        }
    }
    BackHandler { back() }

    LaunchedEffect(vm.loading) {
        if (!vm.loading && vm.error == null && !vm.needsPassword && !startHandled) {
            startHandled = true
            when (vm.startAction) {
                StartAction.FIELDS -> fieldsSheet = true
                StartAction.PROPERTIES -> propsSheet = true
                StartAction.SOURCE -> sourceOpen = true
                StartAction.BOOKMARKS -> panel = Panel.Bookmarks
                StartAction.COMMENTS -> panel = Panel.Comments
                StartAction.HEADER -> show(Panel.Header(false))
                StartAction.BATES -> show(Panel.Header(true))
                StartAction.WATERMARK -> show(Panel.Watermark)
                StartAction.BACKGROUND -> show(Panel.Background)
                StartAction.RESIZE -> show(Panel.Resize(emptySet()))
                StartAction.PROTECT -> show(Panel.Protect)
                else -> Unit
            }
        }
    }
    LaunchedEffect(vm.dirty, closeAfterSave) { if (closeAfterSave && !vm.dirty) onClose() }

    if (sourceOpen) { SourceEditor(vm) { sourceOpen = false }; return }
    if (vm.readMode) { ReadMode(vm); return }

    // Landscape phones are short: the mode tabs move up into the top bar to leave room for the page.
    val compact = LocalConfiguration.current.screenHeightDp < 480
    @Composable fun ModeTabs(modifier: Modifier) {
        Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Mode.entries.forEach { m ->
                val on = vm.mode == m
                Text(m.label, style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize * 0.93f), color = if (on) Exo.BenchOn else Exo.BenchMuted,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) Exo.Bench3 else Color.Transparent)
                        .clickable { if (m == Mode.EDIT || vm.guard()) vm.switchMode(m) }.padding(horizontal = 13.dp, vertical = 8.dp))
            }
        }
    }
    Column(Modifier.fillMaxSize().background(Exo.Bench)) {
      Column(Modifier.background(Exo.BenchBar)) {
        Spacer(Modifier.statusBarsPadding())
        // Top bar
        Row(Modifier.padding(start = 6.dp, end = 10.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Ph.arrowLeft, ::back, tint = Exo.BenchText)
            Column((if (compact) Modifier.width(170.dp) else Modifier.weight(1f)).padding(start = 2.dp)) {
                Text(vm.title.ifBlank { "Opening" }, style = ExoType.bodyStrong.copy(fontSize = ExoType.body.fontSize), color = Exo.BenchText,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(if (vm.dirty) Exo.Marker else Exo.Online))
                    Spacer(Modifier.width(5.dp))
                    Text(if (vm.dirty) "Unsaved changes" else "Saved on device", style = ExoType.tiny, color = Exo.BenchMuted, maxLines = 1)
                }
            }
            if (compact) ModeTabs(Modifier.weight(1f).padding(horizontal = 8.dp))
            // Very narrow phones keep Find in the menu only, so the title still has room.
            if (LocalConfiguration.current.screenWidthDp >= 360)
                IconBtn(Ph.search, { vm.findOpen = !vm.findOpen; if (!vm.findOpen) vm.closeFind() }, tint = if (vm.findOpen) Exo.Cobalt else Exo.BenchText)
            IconBtn(Ph.undo, vm::undo, tint = Exo.BenchText, enabled = vm.canUndo)
            IconBtn(Ph.redo, vm::redo, tint = Exo.BenchText, enabled = vm.canRedo)
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier.height(36.dp).clip(RoundedCornerShape(11.dp)).background(Exo.Cobalt).clickable { requestSave() }.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Save", style = ExoType.bodyStrong, color = Color.White) }
            Box {
                IconBtn(Ph.dotsV, { menu = true }, tint = Exo.BenchText)
                DropdownMenu(menu, { menu = false }) {
                    @Composable fun Item(label: String, @DrawableRes icon: Int, onClick: () -> Unit) =
                        DropdownMenuItem({ Text(label) }, { menu = false; onClick() }, leadingIcon = { PhIcon(icon, size = 18.dp) })
                    Item("Save a copy", Ph.floppy) { saveAs.launch(vm.title.removeSuffix(".pdf") + " copy.pdf") }
                    Item("Share", Ph.share) { vm.shareFile { shareFile(ctx, it) } }
                    Item("Read mode", Ph.bookOpenText) { vm.select(null); vm.readMode = true }
                    HorizontalDivider()
                    Item("Find and replace", Ph.search) { vm.findOpen = true }
                    Item("Bookmarks", Ph.bookmarksSimple) { panel = Panel.Bookmarks }
                    Item("Comments", Ph.chatCircleText) { panel = Panel.Comments }
                    Item("Snapshot", Ph.camera) { vm.select(null); if (vm.mode == Mode.PAGES) vm.switchMode(Mode.EDIT); vm.tool = Tool.SNAP }
                    HorizontalDivider()
                    Item("Header and footer", Ph.rows) { show(Panel.Header(false)) }
                    Item("Bates numbering", Ph.hash) { show(Panel.Header(true)) }
                    Item("Watermark", Ph.drop) { show(Panel.Watermark) }
                    Item("Background", Ph.bucket) { show(Panel.Background) }
                    Item("Password and limits", Ph.lockKey) { show(Panel.Protect) }
                    HorizontalDivider()
                    Item("Export to Word", Ph.fileDoc) { exportWord.launch(vm.title.removeSuffix(".pdf") + ".docx") }
                    Item("Export to Excel", Ph.fileXls) { exportExcel.launch(vm.title.removeSuffix(".pdf") + ".xlsx") }
                    Item("Read text on all pages", Ph.scan) { vm.recognizeAll() }
                    Item("Copy page text", Ph.copy) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(vm.pageText())); vm.message = "Page text copied" }
                    Item("Fill form fields", Ph.textbox) { fieldsSheet = true }
                    Item("Document properties", Ph.info) { propsSheet = true }
                    Item("Edit page source", Ph.code) { if (vm.guard()) sourceOpen = true }
                    Item("Objects on this page", Ph.stack) { vm.select(null); inspector = true }
                }
            }
        }
        // Modes
        if (!compact) ModeTabs(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp))
        if (vm.findOpen && vm.mode != Mode.PAGES) FindBar(vm)
        if (!Exo.dark) Box(Modifier.fillMaxWidth().height(1.dp).background(Exo.BenchLine))
      }
        // Workspace
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                vm.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = Exo.Cobalt)
                vm.error != null -> Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    PhIcon(Ph.warning, tint = Exo.Marker, size = 34.dp)
                    Spacer(Modifier.height(10.dp))
                    Text("This file couldn't be opened", style = ExoType.title, color = Exo.BenchText)
                    Text(vm.error.orEmpty(), style = ExoType.small, color = Exo.BenchMuted, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
                    PrimaryButton("Close", onClose)
                }
                vm.needsPassword -> Unit
                vm.mode == Mode.PAGES -> PagesView(
                    vm,
                    onExtract = { sel -> scope.launch { vm.extractPages(sel)?.let { extractBytes = it; extractTo.launch(vm.title.removeSuffix(".pdf") + " pages.pdf") } } },
                    onInsertFile = { after -> insertAfter = after; insertFile.launch(arrayOf("application/pdf")) },
                    onMore = { what, sel ->
                        when (what) {
                            "replace" -> if (sel.isEmpty()) vm.message = "Pick the pages to replace first" else { otherFor = "replace" to sel; pickOther.launch(arrayOf("application/pdf")) }
                            "interleave" -> { otherFor = "interleave" to sel; pickOther.launch(arrayOf("application/pdf")) }
                            "swap" -> if (sel.size != 2) vm.message = "Pick exactly two pages to swap" else sel.sorted().let { vm.swapPages(it[0], it[1]) }
                            "reverse" -> vm.reversePages(sel)
                            "resize" -> show(Panel.Resize(sel))
                            "crop" -> { sel.minOrNull()?.let { vm.goTo(it) }; vm.switchMode(Mode.EDIT); vm.tool = Tool.CROP; vm.message = "Drag over the part to keep" }
                            "uncrop" -> vm.uncrop(sel.ifEmpty { (0 until vm.pageCount).toSet() })
                        }
                    },
                )
                else -> PageViewport(
                    vm, store.penOnly,
                    onInspector = { focusText = false; inspector = true },
                    onEditText = { focusText = true; inspector = true },
                    onArea = { tool, r ->
                        when (tool) {
                            Tool.STAMP -> {
                                val all = StampPresets + store.stamps
                                vm.placeStamp(r.l, r.t, all[vm.stampPick.coerceIn(0, all.lastIndex)])
                            }
                            Tool.SNAP -> vm.snapshot(r) { f -> panel = Panel.Snapshot(f) }
                            else -> panel = Panel.Area(tool, r)
                        }
                    },
                    onFieldAction = { what ->
                        when (what) {
                            "rename" -> (vm.selection as? Sel.Field)?.let { panel = Panel.RenameField(it.index) }
                            "fill" -> fieldsSheet = true
                            "link" -> vm.selectedLink?.let { l ->
                                val p = l.page
                                if (p != null) { vm.select(null); vm.goTo(p) } else panel = Panel.OpenLink(l.target)
                            }
                        }
                    },
                )
            }
            vm.busy?.let { BusyPill(it, Modifier.align(Alignment.TopCenter).padding(top = 12.dp)) }
            vm.message?.let { msg ->
                LaunchedEffect(msg) { delay(3200); if (vm.message == msg) vm.message = null }
                Text(msg, style = ExoType.bodyStrong, color = Exo.Ink,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 58.dp, start = 24.dp, end = 24.dp)
                        .clip(RoundedCornerShape(12.dp)).background(Exo.Paper).padding(horizontal = 16.dp, vertical = 11.dp))
            }
        }
        if (vm.mode != Mode.PAGES && !vm.loading && vm.error == null) {
            if (!Exo.dark) Box(Modifier.fillMaxWidth().height(1.dp).background(Exo.BenchLine))
            if (vm.restricted != null) {
                Row(
                    Modifier.fillMaxWidth().background(Exo.BenchRail).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhIcon(Ph.lock, tint = Exo.BenchMuted, size = 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Read only", style = ExoType.bodyStrong, color = Exo.BenchText)
                        Text("The file's owner limits ${vm.restricted!!.limits().joinToString(", ").ifEmpty { "changes" }}.", style = ExoType.small, color = Exo.BenchMuted)
                    }
                    PrimaryButton("Unlock", { vm.askOwner = true })
                }
            } else {
                ToolOptions(vm, onNewWords = { panel = Panel.NewStamp }, onNewPicture = { pickStampPicture.launch("image/*") })
                Row(
                    Modifier.fillMaxWidth().background(Exo.BenchRail).horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    vm.mode.tools().forEach { t ->
                        Box {
                            RailButton(t.label, t.icon(), vm.tool == t) {
                                when (t) {
                                    Tool.IMAGE -> pickImage.launch("image/*")
                                    Tool.FIELDS -> fieldsSheet = true
                                    Tool.SIGN -> if (store.signature != null) sigMenu = true else sigPad = true
                                    else -> { vm.tool = t; vm.select(null) }
                                }
                            }
                            if (t == Tool.SIGN) DropdownMenu(sigMenu, { sigMenu = false }) {
                                DropdownMenuItem({ Text("Place my signature") }, { sigMenu = false; vm.placeSignature(); vm.tool = Tool.SELECT })
                                DropdownMenuItem({ Text("Draw a new signature") }, { sigMenu = false; sigPad = true })
                            }
                        }
                    }
                    Box(Modifier.padding(horizontal = 6.dp).width(1.dp).height(30.dp).background(Exo.BenchLine))
                    RailButton("Layers", Ph.stack, false) { inspector = true; focusText = false }
                }
            }
        }
        Spacer(Modifier.fillMaxWidth().background(Exo.BenchRail).navigationBarsPadding())
    }

    if (inspector) InspectorSheet(vm, focusText) { inspector = false }
    if (fieldsSheet) FieldsSheet(vm, onExport = ::export) { fieldsSheet = false }
    if (propsSheet) PropsSheet(vm) { propsSheet = false }
    if (sigPad) SignaturePad(onSave = { sig -> store.saveSignature(sig); sigPad = false; vm.placeSignature(); vm.tool = Tool.SELECT }, onDismiss = { sigPad = false })
    if (vm.askOwner) OwnerPasswordDialog(vm)
    when (val p = panel) {
        null -> Unit
        Panel.Bookmarks -> BookmarksSheet(vm) { panel = null }
        Panel.Comments -> CommentsSheet(vm, ::export) { panel = null }
        is Panel.Header -> HeaderFooterSheet(vm, p.bates) { panel = null }
        Panel.Watermark -> WatermarkSheet(vm) { panel = null }
        Panel.Background -> BackgroundSheet(vm) { panel = null }
        Panel.Protect -> ProtectSheet(vm) { panel = null }
        is Panel.Resize -> ResizeSheet(vm, p.pages) { panel = null }
        is Panel.Area -> when {
            p.tool == Tool.LINK -> LinkDialog(vm, p.rect) { panel = null }
            p.tool == Tool.CROP -> CropDialog(vm, p.rect) { panel = null }
            p.tool.newField != null -> FieldDialog(vm, p.tool, p.rect) { panel = null }
            else -> panel = null
        }
        is Panel.RenameField -> TextPrompt("Rename field", "Name", vm.fieldBoxes.getOrNull(p.index)?.name.orEmpty(), "Rename",
            note = "The name labels its answer when answers are exported.") { t -> panel = null; if (!t.isNullOrBlank()) vm.renameField(p.index, t) }
        is Panel.Snapshot -> SnapshotDialog(p.file, onShare = {
            val f = p.file
            panel = null
            runCatching {
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }, "Share snapshot"))
            }
        }) { panel = null; vm.message = "Drag over another area, or pick another tool" }
        Panel.NewStamp -> CustomStampDialog { s ->
            panel = null
            if (s != null) { store.addStamp(s); vm.stampPick = StampPresets.size + store.stamps.size - 1 }
        }
        is Panel.OpenLink -> AlertDialog(
            onDismissRequest = { panel = null }, containerColor = Exo.Paper,
            title = { Text("Open this link?", style = ExoType.title) },
            text = { Text(p.url, style = ExoType.body, color = Exo.Ink2) },
            confirmButton = {
                TextButton({
                    panel = null
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(p.url))) }.onFailure { vm.message = "No app here can open that link" }
                }) { Text("Open", color = Exo.Cobalt) }
            },
            dismissButton = { TextButton({ panel = null }) { Text("Cancel", color = Exo.Ink2) } },
        )
        is Panel.Replace -> ReplaceDialog(vm, p.sel, p.name, p.pages, onGo = { idx -> panel = null; vm.replacePages(p.sel, p.uri, idx) }) { panel = null }
        is Panel.Interleave -> InterleaveDialog(p.name, onGo = { rev -> panel = null; vm.interleave(p.uri, rev) }) { panel = null }
    }
    if (vm.needsPassword) PasswordDialog(
        title = "This PDF is protected",
        body = "Enter its password to open it. When you save, ExoPdf keeps the same password on the file.",
        confirm = "Open",
        onDone = { pw -> if (pw == null) onClose() else vm.submitPassword(pw) },
    )
    if (askDiscard) AlertDialog(
        onDismissRequest = { askDiscard = false },
        containerColor = Exo.Paper,
        title = { Text("Save changes?", style = ExoType.title) },
        text = { Text("Your edits to ${vm.title} aren't saved yet.", style = ExoType.body, color = Exo.Ink2) },
        confirmButton = { TextButton({ askDiscard = false; closeAfterSave = true; requestSave() }) { Text("Save", color = Exo.Cobalt) } },
        dismissButton = {
            Row {
                TextButton({ askDiscard = false; onClose() }) { Text("Discard", color = Exo.Signal) }
                TextButton({ askDiscard = false }) { Text("Keep editing", color = Exo.Ink2) }
            }
        },
    )
}

@Composable
private fun RailButton(label: String, @DrawableRes icon: Int, on: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(62.dp).height(58.dp).clip(RoundedCornerShape(14.dp)).background(if (on) Exo.Cobalt else Color.Transparent).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PhIcon(icon, tint = if (on) Color.White else Exo.BenchMuted, size = 23.dp)
        Spacer(Modifier.height(4.dp))
        Text(label, style = ExoType.tiny, color = if (on) Color.White else Exo.BenchMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Quick settings for the active tool, shown just above the rail. */
@Composable
private fun ToolOptions(vm: EditorViewModel, onNewWords: () -> Unit, onNewPicture: () -> Unit) {
    val tool = vm.tool
    if (tool == Tool.SELECT || tool == Tool.IMAGE || tool == Tool.SIGN || tool == Tool.FIELDS) return
    Row(
        Modifier.fillMaxWidth().background(Exo.Bench2).horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        @Composable fun Hint(t: String) = Text(t, style = ExoType.small, color = Exo.BenchMuted)
        when (tool) {
            Tool.DRAW -> {
                ColorDots(listOf(0xFF1F3AA8, 0xFF23262E, 0xFFB3261E, 0xFF1E7F4F, 0xFF3346F0).map { it.toInt() }, vm.penColor) { vm.penColor = it }
                Spacer(Modifier.width(6.dp))
                listOf(1f, 2f, 4f).forEach { w ->
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(if (vm.penWidth == w) Exo.Bench3 else Color.Transparent).clickable { vm.penWidth = w },
                        contentAlignment = Alignment.Center,
                    ) { Box(Modifier.size((w * 2.5f + 3f).dp).clip(CircleShape).background(Exo.BenchText)) }
                }
            }
            Tool.MARKER -> ColorDots(listOf(0xFFFFD84A, 0xFF7CE38B, 0xFFFF8FB1, 0xFF7FC8FF).map { it.toInt() }, vm.markerColor) { vm.markerColor = it }
            Tool.SHAPE -> {
                ShapeKind.entries.forEach { k ->
                    val on = vm.shapeKind == k
                    val ic = when (k) { ShapeKind.RECT -> Ph.square; ShapeKind.ELLIPSE -> Ph.circle; ShapeKind.LINE -> Ph.line; ShapeKind.ARROW -> Ph.arrow }
                    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Exo.Bench3 else Color.Transparent).clickable { vm.shapeKind = k },
                        contentAlignment = Alignment.Center) { PhIcon(ic, tint = if (on) Exo.BenchOn else Exo.BenchMuted, size = 20.dp) }
                }
                Spacer(Modifier.width(6.dp))
                ColorDots(listOf(0xFFB3261E, 0xFF1F3AA8, 0xFF23262E, 0xFF1E7F4F).map { it.toInt() }, vm.shapeColor) { vm.shapeColor = it }
            }
            Tool.TEXT -> {
                Hint("Tap the page where the text should go")
                ColorDots(listOf(0xFF23262E, 0xFF1F3AA8, 0xFFB3261E).map { it.toInt() }, vm.textColor) { vm.textColor = it }
            }
            Tool.REDACT -> Hint("Drag over anything to remove it for good when you save")
            Tool.LINK -> Hint("Drag over the area people should tap")
            Tool.CROP -> Hint("Drag over the part of the page to keep")
            Tool.SNAP -> Hint("Drag over the area to capture as a picture")
            Tool.MARKUP -> MarkupOptions(vm)
            Tool.NOTE, Tool.CALLOUT -> NoteOptions(vm)
            Tool.STAMP -> StampOptions(vm, onNewWords, onNewPicture)
            else -> if (tool.newField != null) Hint("Tap to place a ${tool.label.lowercase()}, or drag out its size")
        }
    }
}

@Composable
private fun ColorDots(colors: List<Int>, selected: Int, onPick: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        colors.forEach { c ->
            val on = c == selected
            Box(
                Modifier.size(28.dp).then(if (on) Modifier.border(2.dp, Exo.BenchText, CircleShape).padding(4.dp) else Modifier)
                    .clip(CircleShape).background(Color(c)).clickable { onPick(c) },
            )
        }
    }
}

/** Full screen reading: no toolbars. On a wide screen, two pages side by side. */
@Composable
private fun ReadMode(vm: EditorViewModel) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val c = window?.let { WindowCompat.getInsetsController(it, view) }
        c?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        c?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { c?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    val cfg = LocalConfiguration.current
    val spread = cfg.screenWidthDp >= 600 && cfg.screenWidthDp > cfg.screenHeightDp && vm.pageCount > 1
    LaunchedEffect(Unit) { vm.tool = Tool.SELECT; vm.select(null) }
    Box(Modifier.fillMaxSize().background(Color(0xFF15181F))) {
        if (spread) ReadSpread(vm) else PageViewport(vm, false, onInspector = {}, onEditText = {}, showHud = false)
        Row(
            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(10.dp).clip(RoundedCornerShape(12.dp)).background(Color(0x99000000))
                .clickable { vm.readMode = false }.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${vm.current + 1} / ${vm.pageCount}", style = ExoType.label, color = Color.White)
            Spacer(Modifier.width(10.dp))
            PhIcon(Ph.x, tint = Color.White, size = 16.dp)
        }
    }
}

/** Two pages side by side; swipe to turn two at a time. The first page stands alone, like a cover. */
@Composable
private fun ReadSpread(vm: EditorViewModel) {
    val left = if (vm.current == 0) -1 else vm.current - (vm.current + 1) % 2
    val right = left + 1
    var drag by remember { mutableStateOf(0f) }
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(left) {
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = {
                    if (kotlin.math.abs(drag) > 80f) {
                        val next = if (drag < 0) (if (left < 0) 1 else left + 2) else (if (left <= 1) 0 else left - 2)
                        if (next in 0 until vm.pageCount) vm.goTo(next)
                    }
                },
            ) { _, d -> drag += d }
        },
    ) {
        val w = constraints.maxWidth.toFloat()
        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            listOf(left, right).forEach { i ->
                if (i < 0 || i >= vm.pageCount) { Spacer(Modifier.weight(1f)); return@forEach }
                val g = vm.geometry(i)
                val bmp by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, vm.version, i) {
                    value = vm.renderPage(i, (w / 2f).toInt().coerceIn(300, 2000))?.asImageBitmap()
                }
                Box(Modifier.weight(1f).fillMaxSize(), contentAlignment = if (i == left) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.padding(horizontal = 3.dp).aspectRatio(g.displayW / g.displayH).background(Color.White)) {
                        bmp?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
                    }
                }
            }
        }
    }
}
