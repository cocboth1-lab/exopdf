package app.exopdf.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.exopdf.data.Signature
import app.exopdf.pdf.FieldInfo
import app.exopdf.ui.BoxField
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.FieldLabel
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PrimaryButton
import app.exopdf.ui.SecondaryButton
import app.exopdf.ui.SystemBars
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FieldsSheet(vm: EditorViewModel, onExport: (String, ByteArray, String) -> Unit = { _, _, _ -> }, onDismiss: () -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var fields by remember { mutableStateOf<List<FieldInfo>?>(null) }
    val values = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(vm.version) {
        val f = vm.fields()
        fields = f
        f.forEach { values.putIfAbsent(it.name, it.value) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).imePadding()) {
            Text("Form fields", style = ExoType.title, color = Exo.Ink)
            Spacer(Modifier.height(12.dp))
            val list = fields
            when {
                list == null -> CircularProgressIndicator(color = Exo.Cobalt)
                list.isEmpty() -> Text(
                    "This PDF has no fillable fields. Use the Text tool to type anywhere on the page, or Sign to add your signature.",
                    style = ExoType.body, color = Exo.Ink2, modifier = Modifier.padding(bottom = 24.dp),
                )
                else -> {
                    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                        list.forEach { f ->
                            val label = f.name.substringAfterLast('.')
                            when (f.kind) {
                                "check" -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                    Checkbox(values[f.name].orEmpty().isNotEmpty(), { values[f.name] = if (it) "on" else "" }, enabled = !f.readOnly,
                                        colors = CheckboxDefaults.colors(checkedColor = Exo.Cobalt))
                                    Text(label, style = ExoType.bodyStrong, color = Exo.Ink)
                                }
                                "radio", "choice" -> {
                                    FieldLabel(label, Modifier.padding(top = 10.dp))
                                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        f.options.forEach { opt ->
                                            val on = values[f.name] == opt
                                            Text(opt, style = ExoType.label, color = if (on) Exo.OnInk else Exo.Ink2,
                                                modifier = Modifier.clip(RoundedCornerShape(9.dp)).background(if (on) Exo.Ink else Exo.Porcelain)
                                                    .clickable(enabled = !f.readOnly) { values[f.name] = opt }.padding(horizontal = 12.dp, vertical = 9.dp))
                                        }
                                    }
                                }
                                else -> BoxField(values[f.name].orEmpty(), { values[f.name] = it }, Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                    label = label, enabled = !f.readOnly)
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    PrimaryButton("Apply to form", {
                        val changed = values.filter { (k, v) -> list.firstOrNull { it.name == k }?.value != v }
                        if (changed.isNotEmpty() && vm.guard()) vm.applyFields(changed)
                        onDismiss()
                    }, Modifier.fillMaxWidth(), icon = Ph.check)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val base = vm.title.removeSuffix(".pdf")
                        SecondaryButton("Export answers", {
                            scope.launch {
                                val rows = listOf(listOf("Field", "Answer", "Page")) + vm.formData().map { (n, v, p) -> listOf(n, v, if (p > 0) "$p" else "") }
                                onExport("$base answers.xlsx", app.exopdf.pdf.Export.sheet("Answers", rows), app.exopdf.pdf.OfficeFormat.EXCEL.mime)
                            }
                        }, icon = Ph.fileXls)
                        SecondaryButton("Clear all", { if (vm.guard()) { vm.resetForm(); values.clear(); onDismiss() } }, icon = Ph.eraser, fg = Exo.Signal)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PropsSheet(vm: EditorViewModel, onDismiss: () -> Unit) {
    var p by remember { mutableStateOf<DocProps?>(null) }
    LaunchedEffect(Unit) { p = vm.props() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 18.dp).imePadding().verticalScroll(rememberScrollState())) {
            Text("Document properties", style = ExoType.title, color = Exo.Ink)
            Text("${vm.title}, ${vm.pageCount} pages", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(14.dp))
            val cur = p
            if (cur == null) CircularProgressIndicator(color = Exo.Cobalt) else {
                BoxField(cur.title, { p = cur.copy(title = it) }, Modifier.fillMaxWidth(), label = "Title")
                Spacer(Modifier.height(8.dp))
                BoxField(cur.author, { p = cur.copy(author = it) }, Modifier.fillMaxWidth(), label = "Author")
                Spacer(Modifier.height(8.dp))
                BoxField(cur.subject, { p = cur.copy(subject = it) }, Modifier.fillMaxWidth(), label = "Subject")
                Spacer(Modifier.height(8.dp))
                BoxField(cur.keywords, { p = cur.copy(keywords = it) }, Modifier.fillMaxWidth(), label = "Keywords")
                Spacer(Modifier.height(8.dp))
                Text("Created with: ${cur.producer.ifBlank { "not recorded" }}", style = ExoType.small, color = Exo.Mist)
                Spacer(Modifier.height(16.dp))
                PrimaryButton("Save properties", { vm.setProps(cur); onDismiss() }, Modifier.fillMaxWidth(), icon = Ph.check)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Raw content stream of one page, as text. The most direct control over a page there is. */
@Composable
fun SourceEditor(vm: EditorViewModel, onClose: () -> Unit) {
    SystemBars(darkBackground = Exo.dark)
    val page = vm.current
    var text by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(page) { text = runCatching { vm.pageSource(page) }.getOrElse { error = it.message; "" } }
    Column(Modifier.fillMaxSize().background(Exo.BenchRail).statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Ph.x, onClose, tint = Exo.BenchText)
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("Page ${page + 1} source", style = ExoType.bodyStrong, color = Exo.BenchText)
                Text("PDF drawing operators. Text that isn't valid PDF syntax is rejected.", style = ExoType.tiny, color = Exo.BenchMuted)
            }
            Box(
                Modifier.clip(RoundedCornerShape(11.dp)).background(Exo.Cobalt).clickable {
                    val t = text ?: return@clickable
                    vm.setPageSource(page, t) { ok -> if (ok) onClose() else error = "This source has a syntax error, so it wasn't applied." }
                }.padding(horizontal = 14.dp, vertical = 9.dp),
            ) { Text("Apply", style = ExoType.bodyStrong, color = Color.White) }
        }
        error?.let { Text(it, style = ExoType.small, color = Exo.Marker, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        val t = text
        if (t == null) CircularProgressIndicator(Modifier.padding(24.dp), color = Exo.Cobalt)
        else BasicTextField(
            t, { text = it; error = null },
            textStyle = ExoType.body.copy(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = Exo.BenchText, lineHeight = 18.sp),
            cursorBrush = SolidColor(Exo.Marker),
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(16.dp),
        )
    }
}

@Composable
fun SignaturePad(onSave: (Signature) -> Unit, onDismiss: () -> Unit) {
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Exo.Paper).padding(18.dp)) {
            Text("Your signature", style = ExoType.title, color = Exo.Ink)
            Text("Sign with a stylus or your finger. It's saved on this device for next time.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth().aspectRatio(2.4f).clip(RoundedCornerShape(14.dp)).background(Color.White).border(1.dp, Exo.Line, RoundedCornerShape(14.dp)),
            ) {
                Canvas(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        awaitEachGesture {
                            val d = awaitFirstDown()
                            val pts = arrayListOf(d.position)
                            current = pts.toList()
                            while (true) {
                                val ev = awaitPointerEvent()
                                val c = ev.changes.firstOrNull() ?: break
                                if (!c.pressed) break
                                pts.add(c.position)
                                current = pts.toList()
                                c.consume()
                            }
                            strokes.add(pts.toList())
                            current = emptyList()
                        }
                    },
                ) {
                    val baseY = size.height * 0.74f
                    drawLine(Color(0xFFDCE1EA), Offset(24f, baseY), Offset(size.width - 24f, baseY), 2f)
                    (strokes + listOf(current)).forEach { s ->
                        if (s.isEmpty()) return@forEach
                        val path = Path().apply { s.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }; if (s.size == 1) lineTo(s[0].x + 0.5f, s[0].y) }
                        drawPath(path, Color(0xFF1F3AA8), style = Stroke(width = 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton("Clear", { strokes.clear() })
                Spacer(Modifier.weight(1f))
                SecondaryButton("Cancel", onDismiss)
                PrimaryButton("Save and place", {
                    val all = strokes.flatten()
                    if (all.isEmpty()) return@PrimaryButton
                    val l = all.minOf { it.x }; val t = all.minOf { it.y }
                    val w = (all.maxOf { it.x } - l).coerceAtLeast(1f)
                    val h = (all.maxOf { it.y } - t).coerceAtLeast(1f)
                    onSave(Signature(h / w, strokes.map { s -> s.map { ((it.x - l) / w) to ((it.y - t) / w) } }))
                }, enabled = strokes.isNotEmpty())
            }
        }
    }
}
