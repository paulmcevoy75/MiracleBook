@file:OptIn(ExperimentalLayoutApi::class)

package com.miraclebook

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot

val PAD_ACTIONS = listOf(
    "Next song", "Prev song", "Metronome", "Annotate", "Two pages", "Half page", "Audio", "Tuner", "Piano",
    "Jumps", "First page", "Last page", "Reset zoom",
)

private class EditState {
    var on by mutableStateOf(false)
    var tool by mutableStateOf("pen")
    var color by mutableStateOf(ANN_COLORS[0])
    var symbol by mutableStateOf("mf")
}

@Composable
fun ViewerScreen(lib: Library, platform: Platform, songs: List<Song>, startIndex: Int, back: () -> Unit) {
    val queue = remember { songs.toMutableStateList() }
    var idx by remember { mutableStateOf(startIndex.coerceIn(0, queue.lastIndex)) }
    val song = lib.song(queue[idx].id) ?: queue[idx]
    val book = lib.book(song.bookId)
    if (book == null) { LaunchedEffect(Unit) { back() }; return }
    val n = book.virtualPages
    val lo = if (song.end >= 0) song.page else 0
    val hi = if (song.end >= 0) song.end.coerceAtMost(n - 1) else n - 1

    var page by remember(idx) { mutableStateOf(song.page.coerceIn(0, n - 1)) }
    var half by remember(idx) { mutableStateOf(song.page.coerceIn(0, n - 1) * 2) }
    var twoPage by remember { mutableStateOf(false) }
    var halfMode by remember { mutableStateOf(false) }
    var bars by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf("") }
    var metroOn by remember { mutableStateOf(false) }
    var showPads by remember { mutableStateOf(false) }
    var showJumps by remember { mutableStateOf(false) }
    var showParts by remember { mutableStateOf(false) }
    var zoom by remember(idx) { mutableStateOf(1f) }
    var pan by remember(idx) { mutableStateOf(Offset.Zero) }
    val edit = remember { EditState() }
    val focus = remember { FocusRequester() }
    val step = if (twoPage) 2 else 1
    val folder = lib.folderOf(song.id)

    fun nextSong() { if (idx < queue.lastIndex) idx++ }
    fun prevSong() { if (idx > 0) idx-- }
    fun nextPage() {
        if (halfMode) { if (half + 1 <= hi * 2) half++ else nextSong(); return }
        song.jumps[page]?.let { if (it in 0 until n) { page = it; return } }
        if (page + step <= hi) page += step else nextSong()
    }
    fun prevPage() {
        if (halfMode) { if (half - 1 >= lo * 2) half-- else prevSong(); return }
        if (page - step >= lo) page -= step else prevSong()
    }
    fun firstPage() { page = lo; half = lo * 2 }
    fun lastPage() { page = hi; half = hi * 2 }
    fun runAction(a: String) {
        when (a) {
            "Next song" -> nextSong()
            "Prev song" -> prevSong()
            "Metronome" -> panel = if (panel == "metro") "" else "metro"
            "Annotate" -> { edit.on = !edit.on; if (edit.on) { halfMode = false } }
            "Two pages" -> { twoPage = !twoPage; halfMode = false }
            "Half page" -> { halfMode = !halfMode; if (halfMode) { twoPage = false; half = page * 2; edit.on = false } else page = half / 2 }
            "Audio" -> panel = if (panel == "audio") "" else "audio"
            "Tuner" -> panel = if (panel == "tuner") "" else "tuner"
            "Piano" -> panel = if (panel == "piano") "" else "piano"
            "Jumps" -> showJumps = true
            "First page" -> firstPage()
            "Last page" -> lastPage()
            "Reset zoom" -> { zoom = 1f; pan = Offset.Zero }
        }
    }

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val curPage = if (halfMode) half / 2 else page

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .focusRequester(focus).focusTarget()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.PageDown, Key.DirectionRight, Key.DirectionDown, Key.Spacebar, Key.VolumeDown -> { nextPage(); true }
                    Key.PageUp, Key.DirectionLeft, Key.DirectionUp, Key.VolumeUp -> { prevPage(); true }
                    Key.Escape -> { back(); true }
                    else -> false
                }
            },
    ) {
        if (bars) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text("< Back") }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(song.title, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                    Text("${book.name} · page ${curPage + 1}/${n}" + if (queue.size > 1) " · song ${idx + 1}/${queue.size}" else "", maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
                if (folder != null && folder.songIds.size > 1) TextButton(onClick = { showParts = true }) { Text("Parts") }
                TextButton(enabled = idx > 0, onClick = ::prevSong) { Text("Prev song") }
                TextButton(enabled = idx < queue.lastIndex, onClick = ::nextSong) { Text("Next song") }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(twoPage, { runAction("Two pages") }, label = { Text("2 pages") })
                FilterChip(halfMode, { runAction("Half page") }, label = { Text("Half-page turn") })
                FilterChip(edit.on, { runAction("Annotate") }, label = { Text("Annotate") })
                FilterChip(panel == "metro", { runAction("Metronome") }, label = { Text("Metronome") })
                FilterChip(panel == "audio", { runAction("Audio") }, label = { Text("Audio") })
                FilterChip(panel == "tuner", { runAction("Tuner") }, label = { Text("Tuner") })
                FilterChip(panel == "piano", { runAction("Piano") }, label = { Text("Piano") })
                FilterChip(false, { showJumps = true }, label = { Text("Jumps (D.S./Coda)") })
                FilterChip(false, { showPads = true }, label = { Text("Pads") })
            }
        }
        if (edit.on) AnnotationToolbar(lib, book, curPage, edit)
        when (panel) {
            "metro" -> MetronomePanel(lib, platform, song, metroOn) { metroOn = it }
            "audio" -> AudioPanel(lib, platform, song) { panel = "" }
            "tuner" -> TunerPanel(lib, platform) { panel = "" }
            "piano" -> PianoPanel(lib, platform) { panel = "" }
        }
        if (panel != "metro" && metroOn) { LaunchedEffect(Unit) { metroOn = false } }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Color(0xFFEEEEEE))) {
            val density = LocalDensity.current
            val perPageDp = if (twoPage) maxWidth / 2 else maxWidth
            val widthPx = (with(density) { perPageDp.roundToPx() } * 3 / 2).coerceAtLeast(200)
            val ann = lib.annotations(book.id)
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(curPage, idx, twoPage, halfMode, edit.on) {
                        if (!edit.on) detectTapGestures { pos ->
                            val w = size.width
                            when {
                                pos.x < w * 0.3f -> prevPage()
                                pos.x > w * 0.7f -> nextPage()
                                else -> bars = !bars
                            }
                        }
                    }
                    .pointerInput(edit.on, halfMode) {
                        if (!edit.on && !halfMode) detectTransformGestures { _, p, z, _ ->
                            zoom = (zoom * z).coerceIn(1f, 4f)
                            pan = if (zoom <= 1.01f) Offset.Zero else pan + p
                        }
                    }
                    .pointerInput(curPage, idx, twoPage, halfMode) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var maxN = 1
                            var start: Offset? = null; var last = Offset.Zero
                            var startSpread = 0f; var lastSpread = 0f
                            do {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                val pr = ev.changes.filter { it.pressed }
                                if (pr.size > maxN) maxN = pr.size
                                if (pr.size >= 2) {
                                    val c = Offset(pr.map { it.position.x }.average().toFloat(), pr.map { it.position.y }.average().toFloat())
                                    val sp = hypot(pr[0].position.x - pr[1].position.x, pr[0].position.y - pr[1].position.y)
                                    if (start == null) { start = c; startSpread = sp }
                                    last = c; lastSpread = sp
                                }
                            } while (ev.changes.any { it.pressed })
                            if (maxN >= 3) showPads = true
                            else if (maxN == 2 && start != null && zoom <= 1.05f) {
                                val dx = last.x - start.x; val dy = last.y - start.y
                                if (abs(dx) > size.width * 0.25f && abs(dy) < abs(dx) && abs(lastSpread - startSpread) < size.width * 0.08f) {
                                    if (dx > 0) firstPage() else lastPage()
                                }
                            }
                        }
                    },
            ) {
                Box(
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y
                    },
                ) {
                    if (halfMode) {
                        Column(Modifier.fillMaxSize()) {
                            val h1 = half; val h2 = half + 1
                            Box(Modifier.weight(1f).fillMaxWidth()) { PageView(lib, platform, book, h1 / 2, if (h1 % 2 == 0) 1 else 2, widthPx, null, edit, false) }
                            Box(Modifier.weight(1f).fillMaxWidth()) { if (h2 / 2 <= hi) PageView(lib, platform, book, h2 / 2, if (h2 % 2 == 0) 1 else 2, widthPx, null, edit, false) }
                        }
                    } else {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f).fillMaxHeight()) { PageView(lib, platform, book, page, 0, widthPx, ann, edit, edit.on) }
                            if (twoPage && page + 1 <= hi) Box(Modifier.weight(1f).fillMaxHeight()) { PageView(lib, platform, book, page + 1, 0, widthPx, ann, edit, edit.on) }
                        }
                    }
                }
            }
        }
    }

    if (showParts && folder != null) AlertDialog(
        onDismissRequest = { showParts = false },
        title = { Text(folder.name) },
        text = {
            Column {
                folder.songIds.mapNotNull { lib.song(it) }.forEach { s ->
                    TextButton(onClick = { queue[idx] = s; showParts = false }) {
                        Text(s.title + if (s.id == folder.preferred) "  (preferred)" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showParts = false }) { Text("Close") } },
    )
    if (showPads) PadsDialog(lib, { showPads = false }) { runAction(it); showPads = false }
    if (showJumps) JumpsDialog(lib, song, curPage) { showJumps = false }
}

@Composable
private fun PadsDialog(lib: Library, close: () -> Unit, run: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Shortcuts") },
        text = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                lib.settings.pads.forEach { a ->
                    Button(onClick = { run(a) }, modifier = Modifier.size(width = 130.dp, height = 70.dp)) { Text(a) }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

@Composable
private fun JumpsDialog(lib: Library, song: Song, curPage: Int, close: () -> Unit) {
    var from by remember { mutableStateOf((curPage + 1).toString()) }
    var to by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Page jumps (D.S., D.C., coda, repeats)") },
        text = {
            Column {
                Text("When you turn forward from the first page, the score goes to the second page instead.")
                song.jumps.entries.sortedBy { it.key }.forEach { (f, t) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Page ${f + 1}  ->  page ${t + 1}", Modifier.weight(1f))
                        TextButton(onClick = { lib.updateSong(song.id) { s -> s.copy(jumps = s.jumps - f) } }) { Text("Remove") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(from, { from = it }, label = { Text("From page") }, singleLine = true, modifier = Modifier.width(110.dp))
                    OutlinedTextField(to, { to = it }, label = { Text("Go to page") }, singleLine = true, modifier = Modifier.width(110.dp))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = from.toIntOrNull() != null && to.toIntOrNull() != null, onClick = {
                val f = from.toInt() - 1; val t = to.toInt() - 1
                lib.updateSong(song.id) { s -> s.copy(jumps = s.jumps + (f to t)) }
                to = ""
            }) { Text("Add jump") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Done") } },
    )
}

/** Draws one page (or its top/bottom half) fitted to the space, with annotations on top. */
@Composable
private fun PageView(
    lib: Library, platform: Platform, book: Book, vpage: Int, part: Int, widthPx: Int,
    ann: List<Ann>?, edit: EditState, editing: Boolean,
) {
    val phys = if (book.split) vpage / 2 else vpage
    val side = if (book.split) vpage % 2 else -1
    val renderW = if (book.split) widthPx * 2 else widthPx
    val bmp by produceState<ImageBitmap?>(null, book.file, phys, renderW) {
        value = withContext(Dispatchers.Default) { runCatching { platform.pdf.render(book.file, phys, renderW) }.getOrNull() }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b == null) { CircularProgressIndicator(); return@BoxWithConstraints }
        val srcW = if (side >= 0) b.width / 2 else b.width
        val srcX = if (side == 1) b.width / 2 else 0
        val srcH = if (part == 0) b.height else b.height / 2
        val srcY = if (part == 2) b.height / 2 else 0
        val aspect = srcW.toFloat() / srcH
        val dispW = minOf(maxWidth.value, maxHeight.value * aspect)
        val dispH = dispW / aspect
        Box(Modifier.size(dispW.dp, dispH.dp).background(Color.White)) {
            Canvas(Modifier.fillMaxSize()) {
                drawImage(
                    b, srcOffset = IntOffset(srcX, srcY), srcSize = IntSize(srcW, srcH),
                    dstOffset = IntOffset.Zero, dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                )
            }
            if (ann != null) AnnotationLayer(lib, book.id, ann, vpage, editing, edit)
        }
    }
}

// ---------------------------------------------------------------- annotations

@Composable
private fun AnnotationToolbar(lib: Library, book: Book, page: Int, edit: EditState) {
    var showSymbols by remember { mutableStateOf(false) }
    var showClear by remember { mutableStateOf(false) }
    val tools = listOf("pen" to "Pen", "highlight" to "Marker", "text" to "Text", "symbol" to "Symbol", "tab" to "Guitar tab", "erase" to "Eraser")
    Column(Modifier.padding(horizontal = 8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            tools.forEach { (k, label) ->
                FilterChip(edit.tool == k, { edit.tool = k; if (k == "symbol") showSymbols = true }, label = { Text(label) })
            }
            ANN_COLORS.forEach { c ->
                Box(Modifier.size(28.dp).background(Color(c)).border(if (edit.color == c) 3.dp else 1.dp, if (edit.color == c) Color.Gray else Color.LightGray).clickable { edit.color = c })
            }
            if (edit.tool == "symbol") TextButton(onClick = { showSymbols = true }) { Text("Symbol: ${edit.symbol}") }
            TextButton(onClick = { showClear = true }) { Text("Delete all...") }
            TextButton(onClick = { edit.on = false }) { Text("Done") }
        }
    }
    if (showSymbols) AlertDialog(
        onDismissRequest = { showSymbols = false },
        title = { Text("Choose a symbol, then tap the page (${ALL_SYMBOLS.size} available)") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SYMBOL_GROUPS.forEach { (g, list) ->
                    Text(g, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        list.forEach { s -> OutlinedButton(onClick = { edit.symbol = s; edit.tool = "symbol"; showSymbols = false }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text(s) } }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showSymbols = false }) { Text("Close") } },
    )
    if (showClear) {
        val list = lib.annotations(book.id)
        AlertDialog(
            onDismissRequest = { showClear = false },
            title = { Text("Delete annotations in this book") },
            text = {
                Column {
                    listOf("pen" to "Pen", "highlight" to "Marker", "text" to "Text", "symbol" to "Symbols", "tab" to "Guitar tabs").forEach { (k, label) ->
                        val c = list.count { it.kind == k }
                        TextButton(enabled = c > 0, onClick = { list.removeAll { it.kind == k }; lib.saveAnnotations(book.id); showClear = false }) { Text("$label ($c)") }
                    }
                    TextButton(enabled = list.isNotEmpty(), onClick = { list.clear(); lib.saveAnnotations(book.id); showClear = false }) { Text("Everything (${list.size})") }
                    TextButton(enabled = list.any { it.page == page }, onClick = { list.removeAll { it.page == page }; lib.saveAnnotations(book.id); showClear = false }) { Text("This page only") }
                }
            },
            confirmButton = { TextButton(onClick = { showClear = false }) { Text("Cancel") } },
        )
    }
}

private val TAB_STRINGS = listOf("e", "B", "G", "D", "A", "E")

fun tabText(rows: List<String>): String =
    TAB_STRINGS.indices.joinToString("\n") { i -> "${TAB_STRINGS[i]}|--${rows.getOrElse(i) { "" }.ifEmpty { "-" }}--|" }

@Composable
private fun AnnotationLayer(lib: Library, bookId: String, anns: List<Ann>, vpage: Int, editing: Boolean, edit: EditState) {
    val list = lib.annotations(bookId)
    val tm = rememberTextMeasurer()
    val density = LocalDensity.current
    val live = remember { mutableStateListOf<Float>() }
    var pending by remember { mutableStateOf<Triple<String, Float, Float>?>(null) }
    var editId by remember { mutableStateOf<String?>(null) }

    fun erase(x: Float, y: Float) {
        val hit = list.lastOrNull { a ->
            a.page == vpage && when (a.kind) {
                "pen", "highlight" -> (0 until a.pts.size / 2).any { i -> hypot(a.pts[2 * i] - x, a.pts[2 * i + 1] - y) < 0.025f }
                else -> abs(a.x + 0.03f - x) < 0.06f && abs(a.y + 0.02f - y) < 0.04f
            }
        }
        if (hit != null) { list.remove(hit); lib.saveAnnotations(bookId) }
    }

    Canvas(
        Modifier.fillMaxSize().pointerInput(editing, edit.tool, edit.color, edit.symbol, vpage) {
            if (!editing) return@pointerInput
            val w = size.width.toFloat(); val h = size.height.toFloat()
            when (edit.tool) {
                "pen", "highlight" -> detectDragGestures(
                    onDragStart = { live.clear(); live += listOf(it.x / w, it.y / h) },
                    onDrag = { c, _ -> live += listOf(c.position.x / w, c.position.y / h) },
                    onDragEnd = {
                        if (live.size >= 4) {
                            list += Ann(newId(), vpage, edit.tool, pts = live.toList(), color = edit.color, size = if (edit.tool == "pen") 0.004f else 0.02f)
                            lib.saveAnnotations(bookId)
                        }
                        live.clear()
                    },
                    onDragCancel = { live.clear() },
                )
                "erase" -> detectDragGestures(onDragStart = { erase(it.x / w, it.y / h) }, onDrag = { c, _ -> erase(c.position.x / w, c.position.y / h) })
                else -> detectTapGestures { p ->
                    val x = p.x / w; val y = p.y / h
                    when (edit.tool) {
                        "symbol" -> { list += Ann(newId(), vpage, "symbol", x, y, text = edit.symbol, color = edit.color, size = 0.04f); lib.saveAnnotations(bookId) }
                        "text", "tab" -> {
                            // tapping an existing text/tab edits it instead of adding a new one
                            val hit = list.lastOrNull { a ->
                                a.page == vpage && a.kind == edit.tool && x >= a.x - 0.02f && x <= a.x + (if (a.kind == "tab") 0.35f else 0.3f) &&
                                    y >= a.y - 0.02f && y <= a.y + (if (a.kind == "tab") 0.14f else 0.06f)
                            }
                            editId = hit?.id
                            pending = if (hit != null) Triple(hit.kind, hit.x, hit.y) else Triple(edit.tool, x, y)
                        }
                    }
                }
            }
            // also allow tapping to erase when the eraser is selected
        },
    ) {
        val w = size.width; val h = size.height
        anns.filter { it.page == vpage }.forEach { a ->
            val col = Color(a.color)
            when (a.kind) {
                "pen", "highlight" -> {
                    val path = Path()
                    for (i in 0 until a.pts.size / 2) {
                        val px = a.pts[2 * i] * w; val py = a.pts[2 * i + 1] * h
                        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(path, if (a.kind == "highlight") col.copy(alpha = 0.35f) else col, style = Stroke(width = a.size * w, cap = StrokeCap.Round))
                }
                else -> {
                    val fs = with(density) { (a.size * w).toSp() }
                    val style = TextStyle(color = col, fontSize = fs, fontWeight = if (a.kind == "symbol") FontWeight.Bold else FontWeight.Normal,
                        fontFamily = if (a.kind == "tab") FontFamily.Monospace else FontFamily.Default)
                    val txt = if (a.kind == "tab") tabText(a.text.split("\n")) else a.text
                    drawText(tm, txt, Offset(a.x * w, a.y * h), style = if (a.kind == "tab") style.copy(fontSize = fs * 0.55f) else style)
                }
            }
        }
        if (live.size >= 4) {
            val path = Path()
            for (i in 0 until live.size / 2) { val px = live[2 * i] * w; val py = live[2 * i + 1] * h; if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }
            val c = Color(edit.color)
            drawPath(path, if (edit.tool == "highlight") c.copy(alpha = 0.35f) else c, style = Stroke(width = (if (edit.tool == "highlight") 0.02f else 0.004f) * w, cap = StrokeCap.Round))
        }
    }

    pending?.let { (kind, x, y) ->
        val existing = editId?.let { id -> list.firstOrNull { it.id == id } }
        var text by remember(pending) { mutableStateOf(if (existing?.kind == "text") existing.text else "") }
        val rows = remember(pending) {
            val init = if (existing?.kind == "tab") existing.text.split("\n") else emptyList()
            mutableStateListOf(*Array(6) { init.getOrElse(it) { "" } })
        }
        AlertDialog(
            onDismissRequest = { pending = null; editId = null },
            title = { Text(if (kind == "tab") "Guitar tab (type frets for each string, e.g. 0-3-5)" else if (existing != null) "Edit text" else "Add text") },
            text = {
                if (kind == "tab") Column {
                    TAB_STRINGS.forEachIndexed { i, s ->
                        OutlinedTextField(rows[i], { rows[i] = it }, singleLine = true, label = { Text("String $s") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace))
                    }
                } else OutlinedTextField(text, { text = it }, label = { Text("Text") })
            },
            confirmButton = {
                TextButton(onClick = {
                    if (existing != null) list.remove(existing)
                    if (kind == "tab") list += Ann(existing?.id ?: newId(), vpage, "tab", x, y, text = rows.joinToString("\n"), color = existing?.color ?: edit.color, size = 0.05f)
                    else if (text.isNotBlank()) list += Ann(existing?.id ?: newId(), vpage, "text", x, y, text = text, color = existing?.color ?: edit.color, size = 0.03f)
                    lib.saveAnnotations(bookId); pending = null; editId = null
                }) { Text(if (existing != null) "Save" else "Add") }
            },
            dismissButton = { TextButton(onClick = { pending = null; editId = null }) { Text("Cancel") } },
        )
    }
}
