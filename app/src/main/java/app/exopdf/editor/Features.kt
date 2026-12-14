package app.exopdf.editor

import android.content.ClipData
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.exopdf.data.SavedStamp
import app.exopdf.data.StampPresets
import app.exopdf.data.Store
import app.exopdf.pdf.Bookmark
import app.exopdf.pdf.Export
import app.exopdf.pdf.HeaderFooter
import app.exopdf.pdf.MarkKind
import app.exopdf.pdf.NRect
import app.exopdf.pdf.NewField
import app.exopdf.pdf.PaperSize
import app.exopdf.pdf.Permissions
import app.exopdf.pdf.Protection
import app.exopdf.pdf.Watermark
import app.exopdf.ui.BoxField
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.FieldLabel
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PhIcon
import app.exopdf.ui.PrimaryButton
import app.exopdf.ui.SecondaryButton
import app.exopdf.ui.Segmented
import app.exopdf.ui.Stepper
import app.exopdf.ui.SwatchRow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// ---------------------------------------------------------------------------- shared bits

@Composable
private fun DialogShell(title: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Exo.Paper,
        title = { Text(title, style = ExoType.title, color = Exo.Ink) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        confirmButton = { TextButton(onConfirm, enabled = enabled) { Text(confirm, color = if (enabled) Exo.Cobalt else Exo.Mist) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = Exo.Ink2) } },
    )
}

@Composable
private fun Note(text: String) = Text(text, style = ExoType.small, color = Exo.Mist, modifier = Modifier.padding(bottom = 10.dp))

@Composable
private fun ErrorLine(text: String?) { if (text != null) Text(text, style = ExoType.small, color = Exo.Signal, modifier = Modifier.padding(top = 8.dp)) }

/** "This page" or "All pages". */
@Composable
fun ScopePicker(all: Boolean, onAll: (Boolean) -> Unit) = Segmented(listOf("This page", "All pages"), if (all) 1 else 0, { onAll(it == 1) })

@Composable
private fun ToggleRow(label: String, sub: String? = null, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = ExoType.bodyStrong, color = Exo.Ink)
            if (sub != null) Text(sub, style = ExoType.small, color = Exo.Mist)
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Exo.Cobalt))
    }
}

/** Parses "1-3, 5" into 0-based page indices within [count]; null when it doesn't read. */
fun parsePages(text: String, count: Int): List<Int>? {
    if (text.isBlank()) return null
    val out = ArrayList<Int>()
    for (part in text.split(',')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        val range = p.split('-').map { it.trim().toIntOrNull() ?: return null }
        when (range.size) {
            1 -> out.add(range[0] - 1)
            2 -> { val (a, b) = range; if (a > b) return null; for (i in a..b) out.add(i - 1) }
            else -> return null
        }
    }
    return out.takeIf { it.isNotEmpty() && it.all { i -> i in 0 until count } }
}

// ---------------------------------------------------------------------------- find and replace

@Composable
fun FindBar(vm: EditorViewModel) {
    var replaceOpen by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(vm.findQuery, vm.findOpts) { delay(350); vm.find(vm.findQuery) }
    Column(Modifier.fillMaxWidth().background(Exo.Bench2).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(11.dp)).background(Exo.BenchRail).padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhIcon(Ph.search, tint = Exo.BenchMuted, size = 17.dp)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (vm.findQuery.isEmpty()) Text("Find in document", style = ExoType.body, color = Exo.BenchMuted)
                    BasicTextField(
                        vm.findQuery, { vm.findQuery = it }, singleLine = true,
                        textStyle = ExoType.body.copy(color = Exo.BenchText), cursorBrush = SolidColor(Exo.Cobalt),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { vm.nextHit(1) }),
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    )
                }
                if (vm.searching) CircularProgressIndicator(Modifier.size(14.dp), color = Exo.Cobalt, strokeWidth = 2.dp)
                else if (vm.findQuery.isNotEmpty()) Text(
                    if (vm.hits.isEmpty()) "None" else "${vm.hitIndex + 1} of ${vm.hits.size}",
                    style = ExoType.label, color = Exo.BenchMuted,
                )
            }
            IconBtn(Ph.caretDown, { vm.nextHit(-1) }, Modifier.rotate(180f), tint = Exo.BenchText, enabled = vm.hits.isNotEmpty(), size = 38.dp, iconSize = 18.dp)
            IconBtn(Ph.caretDown, { vm.nextHit(1) }, tint = Exo.BenchText, enabled = vm.hits.isNotEmpty(), size = 38.dp, iconSize = 18.dp)
            IconBtn(Ph.x, vm::closeFind, tint = Exo.BenchText, size = 38.dp, iconSize = 18.dp)
        }
        Row(Modifier.padding(top = 7.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Chip("Match case", vm.findOpts.matchCase) { vm.findOpts = vm.findOpts.copy(matchCase = it) }
            Chip("Whole words", vm.findOpts.wholeWord) { vm.findOpts = vm.findOpts.copy(wholeWord = it) }
            Chip("Replace", replaceOpen) { replaceOpen = it }
        }
        if (replaceOpen) Row(Modifier.padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(11.dp)).background(Exo.BenchRail).padding(horizontal = 11.dp), contentAlignment = Alignment.CenterStart) {
                if (replacement.isEmpty()) Text("Replace with", style = ExoType.body, color = Exo.BenchMuted)
                BasicTextField(replacement, { replacement = it }, singleLine = true, textStyle = ExoType.body.copy(color = Exo.BenchText),
                    cursorBrush = SolidColor(Exo.Cobalt), modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.width(6.dp))
            SmallAction("Replace", vm.hitIndex >= 0) { vm.replace(replacement, all = false) }
            Spacer(Modifier.width(6.dp))
            SmallAction("All", vm.hits.isNotEmpty(), primary = true) { vm.replace(replacement, all = true) }
        }
    }
}

@Composable
fun Chip(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Text(
        label, style = ExoType.label, color = if (on) Exo.BenchOn else Exo.BenchMuted,
        modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) Exo.Bench3 else Color.Transparent)
            .border(1.dp, if (on) Color.Transparent else Exo.BenchLine, RoundedCornerShape(9.dp))
            .clickable { onChange(!on) }.padding(horizontal = 11.dp, vertical = 7.dp),
    )
}

@Composable
private fun SmallAction(label: String, enabled: Boolean, primary: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).clip(RoundedCornerShape(11.dp)).background(if (primary && enabled) Exo.Cobalt else Exo.Bench3)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = ExoType.bodyStrong, color = if (primary && enabled) Color.White else if (enabled) Exo.BenchText else Exo.BenchMuted) }
}

// ---------------------------------------------------------------------------- links, crop, fields

@Composable
fun LinkDialog(vm: EditorViewModel, rect: NRect, onDone: () -> Unit) {
    var toPage by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("https://") }
    var page by remember { mutableStateOf("${(vm.current + 2).coerceAtMost(vm.pageCount)}") }
    var err by remember { mutableStateOf<String?>(null) }
    DialogShell("Add link", "Add link", {
        if (toPage) {
            val p = page.trim().toIntOrNull()
            if (p == null || p !in 1..vm.pageCount) { err = "Pick a page from 1 to ${vm.pageCount}"; return@DialogShell }
            vm.addLink(rect, null, p - 1)
        } else {
            var u = url.trim()
            if (u.contains('@') && !u.contains("://") && !u.startsWith("mailto:")) u = "mailto:$u"
            else if (!u.contains("://") && !u.startsWith("mailto:")) u = "https://$u"
            if (u.length < 10 || u.contains(' ')) { err = "Type a web address, for example example.com"; return@DialogShell }
            vm.addLink(rect, u, 0)
        }
        onDone()
    }, onDone) {
        Note("People tap this area to follow the link, in ExoPdf and other PDF apps.")
        Segmented(listOf("Web address", "Page in this file"), if (toPage) 1 else 0, { toPage = it == 1; err = null })
        Spacer(Modifier.height(12.dp))
        if (toPage) BoxField(page, { page = it; err = null }, Modifier.width(140.dp), label = "Page (1 to ${vm.pageCount})", numeric = true)
        else BoxField(url, { url = it; err = null }, Modifier.fillMaxWidth(), label = "Web or email address")
        ErrorLine(err)
    }
}

@Composable
fun CropDialog(vm: EditorViewModel, rect: NRect, onDone: () -> Unit) {
    var all by remember { mutableStateOf(false) }
    val g = vm.geometry()
    DialogShell("Crop", "Crop", { vm.crop(rect, if (all) (0 until vm.pageCount).toList() else listOf(vm.current)); vm.tool = Tool.SELECT; onDone() }, onDone) {
        Note("Keeps ${(rect.w * g.displayW).toInt()} by ${(rect.h * g.displayH).toInt()} points. Nothing is deleted: Pages, More, Show whole pages brings the rest back.")
        ScopePicker(all) { all = it }
        if (all) Text("Other pages are cropped at the same place, scaled to their size.", style = ExoType.small, color = Exo.Mist, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
fun FieldDialog(vm: EditorViewModel, tool: Tool, rect: NRect, onDone: () -> Unit) {
    val kind = tool.newField ?: return
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("Option 1") }
    var options by remember { mutableStateOf("Option 1\nOption 2\nOption 3") }
    var groups by remember { mutableStateOf(emptyList<String>()) }
    var err by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        name = vm.suggestFieldName(kind)
        if (kind == NewField.RADIO) { groups = vm.radioGroups(); groups.lastOrNull()?.let { name = it } }
    }
    DialogShell(kind.label, "Add field", {
        val n = name.trim()
        when {
            n.isEmpty() -> err = "Give it a name, so its answers can be exported."
            n.contains('.') -> err = "Names can't contain a full stop."
            kind == NewField.DROPDOWN && options.lines().none { it.isNotBlank() } -> err = "Add at least one choice."
            else -> {
                vm.addField(rect, kind, n, value.trim(), options.lines().map { it.trim() }.filter { it.isNotEmpty() })
                onDone()
            }
        }
    }, onDone) {
        Note(when (kind) {
            NewField.TEXT -> "A box people can type into, in ExoPdf or any PDF app."
            NewField.CHECK -> "A tick box."
            NewField.RADIO -> "Add several buttons with the same group name; only one of them can be picked."
            NewField.DROPDOWN -> "A list to pick one choice from."
            NewField.SIGNATURE -> "A place for a signature. People sign it in their PDF app."
            NewField.DATE -> "A box for a date. Acrobat and other apps check its format (dd/mm/yyyy)."
        })
        BoxField(name, { name = it; err = null }, Modifier.fillMaxWidth(), label = if (kind == NewField.RADIO) "Group" else "Field name")
        if (kind == NewField.RADIO) {
            if (groups.isNotEmpty()) Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.forEach { gname -> LightChip(gname, gname == name) { name = gname } }
            }
            Spacer(Modifier.height(10.dp))
            BoxField(value, { value = it }, Modifier.fillMaxWidth(), label = "This button's choice")
        }
        if (kind == NewField.DROPDOWN) {
            Spacer(Modifier.height(10.dp))
            BoxField(options, { options = it; err = null }, Modifier.fillMaxWidth(), label = "Choices, one per line", singleLine = false, minLines = 4)
        }
        ErrorLine(err)
    }
}

@Composable
private fun LightChip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(label, style = ExoType.label, color = if (on) Exo.OnInk else Exo.Ink2,
        modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) Exo.Ink else Exo.Porcelain).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))
}

@Composable
fun TextPrompt(title: String, label: String, initial: String, confirm: String, note: String? = null, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    DialogShell(title, confirm, { onDone(text.trim()) }, { onDone(null) }, enabled = text.isNotBlank()) {
        if (note != null) Note(note)
        BoxField(text, { text = it }, Modifier.fillMaxWidth(), label = label)
    }
}

@Composable
fun OwnerPasswordDialog(vm: EditorViewModel) {
    var pw by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    val limits = vm.restricted?.limits().orEmpty()
    DialogShell("Owner password needed", "Unlock", {
        vm.unlock(pw) { ok -> if (!ok) err = "That isn't the owner password." }
    }, { vm.askOwner = false }, enabled = pw.isNotEmpty()) {
        Note("This file's owner limited ${if (limits.isEmpty()) "changes" else limits.joinToString(", ")}. You can read it; to change it, enter the owner password.")
        BoxField(pw, { pw = it; err = null }, Modifier.fillMaxWidth(), label = "Owner password")
        ErrorLine(err)
    }
}

// ---------------------------------------------------------------------------- snapshot

@Composable
fun SnapshotDialog(file: File, onShare: () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val img by produceState<ImageBitmap?>(null, file) { value = BitmapFactory.decodeFile(file.path)?.asImageBitmap() }
    AlertDialog(
        onDismissRequest = onDone,
        containerColor = Exo.Paper,
        title = { Text("Snapshot", style = ExoType.title, color = Exo.Ink) },
        text = {
            Column {
                img?.let { Image(it, null, Modifier.fillMaxWidth().heightIn(max = 260.dp).border(1.dp, Exo.Line), contentScale = ContentScale.Fit) }
                Spacer(Modifier.height(8.dp))
                Text("${img?.width ?: 0} by ${img?.height ?: 0} pixels", style = ExoType.small, color = Exo.Mist)
            }
        },
        confirmButton = {
            TextButton({
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
                    val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                    cm.setPrimaryClip(ClipData.newUri(ctx.contentResolver, "Snapshot", uri))
                }
                onDone()
            }) { Text("Copy", color = Exo.Cobalt) }
        },
        dismissButton = { Row { TextButton(onShare) { Text("Share", color = Exo.Cobalt) }; TextButton(onDone) { Text("Close", color = Exo.Ink2) } } },
    )
}

// ---------------------------------------------------------------------------- tool options

private val MarkColors = listOf(0xFFFFD84A, 0xFF7CE38B, 0xFFFF8FB1, 0xFF7FC8FF, 0xFFE5484D, 0xFF3346F0, 0xFF1E7F4F).map { it.toInt() }

@Composable
fun MarkupOptions(vm: EditorViewModel) {
    MarkKind.entries.forEach { k ->
        val on = vm.markKind == k
        val ic = when (k) { MarkKind.HIGHLIGHT -> Ph.marker; MarkKind.UNDERLINE -> Ph.textUnderline; MarkKind.STRIKE -> Ph.textStrikethrough; MarkKind.SQUIGGLY -> Ph.waveSine }
        Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(if (on) Exo.Bench3 else Color.Transparent).clickable { vm.markKind = k },
            contentAlignment = Alignment.Center) { PhIcon(ic, tint = if (on) Exo.BenchOn else Exo.BenchMuted, size = 20.dp) }
    }
    Spacer(Modifier.width(6.dp))
    MarkColors.forEach { c ->
        val on = c == vm.markColor
        Box(Modifier.size(26.dp).then(if (on) Modifier.border(2.dp, Exo.BenchText, CircleShape).padding(4.dp) else Modifier).clip(CircleShape).background(Color(c)).clickable { vm.markColor = c })
    }
}

@Composable
fun NoteOptions(vm: EditorViewModel) {
    Text(if (vm.tool == Tool.CALLOUT) "Tap what to point at, or drag from it to where the box goes" else "Tap or drag out a box", style = ExoType.small, color = Exo.BenchMuted)
    Spacer(Modifier.width(4.dp))
    listOf<Int?>(0xFF3346F0.toInt(), 0xFFE5484D.toInt(), 0xFF23262E.toInt(), null).forEach { c ->
        val on = vm.noteBorder == c
        Box(
            Modifier.size(26.dp).then(if (on) Modifier.border(2.dp, Exo.BenchText, CircleShape).padding(4.dp) else Modifier).clip(CircleShape)
                .background(if (c == null) Color.White else Color(c)).border(1.dp, Exo.BenchLine, CircleShape).clickable { vm.noteBorder = c },
            contentAlignment = Alignment.Center,
        ) { if (c == null) PhIcon(Ph.x, tint = Exo.Signal, size = 13.dp) }
    }
}

/** Stamps to pick from, plus making new ones. */
@Composable
fun StampOptions(vm: EditorViewModel, onNewWords: () -> Unit, onNewPicture: () -> Unit) {
    val store = Store.get(LocalContext.current)
    val all = StampPresets + store.stamps
    val pick = vm.stampPick.coerceIn(0, all.lastIndex)
    all.forEachIndexed { i, s ->
        val on = i == pick
        Box(
            Modifier.height(34.dp).clip(RoundedCornerShape(8.dp)).background(if (on) Exo.Bench3 else Color.Transparent)
                .border(1.5.dp, if (on) Color(s.color) else Exo.BenchLine, RoundedCornerShape(8.dp)).clickable { vm.stampPick = i }.padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (s.imagePath != null) {
                val bmp by produceState<ImageBitmap?>(null, s.imagePath) { value = BitmapFactory.decodeFile(s.imagePath)?.asImageBitmap() }
                bmp?.let { Image(it, null, Modifier.height(26.dp).widthIn(max = 70.dp), contentScale = ContentScale.Fit) } ?: Text(s.text, style = ExoType.label, color = Exo.BenchText)
            } else Text(s.text, style = ExoType.label, color = Color(s.color))
        }
    }
    Chip("Date", vm.stampDated) { vm.stampDated = it }
    IconBtn(Ph.textT, onNewWords, tint = Exo.BenchText, size = 34.dp, iconSize = 18.dp)
    IconBtn(Ph.image, onNewPicture, tint = Exo.BenchText, size = 34.dp, iconSize = 18.dp)
    if (pick >= StampPresets.size) IconBtn(Ph.trash, { store.removeStamp(all[pick]); vm.stampPick = 0 }, tint = Exo.BenchMuted, size = 34.dp, iconSize = 18.dp)
}

@Composable
fun CustomStampDialog(onDone: (SavedStamp?) -> Unit) {
    var text by remember { mutableStateOf("") }
    var color by remember { mutableIntStateOf(0xFF3346F0.toInt()) }
    DialogShell("New stamp", "Save stamp", { onDone(SavedStamp(text.trim().uppercase(), color)) }, { onDone(null) }, enabled = text.isNotBlank()) {
        Note("Saved on this device for next time.")
        BoxField(text, { if (it.length <= 30) text = it }, Modifier.fillMaxWidth(), label = "Words, for example CHECKED")
        Spacer(Modifier.height(12.dp))
        FieldLabel("Colour")
        SwatchRow(color, { color = it }, colors = listOf(0xFF3346F0, 0xFF2F9E44, 0xFFE03131, 0xFFF08C00, 0xFF7048E8, 0xFF23262E).map { it.toInt() })
    }
}

// ---------------------------------------------------------------------------- bookmarks

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val list = remember { mutableStateListOf<Bookmark>() }
    var loaded by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var sel by remember { mutableIntStateOf(-1) }
    var renaming by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { list.addAll(vm.bookmarks()); loaded = true }
    fun edit(f: () -> Unit) { f(); changed = true }
    fun close() { if (changed) vm.setBookmarks(list.toList()); onDismiss() }
    ModalBottomSheet(onDismissRequest = ::close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Bookmarks", style = ExoType.title, color = Exo.Ink)
                    Text("Tap one to go there. They show in every PDF app's outline.", style = ExoType.small, color = Exo.Mist)
                }
                IconBtn(Ph.x, ::close, tint = Exo.Mist)
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Add for page ${vm.current + 1}", {
                    if (!vm.guard()) return@SecondaryButton
                    edit { val at = if (sel >= 0) sel + 1 else list.size; list.add(at, Bookmark("Page ${vm.current + 1}", vm.current, if (sel >= 0) list[sel].level else 0)); sel = at; renaming = true }
                }, icon = Ph.plus)
                SecondaryButton("From headings", {
                    if (!vm.guard()) return@SecondaryButton
                    scope.launch {
                        val h = vm.headingBookmarks()
                        if (h.isEmpty()) vm.message = "No headings found: no lines are set larger than the body text"
                        else edit { list.clear(); list.addAll(h); sel = -1 }
                    }
                }, icon = Ph.sparkle)
            }
            Spacer(Modifier.height(10.dp))
            if (!loaded) CircularProgressIndicator(color = Exo.Cobalt)
            else if (list.isEmpty()) Text("No bookmarks yet.", style = ExoType.body, color = Exo.Ink2, modifier = Modifier.padding(vertical = 14.dp))
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                list.forEachIndexed { i, b ->
                    val on = i == sel
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) Exo.CobaltSoft else Color.Transparent)
                            .clickable { sel = i; if (b.page >= 0) vm.goTo(b.page) }.padding(start = (10 + 18 * b.level).dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhIcon(Ph.bookmarkSimple, tint = if (on) Exo.Cobalt else Exo.Mist, size = 16.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(b.title.ifBlank { "Untitled" }, style = if (b.level == 0) ExoType.bodyStrong else ExoType.body, color = Exo.Ink,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (b.page >= 0) "${b.page + 1}" else "", style = ExoType.label, color = Exo.Mist)
                    }
                }
            }
            if (sel in list.indices) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val b = list[sel]
                    IconBtn(Ph.pencil, { if (vm.guard()) renaming = true })
                    IconBtn(Ph.arrowUp, { if (vm.guard() && sel > 0) edit { list.add(sel - 1, list.removeAt(sel)); sel-- } }, enabled = sel > 0)
                    IconBtn(Ph.arrowDown, { if (vm.guard() && sel < list.lastIndex) edit { list.add(sel + 1, list.removeAt(sel)); sel++ } }, enabled = sel < list.lastIndex)
                    IconBtn(Ph.textIndent, { if (vm.guard()) edit { list[sel] = b.copy(level = b.level + 1) } }, enabled = sel > 0 && b.level <= list[sel - 1].level)
                    IconBtn(Ph.textOutdent, { if (vm.guard()) edit { list[sel] = b.copy(level = b.level - 1) } }, enabled = b.level > 0)
                    IconBtn(Ph.arrowRight, { if (vm.guard()) edit { list[sel] = b.copy(page = vm.current) } })
                    IconBtn(Ph.trash, { if (vm.guard()) edit { list.removeAt(sel); sel = -1 } }, tint = Exo.Signal)
                }
                Text("Pencil renames; arrows move; indent nests under the one above; the arrow → points it at page ${vm.current + 1}.", style = ExoType.small, color = Exo.Mist)
            }
        }
    }
    if (renaming && sel in list.indices) TextPrompt("Rename bookmark", "Title", list[sel].title, "Rename") { t ->
        renaming = false
        if (t != null) edit { list[sel] = list[sel].copy(title = t) }
    }
}

// ---------------------------------------------------------------------------- comments list

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentsSheet(vm: EditorViewModel, onExport: (String, ByteArray, String) -> Unit, onDismiss: () -> Unit) {
    var rows by remember { mutableStateOf<List<EditorViewModel.CommentRow>?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    LaunchedEffect(vm.version, vm.overlays) { rows = vm.comments() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Comments", style = ExoType.title, color = Exo.Ink)
                    Text("${rows?.size ?: 0} in this file. Tap one to go to its page.", style = ExoType.small, color = Exo.Mist)
                }
                IconBtn(Ph.x, onDismiss, tint = Exo.Mist)
            }
            Spacer(Modifier.height(10.dp))
            val list = rows
            when {
                list == null -> CircularProgressIndicator(color = Exo.Cobalt)
                list.isEmpty() -> Text("No comments yet. Mark text, add text boxes, callouts or stamps in Annotate.", style = ExoType.body, color = Exo.Ink2)
                else -> Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    var lastPage = -1
                    list.forEach { r ->
                        if (r.page != lastPage) { lastPage = r.page; Text("Page ${r.page + 1}", style = ExoType.label, color = Exo.Ink2, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)) }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { vm.goTo(r.page); onDismiss() }.padding(horizontal = 6.dp, vertical = 7.dp)) {
                            PhIcon(Ph.chatCircleText, tint = Exo.Cobalt, size = 17.dp, modifier = Modifier.padding(top = 1.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.kind + if (!r.fromFile) "  (not saved yet)" else "", style = ExoType.bodyStrong, color = Exo.Ink)
                                if (r.text.isNotBlank()) Text(r.text, style = ExoType.body, color = Exo.Ink2, maxLines = 4, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            if (!list.isNullOrEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val base = vm.title.removeSuffix(".pdf")
                    val table = listOf(listOf("Page", "Type", "Text")) + list.map { listOf("${it.page + 1}", it.kind, it.text) }
                    SecondaryButton("Summary", {
                        val text = buildString {
                            append("Comments in ${vm.title}\n\n")
                            list.groupBy { it.page }.forEach { (p, rs) -> append("Page ${p + 1}\n"); rs.forEach { append("  ${it.kind}${if (it.text.isNotBlank()) ": ${it.text}" else ""}\n") }; append('\n') }
                        }
                        onExport("$base comments.txt", text.toByteArray(), "text/plain")
                    }, icon = Ph.fileText)
                    SecondaryButton("CSV", { onExport("$base comments.csv", Export.csv(table), "text/csv") }, icon = Ph.fileXls)
                    SecondaryButton("Delete all", { askDelete = true }, icon = Ph.trash, fg = Exo.Signal)
                }
            }
        }
    }
    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false }, containerColor = Exo.Paper,
        title = { Text("Delete every comment?", style = ExoType.title) },
        text = { Text("Marks, text boxes, callouts, stamps and drawings go, on every page. Links and form fields stay. Undo brings them back.", style = ExoType.body, color = Exo.Ink2) },
        confirmButton = { TextButton({ askDelete = false; vm.removeAllComments() }) { Text("Delete all", color = Exo.Signal) } },
        dismissButton = { TextButton({ askDelete = false }) { Text("Cancel", color = Exo.Ink2) } },
    )
}

// ---------------------------------------------------------------------------- header, footer, Bates

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeaderFooterSheet(vm: EditorViewModel, bates: Boolean, onDismiss: () -> Unit) {
    val slots = remember { mutableStateListOf("", "", "", "", if (bates) "" else "Page {page} of {pages}", if (bates) "{bates}" else "") }
    var size by remember { mutableStateOf(10f) }
    var from by remember { mutableStateOf("1") }
    var to by remember { mutableStateOf("${vm.pageCount}") }
    var startNum by remember { mutableStateOf("1") }
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var digits by remember { mutableStateOf("6") }
    var color by remember { mutableIntStateOf(0xFF23262E.toInt()) }
    var focused by remember { mutableIntStateOf(if (bates) 5 else 4) }
    var err by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp).imePadding().verticalScroll(rememberScrollState())) {
            Text(if (bates) "Bates numbering" else "Header and footer", style = ExoType.title, color = Exo.Ink)
            Text(if (bates) "Numbers every page with a prefix, for legal and audit files." else "Text in the page margins. Tap a token to add it to the box you're editing.",
                style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(12.dp))
            listOf("Header" to 0, "Footer" to 3).forEach { (label, base) ->
                FieldLabel(label)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Left", "Centre", "Right").forEachIndexed { k, pos ->
                        val i = base + k
                        Box(Modifier.weight(1f).then(if (focused == i) Modifier.border(1.5.dp, Exo.Cobalt, RoundedCornerShape(11.dp)) else Modifier)) {
                            BoxField(slots[i], { slots[i] = it; focused = i }, Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) focused = i }, label = pos)
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("{page}", "{pages}", "{date}", "{file}", "{bates}").forEach { t -> LightChip(t, false) { slots[focused] = (slots[focused] + " " + t).trim() } }
            }
            if (bates || slots.any { "{bates}" in it }) {
                Spacer(Modifier.height(12.dp))
                FieldLabel("Bates number")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BoxField(prefix, { prefix = it }, Modifier.weight(1f), label = "Prefix")
                    BoxField(startNum, { startNum = it }, Modifier.weight(1f), label = "Start at", numeric = true)
                    BoxField(digits, { digits = it }, Modifier.weight(1f), label = "Digits", numeric = true)
                    BoxField(suffix, { suffix = it }, Modifier.weight(1f), label = "Suffix")
                }
                Text("Looks like ${prefix}${(startNum.toIntOrNull() ?: 1).toString().padStart((digits.toIntOrNull() ?: 6).coerceIn(1, 12), '0')}${suffix}", style = ExoType.small, color = Exo.Mist, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                BoxField(from, { from = it; err = null }, Modifier.weight(1f), label = "From page", numeric = true)
                BoxField(to, { to = it; err = null }, Modifier.weight(1f), label = "To page", numeric = true)
                if (!bates) BoxField(startNum, { startNum = it }, Modifier.weight(1f), label = "First number", numeric = true)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Stepper("${size.toInt()} pt", { size = (size - 1f).coerceAtLeast(6f) }, { size = (size + 1f).coerceAtMost(24f) }, label = "Size")
                Spacer(Modifier.width(12.dp))
                SwatchRow(color, { color = it }, colors = listOf(0xFF23262E, 0xFF8C909A, 0xFF3346F0, 0xFFB3261E).map { it.toInt() })
            }
            ErrorLine(err)
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Add to pages", {
                val a = from.toIntOrNull(); val b = to.toIntOrNull()
                if (a == null || b == null || a < 1 || b > vm.pageCount || a > b) { err = "Pages go from 1 to ${vm.pageCount}"; return@PrimaryButton }
                if (slots.all { it.isBlank() }) { err = "Type something in at least one box"; return@PrimaryButton }
                val n = startNum.toIntOrNull() ?: 1
                vm.headerFooter(HeaderFooter(slots.toList(), size, color, first = a - 1, last = b - 1, pageStart = if (bates) 1 else n,
                    batesPrefix = prefix, batesSuffix = suffix, batesStart = n, batesDigits = digits.toIntOrNull() ?: 6))
                onDismiss()
            }, Modifier.fillMaxWidth(), icon = Ph.check)
        }
    }
}

// ---------------------------------------------------------------------------- watermark and background

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WatermarkSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("CONFIDENTIAL") }
    var color by remember { mutableIntStateOf(0xFFE5484D.toInt()) }
    var opacity by remember { mutableStateOf(0.18f) }
    var diagonal by remember { mutableStateOf(true) }
    var all by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp).imePadding()) {
            Text("Watermark", style = ExoType.title, color = Exo.Ink)
            Text("Large faint words across the page.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(12.dp))
            BoxField(text, { text = it }, Modifier.fillMaxWidth(), label = "Words")
            Spacer(Modifier.height(12.dp))
            FieldLabel("Colour")
            SwatchRow(color, { color = it })
            Spacer(Modifier.height(10.dp))
            FieldLabel("Strength ${(opacity * 100).toInt()}%")
            Slider(opacity, { opacity = it }, valueRange = 0.05f..0.6f, colors = SliderDefaults.colors(thumbColor = Exo.Cobalt, activeTrackColor = Exo.Cobalt))
            ToggleRow("Corner to corner", null, diagonal) { diagonal = it }
            Spacer(Modifier.height(8.dp))
            ScopePicker(all) { all = it }
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Add watermark", {
                vm.watermark(Watermark(text.trim(), color = color, opacity = opacity, diagonal = diagonal), if (all) (0 until vm.pageCount).toList() else listOf(vm.current))
                onDismiss()
            }, Modifier.fillMaxWidth(), icon = Ph.check, enabled = text.isNotBlank())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    var color by remember { mutableIntStateOf(0xFFFFF6D6.toInt()) }
    var all by remember { mutableStateOf(true) }
    val tints = listOf(0xFFFFF6D6, 0xFFE3F2E1, 0xFFE3E7FF, 0xFFFDE2E4, 0xFFF1F3F6, 0xFFF5EBDD).map { it.toInt() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Text("Background", style = ExoType.title, color = Exo.Ink)
            Text("A colour behind everything on the page.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(12.dp))
            SwatchRow(color, { color = it }, colors = tints)
            Spacer(Modifier.height(12.dp))
            ScopePicker(all) { all = it }
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Add background", { vm.background(color, if (all) (0 until vm.pageCount).toList() else listOf(vm.current)); onDismiss() }, Modifier.fillMaxWidth(), icon = Ph.check)
        }
    }
}

// ---------------------------------------------------------------------------- password and limits

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProtectSheet(vm: EditorViewModel, onDismiss: () -> Unit) = ProtectForm(
    initial = vm.protection, title = "Password and limits", confirm = "Apply when saving",
    onRemove = if (vm.protection != null) ({ vm.protect(null); onDismiss() }) else null,
    onDone = { p -> if (p != null) { if (vm.guard()) vm.protect(p) }; onDismiss() },
)

/** Open password, owner password and what's allowed without it. Used in the editor and on the Tools tab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProtectForm(initial: Protection?, title: String, confirm: String, onRemove: (() -> Unit)? = null, onDone: (Protection?) -> Unit) {
    var openPw by remember { mutableStateOf(initial?.openPassword.orEmpty()) }
    var ownerPw by remember { mutableStateOf(initial?.ownerPassword.orEmpty()) }
    var p by remember { mutableStateOf(initial?.perms ?: Permissions()) }
    var err by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = { onDone(null) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp).imePadding().verticalScroll(rememberScrollState())) {
            Text(title, style = ExoType.title, color = Exo.Ink)
            Text("Locked with AES-256. ExoPdf can't recover a forgotten password.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(12.dp))
            BoxField(openPw, { openPw = it; err = null }, Modifier.fillMaxWidth(), label = "Password to open (leave empty for none)")
            Spacer(Modifier.height(12.dp))
            FieldLabel("Without the owner password, people may")
            ToggleRow("Print", null, p.print) { p = p.copy(print = it) }
            ToggleRow("Copy text and images", null, p.copy) { p = p.copy(copy = it) }
            ToggleRow("Edit the content", null, p.edit) { p = p.copy(edit = it) }
            ToggleRow("Add comments", null, p.comment) { p = p.copy(comment = it) }
            ToggleRow("Fill in forms", null, p.fillForms) { p = p.copy(fillForms = it) }
            ToggleRow("Add, remove or turn pages", null, p.assemble) { p = p.copy(assemble = it) }
            Spacer(Modifier.height(8.dp))
            BoxField(ownerPw, { ownerPw = it; err = null }, Modifier.fillMaxWidth(), label = "Owner password (lifts the limits)")
            Text("PDF apps honour these limits; they are a request, not encryption of what people can see.", style = ExoType.small, color = Exo.Mist, modifier = Modifier.padding(top = 6.dp))
            ErrorLine(err)
            Spacer(Modifier.height(16.dp))
            PrimaryButton(confirm, {
                when {
                    openPw.isEmpty() && !p.any -> err = "Set a password to open, or limit something."
                    p.any && ownerPw.isEmpty() -> err = "Limits need an owner password, or anyone could lift them."
                    ownerPw.isNotEmpty() && ownerPw == openPw && p.any -> err = "Use a different owner password: the open password would lift the limits."
                    else -> onDone(Protection(openPw.ifEmpty { null }, ownerPw.ifEmpty { openPw }, p))
                }
            }, Modifier.fillMaxWidth(), icon = Ph.lockKey)
            if (onRemove != null) {
                Spacer(Modifier.height(8.dp))
                SecondaryButton("Save without a password", onRemove, Modifier.fillMaxWidth())
            }
        }
    }
}

// ---------------------------------------------------------------------------- resize

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResizeSheet(vm: EditorViewModel, pages: Set<Int>, onDismiss: () -> Unit) {
    var paper by remember { mutableStateOf(PaperSize.A4) }
    var all by remember { mutableStateOf(pages.isEmpty()) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 20.dp)) {
            Text("Resize pages", style = ExoType.title, color = Exo.Ink)
            Text("Content is scaled to fit the new paper, centred. Turned pages keep their turn.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PaperSize.entries.forEach { s -> LightChip(s.label, s == paper) { paper = s } }
            }
            Spacer(Modifier.height(12.dp))
            Segmented(listOf(if (pages.isEmpty()) "This page" else "${pages.size} picked", "All pages"), if (all) 1 else 0, { all = it == 1 })
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Resize to ${paper.label}", {
                vm.resize(paper, if (all) (0 until vm.pageCount).toList() else pages.ifEmpty { setOf(vm.current) }.toList())
                onDismiss()
            }, Modifier.fillMaxWidth(), icon = Ph.resize)
        }
    }
}

// ---------------------------------------------------------------------------- pages from another file

@Composable
fun ReplaceDialog(vm: EditorViewModel, sel: Set<Int>, otherName: String, otherPages: Int, onGo: (List<Int>?) -> Unit, onDismiss: () -> Unit) {
    var range by remember { mutableStateOf(if (otherPages > 0) "1-${minOf(otherPages, sel.size.coerceAtLeast(1))}" else "") }
    var everything by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    DialogShell("Replace pages", "Replace", {
        if (everything) { onGo(null); return@DialogShell }
        val idx = parsePages(range, otherPages.coerceAtLeast(1)) ?: run { err = "Type pages like 1-3, 5 (it has $otherPages)"; return@DialogShell }
        onGo(idx)
    }, onDismiss) {
        Note("Pages ${sel.sorted().joinToString(", ") { "${it + 1}" }} go, and pages from $otherName take their place.")
        ToggleRow("All of its pages", null, everything) { everything = it }
        if (!everything) BoxField(range, { range = it; err = null }, Modifier.fillMaxWidth(), label = "Its pages to use")
        ErrorLine(err)
    }
}

@Composable
fun InterleaveDialog(otherName: String, onGo: (Boolean) -> Unit, onDismiss: () -> Unit) {
    var reverse by remember { mutableStateOf(false) }
    DialogShell("Interleave", "Interleave", { onGo(reverse) }, onDismiss) {
        Note("Takes pages in turn: 1 from this file, 1 from $otherName, 2, 2, and so on. Handy for fronts and backs scanned separately.")
        ToggleRow("Its pages run last to first", "For backs scanned in reverse", reverse) { reverse = it }
    }
}
