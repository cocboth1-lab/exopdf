package app.exopdf.books

import android.graphics.Bitmap
import android.net.Uri
import android.util.TypedValue
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.exopdf.data.Store
import app.exopdf.home.BusyPill
import app.exopdf.pdf.writeReplacing
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.SecondaryButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private class Opened(val file: File, val name: String, val title: String, val comic: ComicArchive?, val epub: Epub?) {
    val count get() = comic?.pages?.size ?: epub?.chapters?.size ?: 0
    fun close() { runCatching { comic?.close() }; runCatching { epub?.close() }; file.delete() }
}

/** Paper colours for reading an eBook. */
private enum class Paper(val label: String, val bg: Int, val fg: Int) {
    WHITE("White", 0xFFFFFFFF.toInt(), 0xFF1B1D22.toInt()),
    SEPIA("Sepia", 0xFFF5ECD9.toInt(), 0xFF3B2F1E.toInt()),
    NIGHT("Night", 0xFF000000.toInt(), 0xFFD8DAE0.toInt()),
}

/** Reads an EPUB or a comic book archive, and converts it to PDF. */
@Composable
fun BookReaderScreen(uri: Uri, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Store.get(ctx) }
    val scope = rememberCoroutineScope()
    var book by remember { mutableStateOf<Opened?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>("Opening") }
    var message by remember { mutableStateOf<String?>(null) }
    val startAt = remember { store.recents.firstOrNull { it.uri == uri.toString() }?.lastPage ?: 0 }

    LaunchedEffect(uri) {
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val name = ctx.nameOf(uri)
                val f = ctx.cacheCopy(uri)
                when (BookFormat.detect(f, name)) {
                    BookFormat.COMIC -> ComicArchive.open(f).let { Opened(f, name, name.substringBeforeLast('.'), it, null) }
                    BookFormat.EPUB -> Epub.open(f).let { Opened(f, name, it.title ?: name.substringBeforeLast('.'), null, it) }
                    else -> { f.delete(); error("This file isn't an eBook or comic ExoPdf can read") }
                }
            }
        }
        busy = null
        r.onSuccess { b ->
            book = b
            val cover = withContext(Dispatchers.IO) { runCatching { b.comic?.read(0)?.let { BookToPdf.decode(it, 240) } }.getOrNull() }
            store.touch(uri, b.title, b.count, b.file.length(), startAt.coerceIn(0, (b.count - 1).coerceAtLeast(0)), cover)
        }.onFailure { error = it.message ?: "Couldn't open this file" }
    }
    DisposableEffect(Unit) { onDispose { book?.close() } }
    BackHandler(onBack = onClose)

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { out ->
        val b = book ?: return@rememberLauncherForActivityResult
        out ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = "Converting"
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val pdf = b.comic?.let { BookToPdf.comic(it) { s -> busy = s } } ?: BookToPdf.epub(ctx, b.epub!!) { s -> busy = s }
                    ctx.writeReplacing(out, pdf)
                }
            }
            busy = null
            message = ok.fold({ "Saved as PDF" }, { "Couldn't convert: ${it.message ?: it.javaClass.simpleName}" })
        }
    }

    Box(Modifier.fillMaxSize().background(Exo.Porcelain)) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ph.arrowLeft, onClose)
                Text(book?.title ?: ctx.nameOf(uri), style = ExoType.bodyStrong, color = Exo.Ink, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
                if (book != null) SecondaryButton("To PDF", { saveAs.launch(book!!.title + ".pdf") }, icon = Ph.filePdf, bg = Exo.Paper)
            }
            val b = book
            when {
                error != null -> Text(error!!, style = ExoType.body, color = Exo.Ink2, modifier = Modifier.padding(24.dp))
                b?.comic != null -> ComicView(b.comic, startAt) { store.setLastPage(uri, it) }
                b?.epub != null -> EpubView(b.epub, startAt, store) { store.setLastPage(uri, it) }
            }
        }
        busy?.let { BusyPill(it, Modifier.align(Alignment.Center)) }
        message?.let { m ->
            LaunchedEffect(m) { kotlinx.coroutines.delay(2600); message = null }
            Text(m, style = ExoType.body, color = Color.White, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(24.dp).background(Exo.Chrome, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(horizontal = 16.dp, vertical = 10.dp))
        }
    }
}

@Composable
private fun ComicView(comic: ComicArchive, start: Int, onPage: (Int) -> Unit) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (comic.pages.size - 1).coerceAtLeast(0))) { comic.pages.size }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { zoom = 1f; pan = Offset.Zero; onPage(it) } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val maxSide = with(LocalDensity.current) { maxOf(maxWidth, maxHeight).toPx().toInt() * 2 }
            HorizontalPager(pager, userScrollEnabled = zoom == 1f, modifier = Modifier.fillMaxSize()) { i ->
                val bmp by produceState<Bitmap?>(null, i) { value = withContext(Dispatchers.IO) { runCatching { BookToPdf.decode(comic.read(i), maxSide) }.getOrNull() } }
                val current = i == pager.currentPage
                Box(
                    Modifier.fillMaxSize()
                        .pointerInput(current) {
                            detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; pan = Offset.Zero } else zoom = 2.5f })
                        }
                        .then(if (current && zoom > 1f) Modifier.pointerInput(zoom) { detectDragGestures { c, d -> c.consume(); pan += d } } else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    bmp?.let {
                        Image(it.asImageBitmap(), contentDescription = "Page ${i + 1}", contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().graphicsLayer {
                                val z = if (current) zoom else 1f
                                scaleX = z; scaleY = z
                                if (current) { translationX = pan.x; translationY = pan.y }
                            })
                    }
                }
            }
        }
        Text("${pager.currentPage + 1} / ${comic.pages.size}", style = ExoType.small, color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp)
                .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
private fun EpubView(book: Epub, start: Int, store: Store, onChapter: (Int) -> Unit) {
    val ctx = LocalContext.current
    var chapter by remember { mutableIntStateOf(start.coerceIn(0, (book.chapters.size - 1).coerceAtLeast(0))) }
    var size by remember { mutableFloatStateOf(store.bookTextSize) }
    var paper by remember { mutableStateOf(runCatching { Paper.valueOf(store.bookPaper) }.getOrDefault(Paper.WHITE)) }
    val scroll = rememberScrollState()
    LaunchedEffect(chapter) { scroll.scrollTo(0); onChapter(chapter) }
    Column(Modifier.fillMaxSize().background(Color(paper.bg))) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val density = LocalDensity.current
            val wPx = with(density) { (maxWidth - 40.dp).toPx().toInt() }
            val hPx = with(density) { (maxHeight * 0.8f).toPx().toInt() }
            val text by produceState<CharSequence?>(null, chapter, wPx) {
                value = withContext(Dispatchers.IO) { runCatching { BookToPdf.chapterText(ctx, book, book.chapters[chapter], wPx, hPx) }.getOrNull() } ?: ""
            }
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 16.dp)) {
                AndroidView(
                    factory = { c -> TextView(c).apply { setTextIsSelectable(true); setLineSpacing(0f, 1.4f) } },
                    update = { tv ->
                        tv.text = text ?: ""
                        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
                        tv.setTextColor(paper.fg)
                        tv.setLinkTextColor(0xFF3346F0.toInt())
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Row(Modifier.fillMaxWidth().background(Exo.Paper).navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconBtn(Ph.caretLeft, { chapter-- }, enabled = chapter > 0)
            Text("Chapter ${chapter + 1} of ${book.chapters.size}", style = ExoType.small, color = Exo.Ink2, modifier = Modifier.weight(1f))
            IconBtn(Ph.minus, { size = (size - 1f).coerceAtLeast(12f); store.updateBookTextSize(size) })
            IconBtn(Ph.plus, { size = (size + 1f).coerceAtMost(30f); store.updateBookTextSize(size) })
            IconBtn(if (paper == Paper.NIGHT) Ph.sun else Ph.moon, {
                paper = Paper.entries[(paper.ordinal + 1) % Paper.entries.size]; store.updateBookPaper(paper.name)
            })
            Spacer(Modifier.width(4.dp))
            IconBtn(Ph.caretRight, { chapter++ }, enabled = chapter < book.chapters.size - 1)
        }
    }
}
