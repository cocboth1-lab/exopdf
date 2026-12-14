package app.exopdf.editor

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.exopdf.pdf.ExoFonts
import app.exopdf.pdf.ImageObj
import app.exopdf.pdf.InkKind
import app.exopdf.pdf.InkObj
import app.exopdf.pdf.NRect
import app.exopdf.pdf.PageObject
import app.exopdf.pdf.RedactObj
import app.exopdf.pdf.ShapeKind
import app.exopdf.pdf.ShapeObj
import app.exopdf.pdf.TextAlign
import app.exopdf.pdf.TextMetrics
import app.exopdf.pdf.TextObj
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PhIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class G { PAN, MOVE, MOVE_TEXT, MOVE_FIELD, RESIZE, DRAW, TAP }

private data class Frame(val origin: Offset, val pageW: Float, val pageH: Float, val scale: Float, val offset: Offset) {
    fun toNorm(p: Offset) = Offset((p.x - origin.x - offset.x) / scale / pageW, (p.y - origin.y - offset.y) / scale / pageH)
    fun toScreen(nx: Float, ny: Float) = Offset(origin.x + offset.x + nx * pageW * scale, origin.y + offset.y + ny * pageH * scale)
}

/** Screen positions of an object's handles: endpoints for lines, otherwise the 8 box handles. */
private fun handlePoints(o: PageObject): List<Pair<Float, Float>> {
    if (o is ShapeObj && (o.kind == ShapeKind.LINE || o.kind == ShapeKind.ARROW)) return listOf(o.x1 to o.y1, o.x2 to o.y2)
    val b = o.bounds.normalized()
    return if (o is TextObj) listOf(b.l to b.t, b.r to b.t, b.r to b.b, b.l to b.b)
    else listOf(b.l to b.t, b.cx to b.t, b.r to b.t, b.r to b.cy, b.r to b.b, b.cx to b.b, b.l to b.b, b.l to b.cy)
}

@Composable
fun PageViewport(
    vm: EditorViewModel, penOnly: Boolean, onInspector: () -> Unit, onEditText: () -> Unit,
    /** A tool that needs the screen's help: an area for links, crop, snapshot and fields, or a point for stamps. */
    onArea: (Tool, NRect) -> Unit = { _, _ -> },
    onFieldAction: (String) -> Unit = {},
    showHud: Boolean = true,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val g = vm.geometry()
    var scale by remember(vm.current) { mutableFloatStateOf(1f) }
    var offset by remember(vm.current) { mutableStateOf(Offset.Zero) }
    var liveStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var liveRect by remember { mutableStateOf<Pair<Offset, Offset>?>(null) }
    /** Drag offset (normalized) while original text is being moved. */
    var textDrag by remember { mutableStateOf<Offset?>(null) }
    /** Drag offset (normalized) while a form field is being moved. */
    var fieldDrag by remember { mutableStateOf<Offset?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var bmp by remember(vm.current) { mutableStateOf<ImageBitmap?>(null) }
    val images = remember { mutableStateMapOf<String, ImageBitmap>() }

    LaunchedEffect(vm.version, vm.current, vm.mode) {
        if (vm.mode == Mode.EDIT || vm.mode == Mode.ANNOTATE) vm.ensureBlocks()
        vm.ensurePageInfo()
    }
    val pendingImages = (vm.currentObjects.filterIsInstance<ImageObj>().map { it.path } +
        vm.currentObjects.filterIsInstance<app.exopdf.pdf.StampObj>().mapNotNull { it.imagePath }).filter { it !in images }
    LaunchedEffect(pendingImages) {
        for (p in pendingImages) withContext(Dispatchers.IO) { BitmapFactory.decodeFile(p)?.asImageBitmap() }?.let { images[p] = it }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().clipToBounds()
            .background(Brush.radialGradient(listOf(Exo.BenchGlow, Exo.Bench), radius = 1400f)),
    ) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()
        val margin = with(density) { 16.dp.toPx() }
        val hud = with(density) { 52.dp.toPx() }
        val availW = boxW - 2 * margin
        val availH = (boxH - margin - hud).coerceAtLeast(100f)
        val aspect = g.displayW / g.displayH
        val pageW = min(availW, availH * aspect)
        val pageH = pageW / aspect
        val origin = Offset((boxW - pageW) / 2f, margin + (availH - pageH) / 2f)
        val frame = Frame(origin, pageW, pageH, scale, offset)
        val frameState = rememberUpdatedState(frame)
        val penOnlyState = rememberUpdatedState(penOnly)
        val handleSlop = with(density) { 22.dp.toPx() }
        val hitSlop = with(density) { 10.dp.toPx() }

        val bucket = when { scale < 1.4f -> 1; scale < 2.6f -> 2; else -> 3 }
        val renderW = (pageW * bucket).roundToInt()
        LaunchedEffect(vm.version, vm.current, renderW) {
            vm.renderPage(vm.current, renderW)?.let { bmp = it.asImageBitmap() }
        }

        fun applyZoom(zoom: Float, pan: Offset, centroid: Offset) {
            val f = frameState.value
            val ns = (f.scale * zoom).coerceIn(1f, 6f)
            val k = ns / f.scale
            var no = centroid - f.origin - (centroid - f.origin - f.offset) * k + pan
            if (ns <= 1.001f) no = Offset.Zero
            scale = ns
            offset = no
        }

        Canvas(
            Modifier.fillMaxSize().pointerInput(vm.tool, vm.mode, vm.current) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val f0 = frameState.value
                    val stylus = down.type == PointerType.Stylus || down.type == PointerType.Eraser
                    val tool = vm.tool
                    val drawing = tool == Tool.DRAW || tool == Tool.MARKER || tool == Tool.SHAPE || tool == Tool.REDACT ||
                        tool == Tool.MARKUP || tool == Tool.NOTE || tool == Tool.CALLOUT || tool.picksArea
                    val start = down.position
                    val n0 = f0.toNorm(start)
                    val slopX = hitSlop / (f0.pageW * f0.scale)
                    val slopY = hitSlop / (f0.pageH * f0.scale)
                    val wasSelected = vm.selection
                    var kind = when {
                        drawing && penOnlyState.value && !stylus -> G.PAN
                        drawing -> G.DRAW
                        tool == Tool.SELECT -> G.PAN
                        else -> G.TAP
                    }
                    var target: PageObject? = null
                    var handle = -1
                    if (tool == Tool.SELECT) {
                        val sel = vm.selectedObject
                        if (sel != null && !sel.locked) {
                            handle = handlePoints(sel).indexOfFirst { (x, y) -> (f0.toScreen(x, y) - start).getDistance() < handleSlop }
                        }
                        if (handle >= 0) { kind = G.RESIZE; target = sel }
                        else {
                            val h = vm.hit(n0.x, n0.y, slopX, slopY)
                            if (h is Sel.Field && h == wasSelected && vm.mode == Mode.FORMS) {
                                kind = G.MOVE_FIELD
                            } else if (h is Sel.Obj) {
                                kind = G.MOVE
                                target = vm.currentObjects.firstOrNull { it.id == h.id }
                                vm.select(h)
                            } else if (h != null && h == wasSelected && (h is Sel.Block || h is Sel.Para)) {
                                // Original text moves once it is selected, so page swipes stay safe.
                                kind = G.MOVE_TEXT
                            }
                        }
                    }
                    val points = ArrayList<Offset>()
                    if (kind == G.DRAW) points.add(n0)
                    var last = start
                    var moved = false
                    var multi = false
                    var undoPushed = false

                    while (true) {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.size >= 2) {
                            if (!multi) { multi = true; liveStroke = emptyList(); liveRect = null }
                            applyZoom(ev.calculateZoom(), ev.calculatePan(), ev.calculateCentroid(useCurrent = true))
                            ev.changes.forEach { it.consume() }
                            continue
                        }
                        if (pressed.isEmpty()) {
                            val f = frameState.value
                            if (!multi) {
                                if (!moved) {
                                    // Tap
                                    when (tool) {
                                        Tool.SELECT -> {
                                            val h = vm.hit(n0.x, n0.y, slopX, slopY)
                                            vm.select(h)
                                            if (h != null && h == wasSelected) {
                                                val o = vm.selectedObject
                                                when {
                                                    h is Sel.Ocr -> vm.convertOcr(h.index) { onEditText() }
                                                    o is TextObj || vm.selectedTarget != null -> onEditText()
                                                }
                                            }
                                        }
                                        Tool.TEXT -> { vm.createText(n0.x, n0.y); vm.tool = Tool.SELECT; onEditText() }
                                        Tool.NOTE -> { vm.addNote(n0.x to n0.y, null); vm.tool = Tool.SELECT; onEditText() }
                                        Tool.CALLOUT -> {
                                            val g0 = vm.geometry()
                                            vm.addNote((n0.x + 30f / g0.displayW) to (n0.y - 70f / g0.displayH), null, target = n0.x to n0.y)
                                            vm.tool = Tool.SELECT; onEditText()
                                        }
                                        Tool.STAMP -> onArea(Tool.STAMP, NRect(n0.x, n0.y, n0.x, n0.y))
                                        Tool.LINK, Tool.CROP, Tool.SNAP -> vm.message = "Drag over the area"
                                        Tool.MARKUP -> vm.message = "Drag across the text to mark"
                                        Tool.DRAW -> if (kind == G.DRAW) vm.addStroke(listOf(n0.x to n0.y), InkKind.PEN)
                                        else -> tool.newField?.let { nf ->
                                            val g0 = vm.geometry()
                                            val (wPt, hPt) = when (nf) {
                                                app.exopdf.pdf.NewField.CHECK, app.exopdf.pdf.NewField.RADIO -> 14f to 14f
                                                app.exopdf.pdf.NewField.SIGNATURE -> 170f to 44f
                                                app.exopdf.pdf.NewField.DATE -> 100f to 22f
                                                else -> 170f to 22f
                                            }
                                            val w = wPt / g0.displayW; val h = hPt / g0.displayH
                                            val l = n0.x.coerceIn(0f, 1f - w); val t = (n0.y - h / 2).coerceIn(0f, 1f - h)
                                            onArea(tool, NRect(l, t, l + w, t + h))
                                        }
                                    }
                                } else when (kind) {
                                    G.DRAW -> {
                                        val end = liveRect?.second ?: f.toNorm(last)
                                        when (tool) {
                                            Tool.DRAW -> vm.addStroke(points.map { it.x to it.y }, InkKind.PEN)
                                            Tool.MARKER -> vm.addStroke(points.map { it.x to it.y }, InkKind.MARKER)
                                            Tool.SHAPE -> if (abs(end.x - n0.x) > 0.008f || abs(end.y - n0.y) > 0.008f)
                                                vm.addObject(ShapeObj(kind = vm.shapeKind, x1 = n0.x, y1 = n0.y, x2 = end.x, y2 = end.y, color = vm.shapeColor))
                                            Tool.REDACT -> if (abs(end.x - n0.x) > 0.006f && abs(end.y - n0.y) > 0.004f)
                                                vm.addObject(RedactObj(rect = NRect.of(n0.x, n0.y, end.x, end.y)))
                                            Tool.MARKUP -> vm.addMark(n0.x to n0.y, end.x to end.y)
                                            Tool.NOTE -> {
                                                val r = NRect.of(n0.x, n0.y, end.x, end.y)
                                                vm.addNote(r.l to r.t, r.w.takeIf { it > 0.05f }); vm.tool = Tool.SELECT; onEditText()
                                            }
                                            Tool.CALLOUT -> { vm.addNote(end.x to end.y, null, target = n0.x to n0.y); vm.tool = Tool.SELECT; onEditText() }
                                            else -> if (tool.picksArea && abs(end.x - n0.x) > 0.01f && abs(end.y - n0.y) > 0.006f) onArea(tool, NRect.of(n0.x, n0.y, end.x, end.y))
                                        }
                                    }
                                    G.MOVE_TEXT -> {
                                        val d = f.toNorm(last) - n0
                                        textDrag = null
                                        vm.moveTarget(d.x, d.y)
                                    }
                                    G.MOVE_FIELD -> {
                                        val d = f.toNorm(last) - n0
                                        fieldDrag = null
                                        (vm.selection as? Sel.Field)?.let { vm.moveField(it.index, d.x, d.y) }
                                    }
                                    G.PAN -> if (f.scale <= 1.01f) {
                                        val dx = last.x - start.x
                                        val dy = last.y - start.y
                                        if (abs(dx) > f.pageW * 0.18f && abs(dx) > abs(dy) * 1.5f) vm.goTo(vm.current + if (dx < 0) 1 else -1)
                                    }
                                    else -> Unit
                                }
                            }
                            liveStroke = emptyList()
                            liveRect = null
                            if (kind != G.MOVE_TEXT || !moved) textDrag = null
                            if (kind != G.MOVE_FIELD || !moved) fieldDrag = null
                            break
                        }
                        if (multi) { ev.changes.forEach { it.consume() }; continue }
                        val ch = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                        val p = ch.position
                        if (!moved && (p - start).getDistance() > viewConfiguration.touchSlop) moved = true
                        val delta = p - last
                        last = p
                        val f = frameState.value
                        if (moved) when (kind) {
                            G.PAN -> if (f.scale > 1.01f) offset += delta
                            G.MOVE_TEXT -> textDrag = f.toNorm(p) - n0
                            G.MOVE_FIELD -> fieldDrag = f.toNorm(p) - n0
                            G.MOVE -> target?.let { t ->
                                if (!undoPushed) { vm.pushUndo(); undoPushed = true }
                                vm.updateObject(t.id, recordUndo = false) { it.moved(delta.x / (f.pageW * f.scale), delta.y / (f.pageH * f.scale)) }
                            }
                            G.RESIZE -> target?.let { t ->
                                if (!undoPushed) { vm.pushUndo(); undoPushed = true }
                                val total = f.toNorm(p) - n0
                                vm.updateObject(t.id, recordUndo = false) { resize(t, handle, total.x, total.y, g.displayW / g.displayH) }
                            }
                            G.DRAW -> {
                                val n = f.toNorm(p)
                                if (tool == Tool.DRAW || tool == Tool.MARKER) {
                                    val lp = points.last()
                                    if (abs(n.x - lp.x) * f.pageW * f.scale + abs(n.y - lp.y) * f.pageH * f.scale > 2f) points.add(n)
                                    liveStroke = points.toList()
                                } else liveRect = n0 to n
                            }
                            G.TAP -> Unit
                        }
                        ch.consume()
                    }
                }
            },
        ) {
            val f = frame
            withTransform({
                translate(f.origin.x + f.offset.x, f.origin.y + f.offset.y)
                scale(f.scale, f.scale, pivot = Offset.Zero)
            }) {
                drawRect(Color.White, size = Size(pageW, pageH))
                // On the light desk the paper needs an edge.
                if (!Exo.dark) drawRect(Color(0xFFCDD4E1), Offset(-1f / f.scale, -1f / f.scale), Size(pageW + 2f / f.scale, pageH + 2f / f.scale), style = Stroke(1f / f.scale))
                bmp?.let { drawImage(it, dstSize = IntSize(pageW.roundToInt(), pageH.roundToInt())) }
                val px = 1f / f.scale
                if (vm.mode == Mode.EDIT && vm.tool == Tool.SELECT && vm.restricted == null && !vm.readMode) {
                    vm.blocks.forEach { b ->
                        if (!b.invisible) drawRect(Exo.Cobalt.copy(alpha = 0.22f), Offset(b.bounds.l * pageW, b.bounds.t * pageH), Size(b.bounds.w * pageW, b.bounds.h * pageH), style = Stroke(px))
                    }
                    val dash = PathEffect.dashPathEffect(floatArrayOf(5f * px, 3f * px))
                    vm.currentOcr.forEach { l ->
                        val r = l.bounds
                        drawRect(Exo.Cobalt.copy(alpha = 0.06f), Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH))
                        // Light under-stroke so the outline shows on dark scans too.
                        drawRect(Color.White.copy(alpha = 0.7f), Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH), style = Stroke(1.5f * px))
                        drawRect(Exo.Cobalt, Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH), style = Stroke(1.5f * px, pathEffect = dash))
                    }
                }
                vm.currentObjects.forEach { o -> if (o.visible) drawObject(ctx, o, pageW, pageH, pageW / g.displayW, images) }
                fun box(r: NRect) = Offset(r.l * pageW, r.t * pageH) to Size(r.w * pageW, r.h * pageH)
                // Links: a light dashed outline while editing, so they can be found and picked.
                if (!vm.readMode && (vm.mode == Mode.EDIT && vm.tool == Tool.SELECT || vm.restricted != null)) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(4f * px, 3f * px))
                    vm.links.forEach { l -> val (o, z) = box(l.rect); drawRect(Exo.Cobalt.copy(alpha = 0.7f), o, z, style = Stroke(px, pathEffect = dash)) }
                }
                // Form fields
                if (!vm.readMode && (vm.mode == Mode.FORMS || vm.mode == Mode.FILL)) {
                    vm.fieldBoxes.forEachIndexed { i, fb ->
                        val moving = (vm.selection as? Sel.Field)?.index == i && fieldDrag != null
                        val r = if (moving) fb.rect.offset(fieldDrag!!.x, fieldDrag!!.y) else fb.rect
                        val (o, z) = box(r)
                        drawRect(Exo.Cobalt.copy(alpha = if (vm.mode == Mode.FORMS) 0.10f else 0.05f), o, z)
                        drawRect(Exo.Cobalt.copy(alpha = 0.55f), o, z, style = Stroke(px))
                        if (vm.mode == Mode.FORMS && fb.rect.h * pageH * f.scale > 9f) drawIntoCanvas { c ->
                            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                                color = android.graphics.Color.argb(200, 51, 70, 240); textSize = 8.5f * px * density.density
                                typeface = android.graphics.Typeface.DEFAULT_BOLD
                            }
                            c.nativeCanvas.drawText(fb.name.take(28), o.x + 2f * px, o.y - 2f * px, paint)
                        }
                    }
                }
                // Find matches on this page; the current one stands out.
                val cur = vm.hits.getOrNull(vm.hitIndex)
                vm.hits.forEach { hh ->
                    if (hh.page != vm.current) return@forEach
                    val (o, z) = box(hh.rect)
                    val on = hh == cur
                    drawRect(Exo.Marker.copy(alpha = if (on) 0.55f else 0.3f), o, z, blendMode = androidx.compose.ui.graphics.BlendMode.Multiply)
                    if (on) drawRect(Color(0xFFF08C00), o, z, style = Stroke(1.5f * px))
                }
                // live previews
                if (liveStroke.size > 1) {
                    val marker = vm.tool == Tool.MARKER
                    drawPath(pathOf(liveStroke.map { it.x to it.y }, pageW, pageH),
                        color = Color(if (marker) vm.markerColor else vm.penColor).copy(alpha = if (marker) 0.4f else 1f),
                        style = Stroke(width = (if (marker) 12f else vm.penWidth) * pageW / g.displayW, cap = if (marker) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round))
                }
                liveRect?.let { (a, b) ->
                    val r = NRect.of(a.x, a.y, b.x, b.y)
                    val t = vm.tool
                    if (t == Tool.CALLOUT) drawLine(Exo.Cobalt, Offset(a.x * pageW, a.y * pageH), Offset(b.x * pageW, b.y * pageH), 1.5f * px)
                    else if (t == Tool.MARKUP) drawRect(Color(vm.markColor).copy(alpha = 0.25f), Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH))
                    else if (t.picksArea || t == Tool.NOTE) {
                        drawRect(Exo.Cobalt.copy(alpha = 0.08f), Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH))
                        drawRect(Exo.Cobalt, Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH), style = Stroke(1.5f * px, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f * px, 4f * px))))
                    }
                    else if (vm.tool == Tool.REDACT) drawRect(Color.Black.copy(alpha = 0.7f), Offset(r.l * pageW, r.t * pageH), Size(r.w * pageW, r.h * pageH))
                    else drawObject(ctx, ShapeObj(kind = vm.shapeKind, x1 = a.x, y1 = a.y, x2 = b.x, y2 = b.y, color = vm.shapeColor), pageW, pageH, pageW / g.displayW, images)
                }
                // selection
                (vm.selectedLink?.rect ?: vm.selectedField?.rect?.let { fr -> fieldDrag?.let { fr.offset(it.x, it.y) } ?: fr })?.let { r ->
                    val pad = 2f * px
                    drawRect(Exo.Cobalt, Offset(r.l * pageW - pad, r.t * pageH - pad), Size(r.w * pageW + 2 * pad, r.h * pageH + 2 * pad), style = Stroke(2f * px))
                }
                (vm.selectedTarget?.bounds ?: vm.selectedOcr?.bounds)?.let { r ->
                    val pad = 3f * px
                    val d = textDrag
                    if (d != null && bmp != null) {
                        // Ghost: hide the text at its old place and show it following the finger.
                        val img = bmp!!
                        drawRect(Color.White, Offset(r.l * pageW - pad, r.t * pageH - pad), Size(r.w * pageW + 2 * pad, r.h * pageH + 2 * pad))
                        val sx = (r.l - 0.004f).coerceAtLeast(0f); val sy = (r.t - 0.004f).coerceAtLeast(0f)
                        val ex = (r.r + 0.004f).coerceAtMost(1f); val ey = (r.b + 0.004f).coerceAtMost(1f)
                        drawImage(
                            img,
                            srcOffset = IntOffset((sx * img.width).roundToInt(), (sy * img.height).roundToInt()),
                            srcSize = IntSize(((ex - sx) * img.width).roundToInt().coerceAtLeast(1), ((ey - sy) * img.height).roundToInt().coerceAtLeast(1)),
                            dstOffset = IntOffset(((sx + d.x) * pageW).roundToInt(), ((sy + d.y) * pageH).roundToInt()),
                            dstSize = IntSize(((ex - sx) * pageW).roundToInt().coerceAtLeast(1), ((ey - sy) * pageH).roundToInt().coerceAtLeast(1)),
                        )
                    }
                    val o = d ?: Offset.Zero
                    drawRect(Exo.Cobalt.copy(alpha = 0.08f), Offset((r.l + o.x) * pageW - pad, (r.t + o.y) * pageH - pad), Size(r.w * pageW + 2 * pad, r.h * pageH + 2 * pad))
                    drawRect(Exo.Cobalt, Offset((r.l + o.x) * pageW - pad, (r.t + o.y) * pageH - pad), Size(r.w * pageW + 2 * pad, r.h * pageH + 2 * pad), style = Stroke(1.5f * px))
                }
                vm.selectedObject?.let { o ->
                    val b = o.bounds.normalized()
                    val pad = 3f * px
                    val dash = if (o.locked || !o.visible) PathEffect.dashPathEffect(floatArrayOf(6f * px, 4f * px)) else null
                    drawRect(Exo.Cobalt, Offset(b.l * pageW - pad, b.t * pageH - pad), Size(b.w * pageW + 2 * pad, b.h * pageH + 2 * pad), style = Stroke(1.5f * px, pathEffect = dash))
                    if (!o.locked) handlePoints(o).forEach { (x, y) ->
                        val c = Offset(x * pageW, y * pageH)
                        val s = 9f * px
                        drawRect(Color.White, c - Offset(s / 2, s / 2), Size(s, s))
                        drawRect(Exo.Cobalt, c - Offset(s / 2, s / 2), Size(s, s), style = Stroke(1.5f * px))
                    }
                }
            }
        }

        // Floating toolbar above the selection
        val selBounds = vm.selectedObject?.bounds?.normalized() ?: vm.selectedTarget?.bounds ?: vm.selectedOcr?.bounds ?: vm.selectedLink?.rect ?: vm.selectedField?.rect
        if (selBounds != null && vm.tool == Tool.SELECT && textDrag == null && fieldDrag == null) {
            val topLeft = frame.toScreen(selBounds.l, selBounds.t)
            val bottom = frame.toScreen(selBounds.r, selBounds.b)
            val barH = with(density) { 46.dp.toPx() }
            val gap = with(density) { 14.dp.toPx() }
            val y = if (topLeft.y - barH - gap > 0) topLeft.y - barH - gap else min(bottom.y + gap, boxH - barH - hud)
            var barW by remember { mutableFloatStateOf(0f) }
            val cx = (topLeft.x + bottom.x) / 2f
            val x = (cx - barW / 2f).coerceIn(8f, max(8f, boxW - barW - 8f))
            Box(
                Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .onSizeChanged { barW = it.width.toFloat() },
            ) { SelectionBar(vm, onInspector, onEditText, onFieldAction) { clipboard.setText(androidx.compose.ui.text.AnnotatedString(it)) } }
        }

        // Scanned page: say what is happening with text recognition.
        if (vm.mode == Mode.EDIT && vm.pageIsScanned && selBounds == null) {
            val running = vm.ocrRunningHere
            val n = vm.currentOcr.size
            val recognized = vm.pageIds.getOrNull(vm.current) in vm.ocr
            Row(
                Modifier.align(Alignment.TopCenter).padding(top = 10.dp)
                    .shadow(8.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).background(Exo.Chrome)
                    .clickable(enabled = !running && !recognized) { vm.runOcr() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhIcon(Ph.scan, tint = if (running) Exo.Marker else Color.White, size = 16.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    when {
                        running -> "Reading the text on this page"
                        recognized && n > 0 -> "Scanned page, $n lines. Tap one to edit."
                        recognized -> "No text found on this page"
                        else -> "Scanned page. Tap to read its text"
                    },
                    style = ExoType.label, color = Color.White,
                )
            }
        }

        // HUD
        if (showHud) Row(Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
            Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Exo.Hud), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ph.caretLeft, { vm.goTo(vm.current - 1) }, tint = Exo.BenchText, enabled = vm.current > 0, size = 34.dp, iconSize = 16.dp)
                Text("${vm.current + 1} / ${vm.pageCount}", style = ExoType.label, color = Exo.BenchText)
                IconBtn(Ph.caretRight, { vm.goTo(vm.current + 1) }, tint = Exo.BenchText, enabled = vm.current < vm.pageCount - 1, size = 34.dp, iconSize = 16.dp)
            }
            Spacer(Modifier.weight(1f))
            Row(
                Modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(Exo.Hud).clickable { scale = 1f; offset = Offset.Zero }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhIcon(Ph.search, tint = Exo.BenchText, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text("${(scale * 100).roundToInt()}%", style = ExoType.label, color = Exo.BenchText)
            }
        }
    }
}

private fun resize(o: PageObject, handle: Int, dx: Float, dy: Float, aspect: Float): PageObject {
    if (o is ShapeObj && (o.kind == ShapeKind.LINE || o.kind == ShapeKind.ARROW)) {
        return if (handle == 0) o.copy(x1 = o.x1 + dx, y1 = o.y1 + dy) else o.copy(x2 = o.x2 + dx, y2 = o.y2 + dy)
    }
    val b = o.bounds.normalized()
    if (o is TextObj) {
        // Corners: 0 tl, 1 tr, 2 br, 3 bl. Keep proportions, anchor the opposite corner.
        val sy = when (handle) { 0, 1 -> -dy; else -> dy }
        val k = ((b.h + sy) / b.h).coerceIn(0.1f, 20f)
        val nw = b.w * k; val nh = b.h * k
        val r = when (handle) {
            0 -> NRect(b.r - nw, b.b - nh, b.r, b.b)
            1 -> NRect(b.l, b.b - nh, b.l + nw, b.b)
            3 -> NRect(b.r - nw, b.t, b.r, b.t + nh)
            else -> NRect(b.l, b.t, b.l + nw, b.t + nh)
        }
        return o.resized(r, aspect)
    }
    var l = b.l; var t = b.t; var r = b.r; var bb = b.b
    when (handle) {
        0 -> { l += dx; t += dy }
        1 -> t += dy
        2 -> { r += dx; t += dy }
        3 -> r += dx
        4 -> { r += dx; bb += dy }
        5 -> bb += dy
        6 -> { l += dx; bb += dy }
        7 -> l += dx
    }
    val min = 0.006f
    if (r - l < min) { if (handle in listOf(0, 6, 7)) l = r - min else r = l + min }
    if (bb - t < min) { if (handle in listOf(0, 1, 2)) t = bb - min else bb = t + min }
    return o.resized(NRect(l, t, r, bb), aspect)
}

private fun pathOf(points: List<Pair<Float, Float>>, w: Float, h: Float): Path = Path().apply {
    points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * w, y * h) else lineTo(x * w, y * h) }
    if (points.size == 1) { val (x, y) = points[0]; lineTo(x * w + 0.1f, y * h) }
}

/** Draws an object in page-local pixels. [k] converts PDF points to pixels. */
private fun DrawScope.drawObject(
    ctx: android.content.Context, o: PageObject, w: Float, h: Float, k: Float, images: Map<String, ImageBitmap>,
) {
    when (o) {
        is TextObj -> drawIntoCanvas { c ->
            val paint = ExoFonts.paint(ctx, o.font, o.bold, o.sizePt * k).apply { color = o.color }
            val left = o.x * w
            val top = o.y * h
            val boxW = o.w * w
            o.text.split('\n').forEachIndexed { i, line ->
                val lw = paint.measureText(line)
                val x = when (o.align) {
                    TextAlign.LEFT -> left
                    TextAlign.CENTER -> left + (boxW - lw) / 2f
                    TextAlign.RIGHT -> left + boxW - lw
                }
                c.nativeCanvas.drawText(line, x, top + o.sizePt * k * (TextMetrics.ASCENT + TextMetrics.LINE * i), paint)
            }
        }
        is InkObj -> {
            val marker = o.kind == InkKind.MARKER
            val style = Stroke(width = o.widthPt * k, cap = if (marker) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round)
            o.strokes.forEach { s -> drawPath(pathOf(s, w, h), Color(o.color).copy(alpha = o.alpha), style = style) }
        }
        is ShapeObj -> {
            val stroke = Stroke(width = o.widthPt * k, cap = StrokeCap.Round, join = StrokeJoin.Round)
            val color = Color(o.color)
            val b = o.bounds
            val tl = Offset(b.l * w, b.t * h)
            val sz = Size(b.w * w, b.h * h)
            when (o.kind) {
                ShapeKind.RECT -> { o.fill?.let { drawRect(Color(it), tl, sz) }; drawRect(color, tl, sz, style = stroke) }
                ShapeKind.ELLIPSE -> { o.fill?.let { drawOval(Color(it), tl, sz) }; drawOval(color, tl, sz, style = stroke) }
                ShapeKind.LINE, ShapeKind.ARROW -> {
                    val a = Offset(o.x1 * w, o.y1 * h)
                    val e = Offset(o.x2 * w, o.y2 * h)
                    drawLine(color, a, e, o.widthPt * k, StrokeCap.Round)
                    if (o.kind == ShapeKind.ARROW) {
                        val ang = atan2(e.y - a.y, e.x - a.x)
                        val len = max(o.widthPt * 4f, 8f) * k
                        for (d in floatArrayOf(2.6f, -2.6f)) drawLine(color, e, Offset(e.x + len * cos(ang + d), e.y + len * sin(ang + d)), o.widthPt * k, StrokeCap.Round)
                    }
                }
            }
        }
        is ImageObj -> images[o.path]?.let {
            drawImage(it, dstOffset = IntOffset((o.rect.l * w).roundToInt(), (o.rect.t * h).roundToInt()),
                dstSize = IntSize((o.rect.w * w).roundToInt().coerceAtLeast(1), (o.rect.h * h).roundToInt().coerceAtLeast(1)), alpha = o.opacity)
        }
        is RedactObj -> {
            val tl = Offset(o.rect.l * w, o.rect.t * h)
            val sz = Size(o.rect.w * w, o.rect.h * h)
            drawRect(Color.Black, tl, sz)
            drawRect(Exo.Signal, tl, sz, style = Stroke(1.5f))
        }
        is app.exopdf.pdf.NoteObj, is app.exopdf.pdf.StampObj, is app.exopdf.pdf.MarkObj ->
            drawPrims(ctx, app.exopdf.pdf.Prims.of(ctx, o, w / k, h / k), k, images)
    }
}

/** Screen version of [app.exopdf.pdf.Baker.drawPrims]. [k] converts points to pixels. */
private fun DrawScope.drawPrims(ctx: android.content.Context, prims: List<app.exopdf.pdf.Prim>, k: Float, images: Map<String, ImageBitmap>) {
    for (p in prims) when (p) {
        is app.exopdf.pdf.Prim.Box -> {
            val tl = Offset(p.l * k, p.t * k); val sz = Size((p.r - p.l) * k, (p.b - p.t) * k)
            val cr = androidx.compose.ui.geometry.CornerRadius(p.radius * k, p.radius * k)
            p.fill?.let { drawRoundRect(Color(it).copy(alpha = p.fillAlpha), tl, sz, cr, blendMode = if (p.multiply) androidx.compose.ui.graphics.BlendMode.Multiply else DrawScope.DefaultBlendMode) }
            p.stroke?.let {
                val i = p.strokeW * k / 2f
                drawRoundRect(Color(it), tl + Offset(i, i), Size(sz.width - 2 * i, sz.height - 2 * i), androidx.compose.ui.geometry.CornerRadius((p.radius * k - i).coerceAtLeast(0f)), style = Stroke(p.strokeW * k))
            }
        }
        is app.exopdf.pdf.Prim.Path -> {
            val path = Path().apply {
                p.points.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x * k, y * k) else lineTo(x * k, y * k) }
                if (p.closed) close()
            }
            if (p.filled) drawPath(path, Color(p.color))
            drawPath(path, Color(p.color), style = Stroke(p.width * k, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        is app.exopdf.pdf.Prim.Text -> drawIntoCanvas { c ->
            val paint = ExoFonts.paint(ctx, p.font, p.bold, p.size * k).apply { color = p.color }
            c.nativeCanvas.drawText(p.text, p.x * k, p.baseline * k, paint)
        }
        is app.exopdf.pdf.Prim.Picture -> images[p.path]?.let {
            drawImage(it, dstOffset = IntOffset((p.l * k).roundToInt(), (p.t * k).roundToInt()),
                dstSize = IntSize(((p.r - p.l) * k).roundToInt().coerceAtLeast(1), ((p.b - p.t) * k).roundToInt().coerceAtLeast(1)))
        }
    }
}

@Composable
private fun SelectionBar(vm: EditorViewModel, onInspector: () -> Unit, onEditText: () -> Unit, onFieldAction: (String) -> Unit, onCopy: (String) -> Unit) {
    val o = vm.selectedObject
    val target = vm.selectedTarget
    val block = target?.head
    val ocrSel = vm.selection as? Sel.Ocr
    Row(
        Modifier.shadow(10.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Exo.Chrome).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val white = Color.White
        val link = vm.selectedLink
        val field = vm.selectedField
        when {
            link != null -> {
                val pg = link.page
                Row(
                    Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).clickable { onFieldAction("link") }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhIcon(if (pg != null) Ph.arrowRight else Ph.arrowSquareOut, tint = white, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (pg != null) "Go to page ${pg + 1}" else link.target.removePrefix("https://").removePrefix("mailto:").take(26),
                        style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white, maxLines = 1)
                }
                if (vm.restricted == null) IconBtn(Ph.trash, { vm.removeLink((vm.selection as Sel.Link).index) }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
            field != null -> {
                Text(field.name.ifBlank { "Field" }.take(22), style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white,
                    modifier = Modifier.padding(horizontal = 8.dp), maxLines = 1)
                if (vm.mode == Mode.FORMS) {
                    IconBtn(Ph.pencil, { onFieldAction("rename") }, tint = white, size = 36.dp, iconSize = 18.dp)
                    IconBtn(Ph.trash, { vm.deleteField((vm.selection as Sel.Field).index) }, tint = white, size = 36.dp, iconSize = 18.dp)
                } else Text("Fill", style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Exo.Cobalt).clickable { onFieldAction("fill") }.padding(horizontal = 12.dp, vertical = 9.dp))
            }
            block != null -> {
                Row(
                    Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onEditText).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhIcon(Ph.pencil, tint = white, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Edit text", style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white)
                }
                if (vm.canToggleParagraph()) {
                    Text(
                        if (target.isPara) "Paragraph" else "Line",
                        style = ExoType.label, color = white,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.08f))
                            .clickable { vm.toggleLineOrParagraph() }.padding(horizontal = 10.dp, vertical = 9.dp),
                    )
                } else Text(block.fontName.take(14), style = ExoType.label, color = Exo.BenchMuted, modifier = Modifier.padding(horizontal = 6.dp))
                IconBtn(Ph.copy, { onCopy(target.text) }, tint = white, size = 36.dp, iconSize = 18.dp)
                IconBtn(Ph.trash, { vm.deleteTarget() }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
            ocrSel != null -> {
                val line = vm.selectedOcr
                Row(
                    Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).clickable { vm.convertOcr(ocrSel.index) { onEditText() } }.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhIcon(Ph.pencil, tint = white, size = 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("Edit text", style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white)
                }
                Text("Scanned", style = ExoType.label, color = Exo.BenchMuted, modifier = Modifier.padding(horizontal = 6.dp))
                IconBtn(Ph.copy, { line?.let { onCopy(it.text) } }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
            o != null && o.locked -> {
                Text("Locked", style = ExoType.label, color = Exo.BenchMuted, modifier = Modifier.padding(horizontal = 8.dp))
                IconBtn(Ph.lockOpen, { vm.updateObject(o.id) { it.withFlags(locked = false) } }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
            o is TextObj -> {
                Text(
                    o.font.label, style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.08f))
                        .clickable { vm.updateText(o.id) { t -> t.copy(font = app.exopdf.pdf.FontKind.entries[(t.font.ordinal + 1) % app.exopdf.pdf.FontKind.entries.size]) } }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                )
                IconBtn(Ph.minus, { vm.updateText(o.id) { it.copy(sizePt = (it.sizePt - 1f).coerceAtLeast(4f)) } }, tint = white, size = 32.dp, iconSize = 15.dp)
                Text(fmt(o.sizePt), style = ExoType.label.copy(fontSize = ExoType.bodyStrong.fontSize), color = white)
                IconBtn(Ph.plus, { vm.updateText(o.id) { it.copy(sizePt = it.sizePt + 1f) } }, tint = white, size = 32.dp, iconSize = 15.dp)
                IconBtn(Ph.textB, { vm.updateText(o.id) { it.copy(bold = !it.bold) } }, tint = if (o.bold) Exo.Marker else white, size = 36.dp, iconSize = 18.dp)
                IconBtn(Ph.pencil, onEditText, tint = white, size = 36.dp, iconSize = 18.dp)
                IconBtn(Ph.trash, { vm.deleteObject(o.id) }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
            o != null -> {
                Text(o.label, style = ExoType.label, color = Exo.BenchMuted, modifier = Modifier.padding(horizontal = 8.dp))
                IconBtn(Ph.copy, { vm.duplicateObject(o.id) }, tint = white, size = 36.dp, iconSize = 18.dp)
                IconBtn(Ph.sliders, onInspector, tint = white, size = 36.dp, iconSize = 18.dp)
                IconBtn(Ph.trash, { vm.deleteObject(o.id) }, tint = white, size = 36.dp, iconSize = 18.dp)
            }
        }
    }
}

fun fmt(v: Float): String = if (abs(v - v.roundToInt()) < 0.05f) v.roundToInt().toString() else String.format("%.1f", v)
