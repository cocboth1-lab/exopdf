package app.exopdf.editor

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PhIcon
import app.exopdf.ui.PrimaryButton
import app.exopdf.ui.SecondaryButton
import kotlin.math.roundToInt

@Composable
fun PagesView(vm: EditorViewModel, onExtract: (Set<Int>) -> Unit, onInsertFile: (Int) -> Unit, onMore: (String, Set<Int>) -> Unit = { _, _ -> }) {
    var more by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<Int>()) }
    val gridState = rememberLazyGridState()
    var dragIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dropIndex by remember { mutableStateOf<Int?>(null) }
    // Selection refers to page positions; clear it when the document changes shape.
    val count = vm.pageCount
    if (selected.any { it >= count }) selected = selected.filter { it < count }.toSet()

    fun itemAt(p: Offset): Int? = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
        p.x >= it.offset.x && p.x <= it.offset.x + it.size.width && p.y >= it.offset.y && p.y <= it.offset.y + it.size.height
    }?.index

    Column(Modifier.fillMaxSize().background(Exo.Porcelain)) {
        Row(Modifier.padding(start = 18.dp, end = 10.dp, top = 12.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Pages", style = ExoType.title.copy(fontSize = ExoType.title.fontSize * 1.06f), color = Exo.Ink)
                Text(if (selected.isEmpty()) "$count pages. Long-press and drag to reorder." else "${selected.size} of $count selected",
                    style = ExoType.small, color = Exo.Mist)
            }
            IconBtn(if (selected.size == count) Ph.deselect else Ph.checks, {
                selected = if (selected.size == count) emptySet() else (0 until count).toSet()
            })
            Box {
                IconBtn(Ph.dots, { more = true })
                androidx.compose.material3.DropdownMenu(more, { more = false }) {
                    @Composable fun Item(label: String, icon: Int, what: String) = androidx.compose.material3.DropdownMenuItem(
                        { Text(label) }, { more = false; onMore(what, selected); if (what in setOf("swap", "reverse")) selected = emptySet() },
                        leadingIcon = { PhIcon(icon, size = 18.dp) })
                    Item("Replace with another file's pages", Ph.files, "replace")
                    Item("Swap two pages", Ph.swap, "swap")
                    Item(if (selected.size >= 2) "Reverse picked pages" else "Reverse all pages", Ph.arrowsDownUp, "reverse")
                    Item("Interleave with another file", Ph.shuffle, "interleave")
                    Item("Resize", Ph.resize, "resize")
                    Item("Crop", Ph.crop, "crop")
                    Item(if (selected.isEmpty()) "Show whole pages" else "Show whole pages (picked)", Ph.cornersOut, "uncrop")
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp).padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PageAction("Rotate", Ph.rotate, selected.isNotEmpty(), Modifier.weight(1f)) { vm.rotatePages(selected) }
            PageAction("Duplicate", Ph.copy, selected.isNotEmpty(), Modifier.weight(1f)) { vm.duplicatePages(selected); selected = emptySet() }
            PageAction("Extract", Ph.export, selected.isNotEmpty(), Modifier.weight(1f)) { onExtract(selected) }
            PageAction("Delete", Ph.trash, selected.isNotEmpty() && selected.size < count, Modifier.weight(1f), danger = true) {
                vm.deletePages(selected); selected = emptySet()
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 104.dp),
            state = gridState,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.weight(1f).fillMaxWidth().pointerInput(count) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { p -> dragIndex = itemAt(p); dragOffset = Offset.Zero; dropIndex = dragIndex },
                    onDrag = { change, amount ->
                        change.consume()
                        dragOffset += amount
                        val di = dragIndex ?: return@detectDragGesturesAfterLongPress
                        val info = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == di } ?: return@detectDragGesturesAfterLongPress
                        val center = Offset(info.offset.x + info.size.width / 2f, info.offset.y + info.size.height / 2f) + dragOffset
                        itemAt(center)?.let { dropIndex = it }
                    },
                    onDragEnd = {
                        val from = dragIndex; val to = dropIndex
                        if (from != null && to != null && from != to) { vm.movePage(from, to); selected = emptySet() }
                        dragIndex = null; dropIndex = null; dragOffset = Offset.Zero
                    },
                    onDragCancel = { dragIndex = null; dropIndex = null; dragOffset = Offset.Zero },
                )
            },
        ) {
            itemsIndexed(vm.pageIds, key = { _, id -> id }) { i, _ ->
                val dragging = dragIndex == i
                val on = i in selected
                Box(
                    Modifier
                        .zIndex(if (dragging) 2f else 0f)
                        .then(if (dragging) Modifier.offset { IntOffset(dragOffset.x.roundToInt(), dragOffset.y.roundToInt()) }.graphicsLayer { rotationZ = 4f } else Modifier),
                ) {
                    Column(
                        Modifier.clickable { selected = if (on) selected - i else selected + i },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val thumb by produceState<ImageBitmap?>(null, vm.version, i) { value = vm.thumbnail(i)?.asImageBitmap() }
                        val g = vm.geometry(i)
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(g.displayW / g.displayH)
                                .shadow(if (dragging) 14.dp else 3.dp, RoundedCornerShape(3.dp))
                                .clip(RoundedCornerShape(3.dp)).background(Color.White)
                                .then(if (on || dragging) Modifier.border(2.5.dp, Exo.Cobalt, RoundedCornerShape(3.dp)) else Modifier.border(1.dp, Exo.Line, RoundedCornerShape(3.dp))),
                        ) {
                            thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        }
                        Text("${i + 1}", style = ExoType.label, color = if (on) Exo.Cobalt else Exo.Ink2, modifier = Modifier.padding(top = 6.dp))
                    }
                    Box(
                        Modifier.align(Alignment.TopEnd).offset(6.dp, (-6).dp).size(22.dp).clip(CircleShape)
                            .background(if (on) Exo.Cobalt else Exo.Paper).border(if (on) 0.dp else 1.5.dp, Color(0xFFB7BFCF), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { if (on) PhIcon(Ph.check, tint = Color.White, size = 13.dp) }
                    if (dropIndex == i && dragIndex != null && dragIndex != i) {
                        Box(Modifier.align(if ((dragIndex ?: 0) > i) Alignment.CenterStart else Alignment.CenterEnd)
                            .offset(x = if ((dragIndex ?: 0) > i) (-9).dp else 9.dp).width(3.dp).fillMaxHeight(0.8f).clip(RoundedCornerShape(2.dp)).background(Exo.Cobalt))
                    }
                }
            }
        }
        HorizontalDivider(color = Exo.Line)
        Row(Modifier.background(Exo.Paper).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val after = selected.maxOrNull() ?: (count - 1)
            SecondaryButton("Blank", { vm.insertBlank(after) }, Modifier.weight(1f), icon = Ph.filePlus)
            SecondaryButton("From file", { onInsertFile(after) }, Modifier.weight(1f), icon = Ph.files)
            PrimaryButton("Done", {
                selected.minOrNull()?.let { vm.goTo(it) }
                vm.switchMode(Mode.EDIT)
            }, Modifier.weight(1f), icon = Ph.check)
        }
    }
}

@Composable
private fun PageAction(label: String, @DrawableRes icon: Int, enabled: Boolean, modifier: Modifier, danger: Boolean = false, onClick: () -> Unit) {
    val color = if (danger) Exo.Signal else Exo.Ink
    Column(
        modifier.height(54.dp).clip(RoundedCornerShape(13.dp)).background(Exo.Paper).clickable(enabled = enabled, onClick = onClick)
            .graphicsLayer { alpha = if (enabled) 1f else 0.4f },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PhIcon(icon, tint = color, size = 19.dp)
        Spacer(Modifier.height(3.dp))
        Text(label, style = ExoType.tiny, color = if (danger) Exo.Signal else Exo.Ink2)
    }
}
