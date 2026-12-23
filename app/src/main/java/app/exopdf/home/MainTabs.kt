package app.exopdf.home

import app.exopdf.books.OPEN_TYPES
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.exopdf.AppViewModel
import app.exopdf.R
import app.exopdf.Tab
import app.exopdf.data.RecentFile
import app.exopdf.data.Store
import app.exopdf.data.formatSize
import app.exopdf.ui.BoxField
import app.exopdf.ui.Exo
import app.exopdf.ui.ExoType
import app.exopdf.ui.IconBtn
import app.exopdf.ui.Ph
import app.exopdf.ui.PhIcon
import app.exopdf.ui.PrimaryButton
import app.exopdf.ui.SecondaryButton
import app.exopdf.ui.SystemBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
fun MainTabs(appVm: AppViewModel) {
    SystemBars(darkBackground = Exo.dark)
    val runner = rememberToolRunner(appVm)
    val openPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(appVm::open) }
    var showSettings by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().background(Exo.Porcelain)) {
        Box(Modifier.weight(1f).fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.TopCenter) {
          // On tablets and unfolded phones, keep lists to a readable width.
          Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
            when (appVm.tab) {
                Tab.HOME -> HomeScreen(appVm, runner, onOpen = { openPdf.launch(OPEN_TYPES) }, onSettings = { showSettings = true })
                Tab.FILES -> FilesScreen(appVm, onBrowse = { openPdf.launch(OPEN_TYPES) }, starredOnly = false)
                Tab.STARRED -> FilesScreen(appVm, onBrowse = { openPdf.launch(OPEN_TYPES) }, starredOnly = true)
                Tab.TOOLS -> ToolsScreen(runner)
            }
          }
            runner.busy?.let { BusyPill(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)) }
        }
        BottomNav(appVm.tab) { appVm.tab = it }
    }

    runner.message?.let { msg ->
        LaunchedEffect(msg) { android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show(); runner.message = null }
    }
    if (runner.askPassword) app.exopdf.editor.ProtectForm(
        initial = null, title = "Password and limits", confirm = "Make protected copy", onDone = runner::onProtection,
    )
    if (showSettings) SettingsSheet(onDismiss = { showSettings = false })
    if (runner.showMerge) MergeSheet(runner)
}

/** The merge list: files in order, reorder with the arrows, + adds more from any folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MergeSheet(runner: ToolRunner) {
    val items = runner.mergeItems
    ModalBottomSheet(
        onDismissRequest = runner::closeMerge,
        containerColor = Exo.Paper,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Merge PDFs", style = ExoType.title, color = Exo.Ink)
                    val pages = items.sumOf { it.pages ?: 0 }
                    Text(
                        if (items.size == 1) "Add the files to join after this one" else "${items.size} files, $pages pages, joined top to bottom",
                        style = ExoType.small, color = Exo.Mist,
                    )
                }
                IconBtn(Ph.x, runner::closeMerge)
            }
            Spacer(Modifier.height(14.dp))
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items.size, key = { items[it].uri.toString() + it }) { i ->
                    val it = items[i]
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Exo.Porcelain).padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${i + 1}", style = ExoType.label, color = Exo.Mist, modifier = Modifier.width(20.dp))
                        Box(
                            Modifier.size(width = 38.dp, height = 50.dp).clip(RoundedCornerShape(5.dp)).background(Exo.Paper).border(1.dp, Exo.Line, RoundedCornerShape(5.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            val t = it.thumb
                            if (t != null) Image(t.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else PhIcon(Ph.filePdf, tint = Exo.Mist, size = 20.dp)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(it.name, style = ExoType.bodyStrong, color = Exo.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val parts = listOfNotNull(
                                it.pages?.let { p -> if (p == 1) "1 page" else "$p pages" } ?: "Locked or unreadable preview",
                                it.size.takeIf { s -> s > 0 }?.let { s -> formatSize(s) },
                            )
                            Text(parts.joinToString(", "), style = ExoType.small, color = Exo.Mist)
                        }
                        IconBtn(Ph.caretDown, { runner.moveMergeItem(i, i - 1) }, Modifier.rotate(180f), enabled = i > 0, size = 34.dp, iconSize = 18.dp)
                        IconBtn(Ph.caretDown, { runner.moveMergeItem(i, i + 1) }, enabled = i < items.lastIndex, size = 34.dp, iconSize = 18.dp)
                        IconBtn(Ph.x, { items.removeAt(i) }, tint = Exo.Mist, size = 34.dp, iconSize = 18.dp)
                    }
                }
                item {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .border(1.5.dp, Exo.CobaltSoft, RoundedCornerShape(14.dp))
                            .clickable(onClick = runner::addMoreToMerge)
                            .padding(vertical = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        PhIcon(Ph.plus, tint = Exo.Cobalt, size = 20.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Add PDF from any folder", style = ExoType.bodyStrong, color = Exo.Cobalt)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                if (items.size < 2) "Add a file to merge" else "Merge ${items.size} files",
                runner::runMerge, Modifier.fillMaxWidth(), icon = Ph.stack, enabled = items.size >= 2,
            )
        }
    }
}

/** Match phone / Light / Dark, as three equal segments with icons. */
@Composable
private fun AppearancePicker(value: String, onPick: (String) -> Unit) {
    val options = listOf(Triple("system", "Match device", Ph.deviceMobile), Triple("light", "Light", Ph.sun), Triple("dark", "Dark", Ph.moon))
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Exo.Porcelain).padding(3.dp)) {
        options.forEach { (key, label, icon) ->
            val on = value == key
            Column(
                Modifier.weight(1f)
                    .then(if (on) Modifier.shadow(2.dp, RoundedCornerShape(9.dp)) else Modifier)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) Exo.Raise else Color.Transparent)
                    .clickable { onPick(key) }
                    .padding(vertical = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PhIcon(icon, tint = if (on) Exo.Cobalt else Exo.Ink2, size = 19.dp)
                Spacer(Modifier.height(4.dp))
                Text(label, style = ExoType.label, color = if (on) Exo.Ink else Exo.Ink2)
            }
        }
    }
}

@Composable
fun BusyPill(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .shadow(8.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(Exo.Chrome)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(text, style = ExoType.bodyStrong, color = Color.White)
    }
}

@Composable
private fun BottomNav(tab: Tab, onTab: (Tab) -> Unit) {
    Column(Modifier.background(Exo.Paper)) {
        HorizontalDivider(color = Exo.Line)
        Row(Modifier.fillMaxWidth().height(64.dp)) {
            NavItem("Home", Ph.home, Ph.homeFill, tab == Tab.HOME) { onTab(Tab.HOME) }
            NavItem("Files", Ph.folder, Ph.folderFill, tab == Tab.FILES) { onTab(Tab.FILES) }
            NavItem("Tools", Ph.wrench, Ph.wrenchFill, tab == Tab.TOOLS) { onTab(Tab.TOOLS) }
            NavItem("Starred", Ph.star, Ph.starFill, tab == Tab.STARRED) { onTab(Tab.STARRED) }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(label: String, @DrawableRes icon: Int, @DrawableRes on: Int, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.weight(1f).fillMaxSize().clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PhIcon(if (selected) on else icon, tint = if (selected) Exo.Cobalt else Exo.Mist, size = 23.dp)
        Spacer(Modifier.height(3.dp))
        Text(label, style = ExoType.small.copy(fontSize = ExoType.tiny.fontSize), color = if (selected) Exo.Ink else Exo.Mist)
    }
}

// ---------------------------------------------------------------------------- Home

@Composable
private fun HomeScreen(appVm: AppViewModel, runner: ToolRunner, onOpen: () -> Unit, onSettings: () -> Unit) {
    val store = Store.get(LocalContext.current)
    val recents = store.recents
    val last = recents.firstOrNull()
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = if (query.isBlank()) recents.drop(if (last != null) 1 else 0) else recents.filter { it.name.contains(query, true) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Image(painterResource(R.drawable.exo_logo), null, Modifier.size(32.dp))
                Spacer(Modifier.width(10.dp))
                Text("ExoPdf", style = ExoType.brand, color = Exo.Ink, modifier = Modifier.weight(1f))
                IconBtn(Ph.gear, onSettings)
            }
        }
        item {
            Row(
                Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp)).background(Exo.Paper).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhIcon(Ph.search, tint = Exo.Ink2, size = 19.dp)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text("Search recent files", style = ExoType.body, color = Exo.Mist)
                    androidx.compose.foundation.text.BasicTextField(
                        query, { query = it }, singleLine = true,
                        textStyle = ExoType.body.copy(color = Exo.Ink),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Exo.Cobalt),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) IconBtn(Ph.x, { query = "" }, size = 32.dp, iconSize = 16.dp)
            }
        }
        if (last != null && query.isBlank()) item { ResumeCard(last, store) { appVm.open(Uri.parse(last.uri)) } }
        if (query.isBlank()) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                QuickAction("Open", Ph.folderOpen, dark = true, onClick = onOpen)
                QuickAction("Images", Ph.images) { runner.start(FileTool.IMAGES) }
                QuickAction("New", Ph.filePlus) { appVm.newBlank() }
                QuickAction("Merge", Ph.stack) { runner.start(FileTool.MERGE) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 6.dp, top = if (query.isBlank()) 0.dp else 18.dp), verticalAlignment = Alignment.Bottom) {
                Text(if (query.isBlank()) "Recent" else "Results", style = ExoType.section, color = Exo.Ink, modifier = Modifier.weight(1f))
                if (query.isBlank() && recents.size > 4) Text("See all", style = ExoType.bodyStrong.copy(fontSize = ExoType.small.fontSize), color = Exo.Cobalt,
                    modifier = Modifier.clickable { appVm.tab = Tab.FILES })
            }
        }
        if (recents.isEmpty()) item {
            EmptyHint("Open a PDF to start. Files you open show up here, and they stay on this device.", "Open a PDF", onOpen)
        } else if (filtered.isEmpty()) item {
            Text(if (query.isBlank()) "Nothing else yet." else "No recent file matches \"$query\".", style = ExoType.body, color = Exo.Mist,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
        }
        items(filtered.take(if (query.isBlank()) 6 else 60), key = { it.uri }) { r -> FileRow(r, store) { appVm.open(Uri.parse(r.uri)) } }
    }
}

@Composable
private fun EmptyHint(text: String, action: String, onAction: () -> Unit) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Exo.Paper).padding(18.dp)) {
        Text(text, style = ExoType.body, color = Exo.Ink2)
        Spacer(Modifier.height(14.dp))
        PrimaryButton(action, onAction, icon = Ph.folderOpen)
    }
}

@Composable
private fun rememberThumb(r: RecentFile, store: Store): ImageBitmap? {
    val v by produceState<ImageBitmap?>(null, r.uri, r.opened) {
        value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(store.thumbFile(r).path)?.asImageBitmap() }.getOrNull() }
    }
    return v
}

/** The last file, as one quiet row: it shouldn't compete with the actions below it. */
@Composable
private fun ResumeCard(r: RecentFile, store: Store, onClick: () -> Unit) {
    val thumb = rememberThumb(r, store)
    Row(
        Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp).height(40.dp).clip(RoundedCornerShape(3.dp)).background(Exo.Paper).border(1.dp, Exo.Line, RoundedCornerShape(3.dp))) {
            if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.name.removeSuffix(".pdf"), style = ExoType.bodyStrong, color = Exo.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Page ${r.lastPage + 1} of ${r.pages}", style = ExoType.small.copy(fontSize = ExoType.label.fontSize), color = Exo.Mist)
        }
        Text("Continue", style = ExoType.small, color = Exo.Ink2)
        Spacer(Modifier.width(4.dp))
        PhIcon(Ph.arrowRight, tint = Exo.Ink2, size = 14.dp)
    }
}

@Composable
private fun QuickAction(label: String, @DrawableRes icon: Int, dark: Boolean = false, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(4.dp)) {
        Box(
            Modifier.size(58.dp).clip(RoundedCornerShape(19.dp)).background(if (dark) Exo.Ink else Exo.Paper),
            contentAlignment = Alignment.Center,
        ) { PhIcon(icon, tint = if (dark) Exo.OnInk else Exo.Ink, size = 24.dp) }
        Spacer(Modifier.height(7.dp))
        Text(label, style = ExoType.small, color = Exo.Ink2)
    }
}

@Composable
private fun FileRow(r: RecentFile, store: Store, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val thumb = rememberThumb(r, store)
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(36.dp).height(48.dp).clip(RoundedCornerShape(3.dp)).background(Exo.Paper).border(1.dp, Exo.Line, RoundedCornerShape(3.dp))) {
            if (thumb != null) Image(thumb, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(r.name, style = ExoType.bodyStrong, color = Exo.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(r.opened))
            Text("${r.pages} pages, ${formatSize(r.size)}, $date", style = ExoType.small.copy(fontSize = ExoType.label.fontSize), color = Exo.Mist)
        }
        if (r.starred) PhIcon(Ph.starFill, tint = Exo.Marker, size = 16.dp)
        Box {
            IconBtn(Ph.dotsV, { menu = true }, tint = Exo.Mist)
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(if (r.starred) "Remove star" else "Star") }, { store.toggleStar(r); menu = false })
                DropdownMenuItem({ Text("Share") }, {
                    menu = false
                    runCatching {
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, Uri.parse(r.uri)); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }, "Share PDF"))
                    }
                })
                DropdownMenuItem({ Text("Remove from list") }, { store.remove(r); menu = false })
            }
        }
    }
}

// ---------------------------------------------------------------------------- Files / Starred

@Composable
private fun FilesScreen(appVm: AppViewModel, onBrowse: () -> Unit, starredOnly: Boolean) {
    val store = Store.get(LocalContext.current)
    val list = store.recents.filter { !starredOnly || it.starred }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (starredOnly) "Starred" else "Files", style = ExoType.display, color = Exo.Ink, modifier = Modifier.weight(1f))
                if (!starredOnly) SecondaryButton("Browse", onBrowse, icon = Ph.folderOpen, bg = Exo.Paper)
            }
        }
        if (list.isEmpty()) item {
            Text(
                if (starredOnly) "Star a file from its menu to keep it here." else "No files yet. Tap Browse to open a PDF from this device or a cloud drive.",
                style = ExoType.body, color = Exo.Ink2, modifier = Modifier.padding(20.dp),
            )
        }
        items(list, key = { it.uri }) { r -> FileRow(r, store) { appVm.open(Uri.parse(r.uri)) } }
    }
}

// ---------------------------------------------------------------------------- Tools

private data class ToolItem(val label: String, @DrawableRes val icon: Int, val tool: FileTool?, val dark: Boolean = false)

@Composable
private fun ToolsScreen(runner: ToolRunner) {
    val groups = listOf(
        "Convert" to listOf(
            ToolItem("PDF to Word", Ph.fileDoc, FileTool.TO_WORD),
            ToolItem("PDF to Excel", Ph.fileXls, FileTool.TO_EXCEL),
            ToolItem("Images to PDF", Ph.images, FileTool.IMAGES),
            ToolItem("eBook or comic to PDF", Ph.bookOpenText, FileTool.BOOK_TO_PDF),
            ToolItem("PDF to images", Ph.image, FileTool.TO_IMAGES),
            ToolItem("Merge", Ph.stack, FileTool.MERGE),
            ToolItem("Compress", Ph.arrowsIn, FileTool.COMPRESS),
        ),
        "Edit" to listOf(
            ToolItem("Find and replace", Ph.search, FileTool.FIND),
            ToolItem("Links", Ph.link, FileTool.LINKS),
            ToolItem("Crop", Ph.crop, FileTool.CROP),
            ToolItem("Resize", Ph.resize, FileTool.RESIZE),
            ToolItem("Header and footer", Ph.rows, FileTool.HEADER),
            ToolItem("Bates numbers", Ph.hash, FileTool.BATES),
            ToolItem("Watermark", Ph.drop, FileTool.WATERMARK),
            ToolItem("Background", Ph.bucket, FileTool.BACKGROUND),
        ),
        "Review" to listOf(
            ToolItem("Stamps", Ph.stamp, FileTool.STAMPS),
            ToolItem("Comments", Ph.chatCircleText, FileTool.COMMENTS),
            ToolItem("Bookmarks", Ph.bookmarksSimple, FileTool.BOOKMARKS),
            ToolItem("Read scanned text", Ph.scan, FileTool.OCR),
        ),
        "Forms" to listOf(
            ToolItem("Fill form", Ph.textbox, FileTool.FIELDS),
            ToolItem("Create a form", Ph.radioButton, FileTool.FORMS),
            ToolItem("Flatten forms", Ph.stackSimple, FileTool.FLATTEN),
        ),
        "Protect" to listOf(
            ToolItem("Redact", Ph.rectangleFill, FileTool.REDACT, dark = true),
            ToolItem("Password and limits", Ph.lockKey, FileTool.PROTECT),
            ToolItem("Strip metadata", Ph.fingerprint, FileTool.STRIP),
        ),
        "Inspect and fix" to listOf(
            ToolItem("Properties", Ph.info, FileTool.PROPERTIES),
            ToolItem("Edit source", Ph.code, FileTool.SOURCE),
            ToolItem("Repair", Ph.firstAid, FileTool.REPAIR),
        ),
    )
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        // Four across on a phone, more on wider screens.
        val cols = (maxWidth / 92.dp).toInt().coerceIn(4, 8)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Text("Tools", style = ExoType.display, color = Exo.Ink, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            groups.forEach { (title, items) ->
                Row(Modifier.padding(top = 20.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = ExoType.label.copy(fontSize = ExoType.small.fontSize), color = Exo.Ink2)
                    Spacer(Modifier.width(8.dp))
                    HorizontalDivider(Modifier.weight(1f), color = Exo.Line)
                }
                items.chunked(cols).forEach { row ->
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        row.forEach { t ->
                            Column(
                                Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                                    .clickable(enabled = t.tool != null) { t.tool?.let(runner::start) }
                                    .padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(
                                    Modifier.size(52.dp).clip(RoundedCornerShape(17.dp)).background(if (t.dark) Exo.Ink else Exo.Paper),
                                    contentAlignment = Alignment.Center,
                                ) { PhIcon(t.icon, tint = if (t.dark) Exo.OnInk else Exo.Ink, size = 23.dp) }
                                Spacer(Modifier.height(6.dp))
                                Text(t.label, style = ExoType.small.copy(fontSize = ExoType.label.fontSize), color = Exo.Ink2,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
                            }
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Row(
                Modifier.padding(top = 24.dp, bottom = 24.dp).fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Exo.Chrome).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhIcon(Ph.offline, tint = Color(0xFF9FB0FF), size = 22.dp)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Everything runs on this device", style = ExoType.bodyStrong, color = Color.White)
                    Text("No uploads, no account, works offline.", style = ExoType.small, color = Color(0xFFAEB6CC))
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------- dialogs & settings

@Composable
fun PasswordDialog(title: String, body: String, confirm: String, onDone: (String?) -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        containerColor = Exo.Paper,
        title = { Text(title, style = ExoType.title) },
        text = {
            Column {
                Text(body, style = ExoType.body, color = Exo.Ink2)
                Spacer(Modifier.height(14.dp))
                BoxField(pw, { pw = it }, Modifier.fillMaxWidth(), label = "Password")
            }
        },
        confirmButton = { TextButton({ onDone(pw) }, enabled = pw.isNotEmpty()) { Text(confirm, color = Exo.Cobalt) } },
        dismissButton = { TextButton({ onDone(null) }) { Text("Cancel", color = Exo.Ink2) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val store = Store.get(ctx)
    var notices by remember { mutableStateOf(false) }
    if (notices) NoticesDialog { notices = false }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Exo.Paper) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Text("Settings", style = ExoType.title, color = Exo.Ink)
            Spacer(Modifier.height(16.dp))
            Text("Appearance", style = ExoType.bodyStrong, color = Exo.Ink)
            Text("Documents always show on white paper.", style = ExoType.small, color = Exo.Mist)
            Spacer(Modifier.height(10.dp))
            AppearancePicker(store.appearance, store::updateAppearance)
            if (Exo.dark) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("True black", style = ExoType.bodyStrong, color = Exo.Ink)
                        Text("Black backgrounds for AMOLED screens. Pages stay on their paper.", style = ExoType.small, color = Exo.Mist)
                    }
                    Switch(store.amoled, store::updateAmoled, colors = SwitchDefaults.colors(checkedTrackColor = Exo.Cobalt))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Exo.Line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Draw with a stylus only", style = ExoType.bodyStrong, color = Exo.Ink)
                    Text("Your finger scrolls and zooms while a drawing tool is active.", style = ExoType.small, color = Exo.Mist)
                }
                Switch(store.penOnly, store::updatePenOnly, colors = SwitchDefaults.colors(checkedTrackColor = Exo.Cobalt))
            }
            HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Exo.Line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Read scanned pages automatically", style = ExoType.bodyStrong, color = Exo.Ink)
                    Text("Text on photos and scans becomes selectable and editable. Runs on this device, nothing is uploaded.", style = ExoType.small, color = Exo.Mist)
                }
                Switch(store.autoOcr, store::updateAutoOcr, colors = SwitchDefaults.colors(checkedTrackColor = Exo.Cobalt))
            }
            HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Exo.Line)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Saved signature", style = ExoType.bodyStrong, color = Exo.Ink, modifier = Modifier.weight(1f))
                SecondaryButton(if (store.signature != null) "Delete" else "None saved", { store.saveSignature(null) }, enabled = store.signature != null)
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Recent files list", style = ExoType.bodyStrong, color = Exo.Ink, modifier = Modifier.weight(1f))
                SecondaryButton("Clear", { store.clearRecents() }, enabled = store.recents.isNotEmpty())
            }
            HorizontalDivider(Modifier.padding(vertical = 14.dp), color = Exo.Line)
            Text("ExoPdf v${app.exopdf.BuildConfig.VERSION_NAME} public beta", style = ExoType.bodyStrong, color = Exo.Ink)
            Text("Developed by Shanif", style = ExoType.small, color = Exo.Ink2)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                listOf("Privacy policy" to "https://github.com/cocboth1-lab/exopdf/blob/main/PRIVACY.md",
                    "Source and help" to "https://github.com/cocboth1-lab/exopdf").forEach { (label, url) ->
                    Text(label, style = ExoType.bodyStrong.copy(fontSize = ExoType.small.fontSize), color = Exo.Cobalt,
                        modifier = Modifier.clickable {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }.padding(vertical = 4.dp))
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Built with PdfBox-Android, Jetpack Compose, Kotlin (Apache 2.0) and Google ML Kit. Icons by Phosphor (MIT). Interface type Schibsted Grotesk (SIL Open Font License).",
                style = ExoType.small, color = Exo.Mist,
            )
            Text("Open-source licences", style = ExoType.bodyStrong.copy(fontSize = ExoType.small.fontSize), color = Exo.Cobalt,
                modifier = Modifier.clickable { notices = true }.padding(vertical = 4.dp))
        }
    }
}

@Composable
private fun NoticesDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val text = remember { runCatching { ctx.assets.open("open_source_notices.txt").bufferedReader().use { it.readText() } }.getOrDefault("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Exo.Paper,
        title = { Text("Open-source licences", style = ExoType.title) },
        text = {
            Text(text, style = ExoType.small, color = Exo.Ink2, modifier = Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = { TextButton(onDismiss) { Text("Close", color = Exo.Cobalt) } },
    )
}

fun shareFile(ctx: android.content.Context, file: java.io.File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }, "Share PDF"))
}
