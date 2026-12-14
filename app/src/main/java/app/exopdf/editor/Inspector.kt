package app.exopdf.editor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.exopdf.pdf.FontKind
import app.exopdf.pdf.ImageObj
import app.exopdf.pdf.InkKind
import app.exopdf.pdf.InkObj
import app.exopdf.pdf.NRect
import app.exopdf.pdf.PageObject
import app.exopdf.pdf.RedactObj
import app.exopdf.pdf.ShapeKind
import app.exopdf.pdf.ShapeObj
import app.exopdf.pdf.TextAlign
import app.exopdf.pdf.TextObj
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
import app.exopdf.ui.colorHex
import app.exopdf.ui.parseHex
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InspectorSheet(vm: EditorViewModel, focusText: Boolean, onDismiss: () -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // One undo step for everything changed while the sheet is open.
    LaunchedEffect(Unit) { if (vm.selectedObject != null) vm.pushUndo() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = Exo.Paper, dragHandle = {
        Box(Modifier.padding(top = 9.dp, bottom = 6.dp).size(38.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(Exo.Line))
    }) {
        val o = vm.selectedObject
        val target = vm.selectedTarget
        val block = target?.head
        var tab by remember { mutableIntStateOf(0) }
        Column(Modifier.imePadding()) {
            Row(Modifier.padding(start = 18.dp, end = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Exo.CobaltSoft), contentAlignment = Alignment.Center) {
                    PhIcon(iconFor(o, block != null), tint = Exo.Cobalt, size = 20.dp)
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        when { target != null -> if (target.isPara) "Paragraph" else "PDF text"; o != null -> o.label.substringBefore(':'); else -> "Page ${vm.current + 1}" },
                        style = ExoType.title, color = Exo.Ink,
                    )
                    Text(
                        when { target != null -> if (target.isPara) "${target.lineCount} lines of original text, page ${vm.current + 1}" else "Original text in the document, page ${vm.current + 1}"; o != null -> "Added by you, page ${vm.current + 1}"; else -> "Objects on this page" },
                        style = ExoType.small, color = Exo.Mist,
                    )
                }
                IconBtn(Ph.x, onDismiss, tint = Exo.Mist)
            }
            val tabs = if (o != null || block != null) listOf("Style", "Layout", "Layers") else listOf("Layers")
            val shown = if (tabs.size == 1) 0 else tab
            if (tabs.size > 1) TabRow(tabs, shown) { tab = it }
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
            ) {
                when (tabs[shown]) {
                    "Style" -> when {
                        block != null -> BlockStyle(vm, focusText, onDismiss)
                        o is TextObj -> TextStyleSection(vm, o, focusText)
                        o is InkObj -> InkStyle(vm, o)
                        o is ShapeObj -> ShapeStyle(vm, o)
                        o is ImageObj -> ImageStyle(vm, o)
                        o is app.exopdf.pdf.NoteObj -> NoteStyle(vm, o, focusText)
                        o is app.exopdf.pdf.StampObj -> StampStyle(vm, o)
                        o is app.exopdf.pdf.MarkObj -> MarkStyle(vm, o)
                        o is RedactObj -> Text(
                            "Everything under this box is removed from the file when you save: the text, the image pixels and any comments. The rest of the page stays as it was.",
                            style = ExoType.body, color = Exo.Ink2,
                        )
                    }
                    "Layout" -> if (o != null) LayoutSection(vm, o) else target?.let { BlockLayout(vm, it.bounds) }
                    else -> LayersSection(vm)
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }
}

@Composable
private fun TabRow(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(Modifier.padding(horizontal = 18.dp).fillMaxWidth()) {
        tabs.forEachIndexed { i, t ->
            Column(Modifier.weight(1f).clickable { onSelect(i) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(t, style = ExoType.bodyStrong, color = if (i == selected) Exo.Ink else Exo.Mist, modifier = Modifier.padding(vertical = 10.dp))
                Box(Modifier.fillMaxWidth(0.56f).height(2.5.dp).clip(RoundedCornerShape(2.dp)).background(if (i == selected) Exo.Cobalt else Color.Transparent))
            }
        }
    }
    Box(Modifier.padding(horizontal = 18.dp).fillMaxWidth().height(1.dp).background(Exo.Line))
}

@DrawableRes
private fun iconFor(o: PageObject?, block: Boolean): Int = when {
    block -> Ph.textAa
    o is TextObj -> Ph.textT
    o is InkObj -> if (o.kind == InkKind.SIGNATURE) Ph.signature else if (o.kind == InkKind.MARKER) Ph.marker else Ph.penNib
    o is ShapeObj -> Ph.shapes
    o is ImageObj -> Ph.image
    o is RedactObj -> Ph.rectangleFill
    o is app.exopdf.pdf.NoteObj -> if (o.target != null) Ph.chatCircleText else Ph.chatCenteredText
    o is app.exopdf.pdf.StampObj -> Ph.stamp
    o is app.exopdf.pdf.MarkObj -> Ph.textUnderline
    else -> Ph.stack
}

// ------------------------------------------------------------------ original PDF text

@Composable
private fun BlockStyle(vm: EditorViewModel, focus: Boolean, onDismiss: () -> Unit) {
    val target = vm.selectedTarget ?: return
    val block = target.head
    val scope = rememberCoroutineScope()
    var text by remember(target) { mutableStateOf(target.text) }
    var size by remember(block) { mutableStateOf(fmt(block.effSize)) }
    var color by remember(block) { mutableIntStateOf(block.first.colorArgb) }
    var missing by remember(block) { mutableStateOf<List<String>>(emptyList()) }
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focus) runCatching { focusReq.requestFocus() } }

    FieldLabel("Text")
    BasicTextField(
        text, { text = it; missing = emptyList() },
        textStyle = ExoType.body.copy(color = Exo.Ink, fontSize = 16.sp),
        cursorBrush = SolidColor(Exo.Cobalt),
        modifier = Modifier.fillMaxWidth().border(1.5.dp, Exo.Cobalt, RoundedCornerShape(12.dp)).padding(12.dp).focusRequester(focusReq),
    )
    Spacer(Modifier.height(14.dp))
    FieldLabel("Font")
    Row(
        Modifier.fillMaxWidth().border(1.dp, Exo.Line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Aa", style = ExoType.title.copy(fontFamily = FontFamily.Serif), color = Exo.Ink)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(block.fontName, style = ExoType.bodyStrong, color = Exo.Ink)
            Text(if (block.subset) "Embedded subset: only the characters this file uses" else "Font from the document", style = ExoType.small, color = Exo.Mist)
        }
    }
    if (missing.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Exo.WarnBg).padding(12.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                PhIcon(Ph.warningFill, tint = Exo.WarnText, size = 17.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "${missing.size} character${if (missing.size == 1) "" else "s"} you typed (${missing.joinToString(" ")}) aren't in this font. " +
                        "Keep the original font and leave them out, or retype the line in a system font.",
                    style = ExoType.small, color = Exo.WarnText,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Use system font", { vm.replaceTargetWithOverlay(text); onDismiss() }, bg = Exo.Paper)
                SecondaryButton("Leave them out", {
                    vm.editTarget(text, size.toFloatOrNull()?.takeIf { block.canResize && it != block.effSize }, color.takeIf { it != block.first.colorArgb && block.canRecolor })
                    onDismiss()
                }, bg = Exo.Paper)
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.Bottom) {
        BoxField(size, { size = it }, Modifier.width(110.dp), label = "Size (pt)", numeric = true, enabled = block.canResize)
        Spacer(Modifier.width(12.dp))
        if (!block.canResize) Text("This text's size is set in a way ExoPdf can't change yet.", style = ExoType.small, color = Exo.Mist)
    }
    Spacer(Modifier.height(14.dp))
    FieldLabel("Colour")
    if (block.canRecolor) SwatchRow(color, { color = it }) else Text("This text uses a special colour space that can't be changed yet.", style = ExoType.small, color = Exo.Mist)
    Spacer(Modifier.height(18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryButton("Apply", {
            scope.launch {
                val newText = text.takeIf { it != target.text }
                val m = if (newText != null) vm.missingGlyphsFor(newText) else emptyList()
                if (m.isNotEmpty()) { missing = m; return@launch }
                val newSize = size.toFloatOrNull()?.takeIf { block.canResize && kotlin.math.abs(it - block.effSize) > 0.05f }
                val newColor = color.takeIf { it != block.first.colorArgb && block.canRecolor }
                if (newText != null || newSize != null || newColor != null) vm.editTarget(newText, newSize, newColor)
                onDismiss()
            }
        }, icon = Ph.check)
        SecondaryButton("Delete text", { vm.deleteTarget(); onDismiss() }, icon = Ph.trash, fg = Exo.Signal)
    }
    Spacer(Modifier.height(12.dp))
    Text(
        if (target.isPara) "The paragraph rewraps to its width as you type. Drag it on the page to move it."
        else "Drag the selected text on the page to move it.",
        style = ExoType.small, color = Exo.Mist,
    )
}

@Composable
private fun BlockLayout(vm: EditorViewModel, b: NRect) {
    val g = vm.geometry()
    FieldLabel("Position on page (points, read only)")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("X" to b.l * g.displayW, "Y" to b.t * g.displayH, "W" to b.w * g.displayW, "H" to b.h * g.displayH).forEach { (l, v) ->
            BoxField(fmt(v), {}, Modifier.weight(1f), label = l, enabled = false)
        }
    }
    Spacer(Modifier.height(10.dp))
    Text("To move original text, edit the page source from the menu, or delete it and add a text box.", style = ExoType.small, color = Exo.Mist)
}

// ------------------------------------------------------------------ added objects

@Composable
private fun TextStyleSection(vm: EditorViewModel, o: TextObj, focus: Boolean) {
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focus) runCatching { focusReq.requestFocus() } }
    FieldLabel("Text")
    BasicTextField(
        o.text, { t -> vm.updateText(o.id, recordUndo = false) { it.copy(text = t) } },
        textStyle = ExoType.body.copy(color = Exo.Ink, fontSize = 16.sp),
        cursorBrush = SolidColor(Exo.Cobalt),
        minLines = 2,
        modifier = Modifier.fillMaxWidth().border(1.5.dp, Exo.Cobalt, RoundedCornerShape(12.dp)).padding(12.dp).focusRequester(focusReq),
    )
    Spacer(Modifier.height(14.dp))
    FieldLabel("Font")
    Segmented(FontKind.entries.map { it.label }, o.font.ordinal, { i -> vm.updateText(o.id, false) { it.copy(font = FontKind.entries[i]) } })
    Spacer(Modifier.height(14.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Stepper(fmt(o.sizePt) + " pt", { vm.updateText(o.id, false) { it.copy(sizePt = (it.sizePt - 1f).coerceAtLeast(4f)) } },
            { vm.updateText(o.id, false) { it.copy(sizePt = it.sizePt + 1f) } }, label = "Size")
        Spacer(Modifier.width(10.dp))
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(11.dp)).background(if (o.bold) Exo.Ink else Color.Transparent)
                .border(1.dp, Exo.Line, RoundedCornerShape(11.dp)).clickable { vm.updateText(o.id, false) { it.copy(bold = !it.bold) } },
            contentAlignment = Alignment.Center,
        ) { PhIcon(Ph.textB, tint = if (o.bold) Exo.OnInk else Exo.Ink2, size = 20.dp) }
        Spacer(Modifier.width(10.dp))
        Row(Modifier.border(1.dp, Exo.Line, RoundedCornerShape(11.dp)).padding(3.dp)) {
            listOf(Ph.alignLeft to TextAlign.LEFT, Ph.alignCenter to TextAlign.CENTER, Ph.alignRight to TextAlign.RIGHT).forEach { (ic, a) ->
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(if (o.align == a) Exo.Ink else Color.Transparent)
                        .clickable { vm.updateText(o.id, false) { it.copy(align = a) } },
                    contentAlignment = Alignment.Center,
                ) { PhIcon(ic, tint = if (o.align == a) Exo.OnInk else Exo.Ink2, size = 18.dp) }
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    ColorField(o.color) { c -> vm.updateText(o.id, false) { it.copy(color = c) } }
}

@Composable
private fun ColorField(color: Int, onColor: (Int) -> Unit) {
    FieldLabel("Colour")
    SwatchRow(color, onColor)
    Spacer(Modifier.height(10.dp))
    var hex by remember(color) { mutableStateOf(colorHex(color)) }
    BoxField(hex, { hex = it; parseHex(it)?.let(onColor) }, Modifier.width(130.dp), label = "Hex")
}

@Composable
private fun InkStyle(vm: EditorViewModel, o: InkObj) {
    ColorField(o.color) { c -> vm.updateObject(o.id, false) { (it as InkObj).copy(color = c) } }
    Spacer(Modifier.height(14.dp))
    Stepper(fmt(o.widthPt) + " pt", { vm.updateObject(o.id, false) { (it as InkObj).copy(widthPt = (it.widthPt - 0.5f).coerceAtLeast(0.5f)) } },
        { vm.updateObject(o.id, false) { (it as InkObj).copy(widthPt = it.widthPt + 0.5f) } }, label = "Thickness")
    Spacer(Modifier.height(14.dp))
    FieldLabel("Opacity ${(o.alpha * 100).toInt()}%")
    Slider(o.alpha, { a -> vm.updateObject(o.id, false) { (it as InkObj).copy(alpha = a) } }, valueRange = 0.1f..1f,
        colors = SliderDefaults.colors(thumbColor = Exo.Cobalt, activeTrackColor = Exo.Cobalt))
}

@Composable
private fun ShapeStyle(vm: EditorViewModel, o: ShapeObj) {
    FieldLabel("Shape")
    Segmented(ShapeKind.entries.map { it.label }, o.kind.ordinal, { i ->
        vm.updateObject(o.id, false) { (it as ShapeObj).copy(kind = ShapeKind.entries[i]) }
        vm.shapeKind = ShapeKind.entries[i]
    })
    Spacer(Modifier.height(14.dp))
    ColorField(o.color) { c -> vm.updateObject(o.id, false) { (it as ShapeObj).copy(color = c) }; vm.shapeColor = c }
    Spacer(Modifier.height(14.dp))
    Stepper(fmt(o.widthPt) + " pt", { vm.updateObject(o.id, false) { (it as ShapeObj).copy(widthPt = (it.widthPt - 0.5f).coerceAtLeast(0.5f)) } },
        { vm.updateObject(o.id, false) { (it as ShapeObj).copy(widthPt = it.widthPt + 0.5f) } }, label = "Line")
    if (o.kind == ShapeKind.RECT || o.kind == ShapeKind.ELLIPSE) {
        Spacer(Modifier.height(14.dp))
        FieldLabel("Fill")
        SwatchRow(o.fill ?: 0, { c -> vm.updateObject(o.id, false) { (it as ShapeObj).copy(fill = c) } })
        Spacer(Modifier.height(8.dp))
        Text("No fill", style = ExoType.bodyStrong, color = if (o.fill == null) Exo.Cobalt else Exo.Ink2,
            textDecoration = if (o.fill == null) null else TextDecoration.Underline,
            modifier = Modifier.clickable { vm.updateObject(o.id, false) { (it as ShapeObj).copy(fill = null) } }.padding(vertical = 6.dp))
    }
}

@Composable
private fun ImageStyle(vm: EditorViewModel, o: ImageObj) {
    FieldLabel("Opacity ${(o.opacity * 100).toInt()}%")
    Slider(o.opacity, { a -> vm.updateObject(o.id, false) { (it as ImageObj).copy(opacity = a) } }, valueRange = 0.1f..1f,
        colors = SliderDefaults.colors(thumbColor = Exo.Cobalt, activeTrackColor = Exo.Cobalt))
    Spacer(Modifier.height(10.dp))
    SecondaryButton("Reset proportions", {
        val bmp = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(o.path, bmp)
        if (bmp.outWidth > 0) {
            val g = vm.geometry()
            val h = o.rect.w * bmp.outHeight / bmp.outWidth * g.displayW / g.displayH
            vm.updateObject(o.id, false) { (it as ImageObj).copy(rect = NRect(o.rect.l, o.rect.t, o.rect.r, o.rect.t + h)) }
        }
    }, icon = Ph.expand)
}

@Composable
private fun NoteStyle(vm: EditorViewModel, o: app.exopdf.pdf.NoteObj, focus: Boolean) {
    val focusReq = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (focus) runCatching { focusReq.requestFocus() } }
    FieldLabel("Text")
    BasicTextField(
        o.text, { t -> vm.updateNote(o.id, recordUndo = false) { it.copy(text = t) } },
        textStyle = ExoType.body.copy(color = Exo.Ink, fontSize = 16.sp),
        cursorBrush = SolidColor(Exo.Cobalt),
        minLines = 3,
        modifier = Modifier.fillMaxWidth().border(1.5.dp, Exo.Cobalt, RoundedCornerShape(12.dp)).padding(12.dp).focusRequester(focusReq),
    )
    Spacer(Modifier.height(14.dp))
    Stepper(fmt(o.sizePt) + " pt", { vm.updateNote(o.id, false) { it.copy(sizePt = (it.sizePt - 1f).coerceAtLeast(6f)) }; vm.noteSize = (o.sizePt - 1f).coerceAtLeast(6f) },
        { vm.updateNote(o.id, false) { it.copy(sizePt = (it.sizePt + 1f).coerceAtMost(48f)) }; vm.noteSize = (o.sizePt + 1f).coerceAtMost(48f) }, label = "Size")
    Spacer(Modifier.height(14.dp))
    FieldLabel("Text colour")
    SwatchRow(o.textColor, { c -> vm.updateNote(o.id, false) { it.copy(textColor = c) } })
    Spacer(Modifier.height(14.dp))
    FieldLabel("Border")
    SwatchRow(o.border ?: 0, { c -> vm.updateNote(o.id, false) { it.copy(border = c) }; vm.noteBorder = c })
    NoneLink(o.border == null) { vm.updateNote(o.id, false) { it.copy(border = null) }; vm.noteBorder = null }
    Spacer(Modifier.height(10.dp))
    FieldLabel("Fill")
    SwatchRow(o.fill ?: 0, { c -> vm.updateNote(o.id, false) { it.copy(fill = c) }; vm.noteFill = c })
    NoneLink(o.fill == null) { vm.updateNote(o.id, false) { it.copy(fill = null) }; vm.noteFill = null }
    Spacer(Modifier.height(8.dp))
    Text(if (o.target != null) "Drag the box to move it; the pointer moves with it. The height follows the words." else "Drag the box to move it, the corners to change its width.",
        style = ExoType.small, color = Exo.Mist)
}

@Composable
private fun NoneLink(on: Boolean, onClick: () -> Unit) {
    Text("None", style = ExoType.bodyStrong, color = if (on) Exo.Cobalt else Exo.Ink2,
        textDecoration = if (on) null else TextDecoration.Underline,
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp))
}

@Composable
private fun StampStyle(vm: EditorViewModel, o: app.exopdf.pdf.StampObj) {
    if (o.imagePath != null) {
        Text("A picture stamp. Drag the corners to resize it.", style = ExoType.body, color = Exo.Ink2)
        return
    }
    BoxField(o.text, { t -> vm.updateObject(o.id, false) { (it as app.exopdf.pdf.StampObj).copy(text = t.uppercase()) } }, Modifier.fillMaxWidth(), label = "Words")
    Spacer(Modifier.height(14.dp))
    ColorField(o.color) { c -> vm.updateObject(o.id, false) { (it as app.exopdf.pdf.StampObj).copy(color = c) } }
    Spacer(Modifier.height(10.dp))
    SecondaryButton(if (o.sub != null) "Remove the date" else "Add today's date", {
        vm.updateObject(o.id, false) { (it as app.exopdf.pdf.StampObj).copy(sub = if (o.sub != null) null else java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date())) }
    }, icon = Ph.calendarBlank)
}

@Composable
private fun MarkStyle(vm: EditorViewModel, o: app.exopdf.pdf.MarkObj) {
    FieldLabel("Style")
    Segmented(app.exopdf.pdf.MarkKind.entries.map { it.label.take(9) }, o.kind.ordinal, { i ->
        vm.updateObject(o.id, false) { (it as app.exopdf.pdf.MarkObj).copy(kind = app.exopdf.pdf.MarkKind.entries[i]) }
    })
    Spacer(Modifier.height(14.dp))
    ColorField(o.color) { c -> vm.updateObject(o.id, false) { (it as app.exopdf.pdf.MarkObj).copy(color = c) } }
    if (o.text.isNotBlank()) {
        Spacer(Modifier.height(12.dp))
        Text("Marks \u201C${o.text.take(160)}\u201D", style = ExoType.small, color = Exo.Mist)
    }
}

@Composable
private fun LayoutSection(vm: EditorViewModel, o: PageObject) {
    val g = vm.geometry()
    val b = o.bounds.normalized()
    FieldLabel("Position on page (points from top-left)")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NumField("X", b.l * g.displayW, Modifier.weight(1f)) { v -> vm.updateObject(o.id, false) { it.moved(v / g.displayW - b.l, 0f) } }
        NumField("Y", b.t * g.displayH, Modifier.weight(1f)) { v -> vm.updateObject(o.id, false) { it.moved(0f, v / g.displayH - b.t) } }
        NumField("W", b.w * g.displayW, Modifier.weight(1f)) { v ->
            if (v > 0.5f) vm.updateObject(o.id, false) { it.resized(NRect(b.l, b.t, b.l + v / g.displayW, if (it is TextObj) b.t + b.h * (v / g.displayW) / b.w else b.b), g.displayW / g.displayH) }
        }
        NumField("H", b.h * g.displayH, Modifier.weight(1f)) { v ->
            if (v > 0.5f) vm.updateObject(o.id, false) { it.resized(NRect(b.l, b.t, b.r, b.t + v / g.displayH), g.displayW / g.displayH) }
        }
    }
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(if (o.visible) "Hide" else "Show", { vm.updateObject(o.id, false) { it.withFlags(visible = !it.visible) } }, icon = if (o.visible) Ph.eyeSlash else Ph.eye)
        SecondaryButton(if (o.locked) "Unlock" else "Lock", { vm.updateObject(o.id, false) { it.withFlags(locked = !it.locked) } }, icon = if (o.locked) Ph.lockOpen else Ph.lock)
        SecondaryButton("Duplicate", { vm.duplicateObject(o.id) }, icon = Ph.copy)
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton("Bring forward", { vm.restack(o.id, 1) })
        SecondaryButton("Send back", { vm.restack(o.id, -1) })
    }
    Spacer(Modifier.height(8.dp))
    SecondaryButton("Delete", { vm.deleteObject(o.id) }, icon = Ph.trash, fg = Exo.Signal)
}

@Composable
private fun NumField(label: String, value: Float, modifier: Modifier, onValue: (Float) -> Unit) {
    var text by remember(value) { mutableStateOf(fmt(value)) }
    BoxField(text, { t -> text = t; t.toFloatOrNull()?.let(onValue) }, modifier, label = label, numeric = true)
}

@Composable
private fun LayersSection(vm: EditorViewModel) {
    val objs = vm.currentObjects.asReversed()
    if (objs.isEmpty()) Text("Nothing added on this page yet. Objects you add appear here, top of the stack first.", style = ExoType.body, color = Exo.Ink2)
    objs.forEach { o ->
        val on = (vm.selection as? Sel.Obj)?.id == o.id
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (on) Exo.CobaltSoft else Color.Transparent)
                .clickable { vm.select(Sel.Obj(o.id)) }.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhIcon(iconFor(o, false), tint = if (on) Exo.Cobalt else Exo.Ink2, size = 18.dp)
            Spacer(Modifier.width(10.dp))
            Text(o.label, style = if (on) ExoType.bodyStrong else ExoType.body, color = if (on) Exo.Cobalt else Exo.Ink, modifier = Modifier.weight(1f), maxLines = 1)
            IconBtn(if (o.visible) Ph.eye else Ph.eyeSlash, { vm.updateObject(o.id) { it.withFlags(visible = !it.visible) } }, tint = Exo.Mist, size = 34.dp, iconSize = 17.dp)
            IconBtn(if (o.locked) Ph.lock else Ph.lockOpen, { vm.updateObject(o.id) { it.withFlags(locked = !it.locked) } }, tint = if (o.locked) Exo.Ink else Exo.Mist, size = 34.dp, iconSize = 17.dp)
        }
    }
    if (vm.mode == Mode.EDIT) {
        Spacer(Modifier.height(12.dp))
        val real = vm.blocks.count { !it.invisible }
        Text(
            when {
                real > 0 -> "$real lines of original text on this page, in ${vm.paras.size} paragraphs. Tap one on the page to edit it."
                vm.currentOcr.isNotEmpty() -> "Scanned page: ${vm.currentOcr.size} lines recognized. Tap one on the page to edit it."
                else -> "This page has no text that can be edited."
            },
            style = ExoType.small, color = Exo.Mist,
        )
    }
}
