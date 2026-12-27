@file:OptIn(ExperimentalLayoutApi::class)

package com.miraclebook

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

sealed class Screen {
    data object Home : Screen()
    data class BookScreen(val id: String) : Screen()
    data class Review(val bookId: String) : Screen()
    data class Parts(val bookId: String) : Screen()
    data class Viewer(val songs: List<Song>, val index: Int) : Screen()
    data object Setlists : Screen()
    data class SetlistDetail(val id: String) : Screen()
    data object Folders : Screen()
    data class FolderDetail(val id: String) : Screen()
    data object Scanner : Screen()
    data object Settings : Screen()
}

@Composable
fun App(platform: Platform) {
    var dbName by remember { mutableStateOf(platform.readText("active_db.txt")?.trim()?.ifEmpty { null } ?: "library") }
    val lib = remember(dbName) { Library(platform, dbName) }
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var back by remember { mutableStateOf(listOf<Screen>()) }
    // tip card: only offered after something went well this run (closing a score or finishing an import), never at startup
    var tip by remember { mutableStateOf(loadTip(platform)) }
    var wentWell by remember { mutableStateOf(false) }
    fun setTip(t: TipState) { tip = t; saveTip(platform, t) }
    fun go(s: Screen) { if (s is Screen.Viewer) setTip(tip.used(today())); back = back + screen; screen = s }
    fun goBack() {
        if (screen is Screen.Viewer) wentWell = true
        if (back.isNotEmpty()) { screen = back.last(); back = back.dropLast(1) } else screen = Screen.Home
    }

    MaterialTheme(colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize()) {
            when (val s = screen) {
                Screen.Home -> HomeScreen(lib, platform, ::go) { wentWell = true }
                is Screen.BookScreen -> BookScreen(lib, platform, s.id, ::go, ::goBack)
                is Screen.Review -> ReviewScreen(lib, platform, s.bookId, ::goBack)
                is Screen.Parts -> PartsScreen(lib, platform, s.bookId, ::goBack)
                is Screen.Viewer -> ViewerScreen(lib, platform, s.songs, s.index, ::goBack)
                Screen.Setlists -> SetlistsScreen(lib, platform, ::go, ::goBack)
                is Screen.SetlistDetail -> SetlistDetailScreen(lib, platform, s.id, ::go, ::goBack)
                Screen.Folders -> FoldersScreen(lib, ::go, ::goBack)
                is Screen.FolderDetail -> FolderDetailScreen(lib, platform, s.id, ::go, ::goBack)
                Screen.Scanner -> ScannerScreen(lib, platform, ::goBack)
                Screen.Settings -> SettingsScreen(lib, platform, dbName, { n -> platform.writeText("active_db.txt", n); dbName = n; back = emptyList(); screen = Screen.Home }, ::goBack)
            }
            if (screen == Screen.Home && wentWell && tip.due(today()) && !platform.player.isPlaying()) {
                val uri = androidx.compose.ui.platform.LocalUriHandler.current
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
                    TipCard(Modifier,
                        onTip = { url -> runCatching { uri.openUri(url) }; setTip(tip.copy(stopped = true)) },
                        onLater = { setTip(tip.copy(laterDay = today() + TIP_LATER_DAYS)) },
                        onNever = { setTip(tip.copy(stopped = true)) })
                }
            }
        }
    }
}

@Composable
fun Bar(title: String, onBack: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) TextButton(onClick = onBack) { Text("< Back") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 1)
        actions()
    }
}

@Composable
fun HomeScreen(lib: Library, platform: Platform, go: (Screen) -> Unit, onSuccess: () -> Unit = {}) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf(0) }
    var added by remember { mutableStateOf(0) }
    var skipped by remember { mutableStateOf(0) }
    fun addPicked(f: PickedFile, fakebook: Boolean) {
        scope.launch {
            val name = f.displayName.replace(Regex("(?i)\\.pdf$"), "")
            if (lib.data.books.any { it.name == name }) { platform.deleteFile(f.file); skipped++; return@launch }   // already imported
            pending++
            val n = withContext(Dispatchers.Default) { runCatching { platform.pdf.pageCount(f.file) }.getOrDefault(0) }
            if (n > 0) { lib.addBook(name, f.file, n, fakebook); added++ } else platform.deleteFile(f.file)
            pending--
            if (pending == 0 && added > 0) onSuccess()
        }
    }
    fun import(fakebook: Boolean) { added = 0; skipped = 0; platform.pickPdfs { addPicked(it, fakebook) } }
    fun importFolder() { added = 0; skipped = 0; platform.pickPdfFolder { addPicked(it, true) } }
    Column(Modifier.fillMaxSize()) {
        Bar("MiracleBook", null) {
            TextButton(onClick = { go(Screen.Settings) }) { Text("Settings") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { import(false) }) { Text("Import song PDFs") }
            Button(onClick = { import(true) }) { Text("Import fakebooks") }
            Button(onClick = { importFolder() }) { Text("Import folder") }
            if (pending > 0 || added > 0 || skipped > 0)
                Text(if (pending > 0) "Importing... $added done, $pending left" else "Imported $added" + if (skipped > 0) ", skipped $skipped already in library" else "")
            Button(onClick = { go(Screen.Scanner) }) { Text("Scan") }
            OutlinedButton(onClick = { go(Screen.Setlists) }) { Text("Setlists") }
            OutlinedButton(onClick = { go(Screen.Folders) }) { Text("Parts folders") }
            if (lib.settings.showTuner) OutlinedButton(onClick = { panel = if (panel == "tuner") "" else "tuner" }) { Text("Tuner") }
            OutlinedButton(onClick = { panel = if (panel == "piano") "" else "piano" }) { Text("Piano") }
            if (busy || pending > 0) CircularProgressIndicator(Modifier.size(32.dp))
        }
        when (panel) {
            "tuner" -> TunerPanel(lib, platform) { panel = "" }
            "piano" -> PianoPanel(lib, platform) { panel = "" }
        }
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            label = { Text("Search all songs in all books") },
            modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        if (query.isNotBlank()) {
            val results = lib.search(query)
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(results) { _, song ->
                    val book = lib.book(song.bookId)
                    ListItem(
                        headlineContent = { Text(song.title) },
                        supportingContent = { Text("${book?.name ?: ""} · page ${song.page + 1}") },
                        modifier = Modifier.clickable { go(Screen.Viewer(openQueue(lib, song), 0)) },
                    )
                    HorizontalDivider()
                }
                if (results.isEmpty()) item { Text("No songs found. Fakebooks need an index first (open the book > Build index).", Modifier.padding(16.dp)) }
            }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(lib.data.books) { _, b ->
                    ListItem(
                        headlineContent = { Text(b.name) },
                        supportingContent = {
                            Text(if (b.fakebook) "Fakebook · ${b.pageCount} pages · ${b.songs.size} songs indexed" else "${b.pageCount} pages · ${b.songs.size} song(s)")
                        },
                        modifier = Modifier.clickable { go(Screen.BookScreen(b.id)) },
                    )
                    HorizontalDivider()
                }
                if (lib.data.books.isEmpty()) item { Text("Your library is empty. Import a song PDF or a fakebook, or scan paper music.", Modifier.padding(16.dp)) }
            }
        }
    }
}

/** A song opens as its folder's preferred part when it belongs to a parts folder. */
fun openQueue(lib: Library, song: Song): List<Song> {
    val f = lib.folderOf(song.id)
    val pref = f?.preferred?.let { lib.song(it) }
    return listOf(pref ?: song)
}

@Composable
fun BookScreen(lib: Library, platform: Platform, id: String, go: (Screen) -> Unit, back: () -> Unit) {
    val book = lib.book(id)
    if (book == null) { LaunchedEffect(Unit) { back() }; return }
    var filter by remember { mutableStateOf("") }
    var addSong by remember { mutableStateOf<Song?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf<String?>(null) }
    val songs = book.songs.filter { filter.isBlank() || normalize(it.title).contains(normalize(filter)) }.sortedBy { it.title.lowercase() }
    Column(Modifier.fillMaxSize()) {
        Bar(book.name, back)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (book.fakebook) {
                Button(onClick = { go(Screen.Review(book.id)) }) { Text("Build index") }
                OutlinedButton(onClick = {
                    platform.pickText { txt ->
                        val raw = IndexParser.parseCsv(txt)
                        val songs2 = raw.map { Song(newId(), it.title, book.id, it.printed - 1 + book.pageOffset) }
                            .filter { it.page in 0 until book.pageCount }
                        lib.updateBook(book.id) { it.copy(songs = songs2) }
                    }
                }) { Text("Import CSV index") }
            } else {
                Button(onClick = { go(Screen.Parts(book.id)) }) { Text("Songs / parts in this PDF") }
                OutlinedButton(onClick = {
                    val list = lib.annotations(book.id)
                    val toSplit = !book.split
                    lib.updateBook(book.id) { b ->
                        b.copy(split = toSplit, songs = b.songs.map { s ->
                            if (toSplit) s.copy(page = s.page * 2, end = if (s.end >= 0) s.end * 2 + 1 else -1, jumps = emptyMap())
                            else s.copy(page = s.page / 2, end = if (s.end >= 0) s.end / 2 else -1, jumps = emptyMap())
                        })
                    }
                    val remapped = list.map { a -> a.copy(page = if (toSplit) a.page * 2 else a.page / 2) }
                    list.clear(); list.addAll(remapped); lib.saveAnnotations(book.id)
                }) { Text(if (book.split) "Un-split double pages" else "Split double-page scans") }
            }
            OutlinedButton(onClick = { rename = book.name }) { Text("Rename") }
            OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
        OutlinedTextField(
            value = filter, onValueChange = { filter = it }, singleLine = true,
            label = { Text("Filter songs") }, modifier = Modifier.fillMaxWidth().padding(12.dp),
        )
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(songs) { _, song ->
                ListItem(
                    headlineContent = { Text(song.title) },
                    supportingContent = { Text("page ${song.page + 1}" + if (song.end >= 0) "–${song.end + 1}" else "") },
                    trailingContent = { TextButton(onClick = { addSong = song }) { Text("+ Setlist") } },
                    modifier = Modifier.clickable {
                        val ordered = book.songs.sortedBy { it.page }
                        go(Screen.Viewer(ordered, ordered.indexOfFirst { it.id == song.id }.coerceAtLeast(0)))
                    },
                )
                HorizontalDivider()
            }
            if (book.songs.isEmpty()) item {
                Text(if (book.fakebook) "No songs yet. Tap Build index to read the contents pages." else "Empty.", Modifier.padding(16.dp))
            }
        }
    }
    addSong?.let { s -> AddToSetlistDialog(lib, s) { addSong = null } }
    rename?.let { r ->
        AlertDialog(
            onDismissRequest = { rename = null }, title = { Text("Rename book") },
            text = { OutlinedTextField(r, { rename = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { lib.updateBook(book.id) { it.copy(name = r.ifBlank { it.name }) }; rename = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } },
        )
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete this book?") },
        text = { Text("Removes \"${book.name}\", its songs and your annotations from MiracleBook (your original file is untouched).") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; lib.deleteBook(book.id); back() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
fun AddToSetlistDialog(lib: Library, song: Song, close: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Add \"${song.title}\" to setlist") },
        text = {
            Column {
                lib.data.setlists.forEach { sl ->
                    TextButton(onClick = {
                        lib.updateSetlist(sl.id) { it.copy(entries = it.entries + SetEntry(song.id)) }; close()
                    }) { Text(sl.name) }
                }
                OutlinedTextField(newName, { newName = it }, label = { Text("New setlist name") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = newName.isNotBlank(), onClick = {
                lib.update { it.copy(setlists = it.setlists + SetList(newId(), newName.trim(), listOf(SetEntry(song.id)))) }; close()
            }) { Text("Create + add") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

/** Songs / parts inside one PDF: each has a first page and an optional last page (extracts one part of a multi-part PDF). */
@Composable
fun PartsScreen(lib: Library, platform: Platform, bookId: String, back: () -> Unit) {
    val book = lib.book(bookId)
    if (book == null) { LaunchedEffect(Unit) { back() }; return }
    val scope = rememberCoroutineScope()
    var suggestions by remember { mutableStateOf<List<RawEntry>?>(null) }
    var picked by remember { mutableStateOf(setOf<Int>()) }
    var assistantBusy by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Bar("Songs in ${book.name}", back)
        Text("Mark where each song or part starts and ends. A part only shows its own pages. ${book.virtualPages} pages in this PDF.", Modifier.padding(horizontal = 12.dp))
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !assistantBusy && !book.split, onClick = {
                scope.launch {
                    assistantBusy = true
                    val found = withContext(Dispatchers.Default) {
                        IndexParser.detectSongStarts(book.pageCount) { p -> runCatching { platform.pdf.text(book.file, p) }.getOrDefault("") }
                    }
                    suggestions = found; picked = found.indices.toSet(); assistantBusy = false
                }
            }) { Text("Song assistant: find songs in this PDF") }
            if (assistantBusy) CircularProgressIndicator(Modifier.size(24.dp))
        }
        suggestions?.let { sug ->
            if (sug.isEmpty()) Text("No page headings found (this PDF may be a scan). Add songs by hand below.", Modifier.padding(12.dp))
            else Column(Modifier.padding(12.dp)) {
                Text("Found ${sug.size} possible songs. Untick any that are wrong, then add them.")
                Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    sug.forEachIndexed { i, e ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(i in picked, { c -> picked = if (c) picked + i else picked - i })
                            Text("${e.title}  (page ${e.printed})")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val chosen = sug.filterIndexed { i, _ -> i in picked }
                        val added = chosen.mapIndexed { i, e ->
                            val end = chosen.getOrNull(i + 1)?.let { it.printed - 2 } ?: -1
                            Song(newId(), e.title, book.id, e.printed - 1, end)
                        }
                        lib.updateBook(book.id) { b -> b.copy(songs = if (b.songs.size == 1 && b.songs[0].page == 0 && b.songs[0].end < 0) added else b.songs + added) }
                        suggestions = null
                    }) { Text("Add selected") }
                    TextButton(onClick = { suggestions = null }) { Text("Dismiss") }
                }
            }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(title, { title = it }, label = { Text("Title / part name") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(from, { from = it }, label = { Text("From") }, singleLine = true, modifier = Modifier.width(80.dp))
            OutlinedTextField(to, { to = it }, label = { Text("To") }, singleLine = true, modifier = Modifier.width(80.dp))
            Button(enabled = title.isNotBlank() && from.toIntOrNull() != null, onClick = {
                val f = from.toInt() - 1; val t = to.toIntOrNull()?.minus(1) ?: -1
                lib.updateBook(book.id) { it.copy(songs = it.songs + Song(newId(), title.trim(), book.id, f.coerceIn(0, it.virtualPages - 1), t)) }
                title = ""; from = ""; to = ""
            }) { Text("Add") }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(book.songs) { _, s ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(s.title, { t -> lib.updateSong(s.id) { it.copy(title = t) } }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField((s.page + 1).toString(), { t -> t.toIntOrNull()?.let { n -> lib.updateSong(s.id) { it.copy(page = (n - 1).coerceIn(0, book.virtualPages - 1)) } } }, singleLine = true, modifier = Modifier.width(80.dp))
                    OutlinedTextField(if (s.end >= 0) (s.end + 1).toString() else "", { t -> lib.updateSong(s.id) { it.copy(end = t.toIntOrNull()?.minus(1) ?: -1) } }, singleLine = true, label = { Text("To") }, modifier = Modifier.width(80.dp))
                    TextButton(onClick = { lib.updateBook(book.id) { b -> b.copy(songs = b.songs.filter { it.id != s.id }) } }) { Text("X") }
                }
            }
        }
    }
}

@Composable
fun ReviewScreen(lib: Library, platform: Platform, bookId: String, back: () -> Unit) {
    val book = lib.book(bookId)
    if (book == null) { LaunchedEffect(Unit) { back() }; return }
    var status by remember { mutableStateOf("Reading contents pages...") }
    var working by remember { mutableStateOf(true) }
    var entries by remember { mutableStateOf(listOf<RawEntry>()) }
    var offset by remember { mutableStateOf(book.pageOffset) }
    var offsetText by remember { mutableStateOf(book.pageOffset.toString()) }
    var newTitle by remember { mutableStateOf("") }
    var newPage by remember { mutableStateOf("") }

    LaunchedEffect(bookId) {
        withContext(Dispatchers.Default) {
            val res = runCatching { IndexParser.autoIndex(platform.pdf, book.file, book.pageCount) { status = it } }.getOrNull()
            if (res == null || res.entries.isEmpty()) {
                status = "No contents pages found" + (if (res?.scanned == true) " (scanned book, OCR found no index)" else "") + ". You can add songs by hand below, or import a CSV index."
            } else {
                entries = res.entries
                val off = res.offset
                if (off != null) { offset = off; offsetText = off.toString(); status = "Found ${res.entries.size} songs. Page offset detected: $off. Check a few, then save." }
                else status = "Found ${res.entries.size} songs, but could not detect the page offset. Set it below (printed page 1 = PDF page 1 + offset)."
            }
            working = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Bar("Index: ${book.name}", back) {
            Button(enabled = !working && entries.isNotEmpty(), onClick = {
                val songs = entries.map { Song(newId(), it.title, book.id, it.printed - 1 + offset) }
                    .filter { it.page in 0 until book.pageCount }
                lib.updateBook(book.id) { it.copy(songs = songs, pageOffset = offset) }
                back()
            }) { Text("Save index") }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (working) CircularProgressIndicator(Modifier.size(24.dp))
            Text(status, Modifier.padding(start = 8.dp))
        }
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                offsetText, { offsetText = it; it.toIntOrNull()?.let { v -> offset = v } },
                label = { Text("Page offset") }, singleLine = true, modifier = Modifier.width(140.dp),
            )
            OutlinedButton(onClick = { offset -= 1; offsetText = offset.toString() }) { Text("-") }
            OutlinedButton(onClick = { offset += 1; offsetText = offset.toString() }) { Text("+") }
            Text("Printed page 1 = PDF page ${1 + offset}")
        }
        // preview: shows the PDF page that the first song would open on, so the offset can be checked by eye
        entries.firstOrNull()?.let { first ->
            val pg = first.printed - 1 + offset
            val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, pg, book.file) {
                value = withContext(Dispatchers.Default) { runCatching { platform.pdf.render(book.file, pg, 500) }.getOrNull() }
            }
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                bmp?.let { androidx.compose.foundation.Image(it, contentDescription = "Preview", modifier = Modifier.height(170.dp)) }
                Text("Preview: \"${first.title}\" (printed page ${first.printed}) opens on PDF page ${pg + 1}. If that is the wrong page, change the offset with - and +.")
            }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(newTitle, { newTitle = it }, label = { Text("Add song title") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(newPage, { newPage = it }, label = { Text("Printed page") }, singleLine = true, modifier = Modifier.width(120.dp))
            Button(enabled = newTitle.isNotBlank() && newPage.toIntOrNull() != null, onClick = {
                entries = entries + RawEntry(newTitle.trim(), newPage.toInt()); newTitle = ""; newPage = ""
            }) { Text("Add") }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(entries) { i, e ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(e.title, { t -> entries = entries.toMutableList().also { it[i] = e.copy(title = t) } }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(
                        e.printed.toString(),
                        { t -> t.toIntOrNull()?.let { n -> entries = entries.toMutableList().also { it[i] = e.copy(printed = n) } } },
                        singleLine = true, modifier = Modifier.width(90.dp),
                    )
                    TextButton(onClick = { entries = entries.toMutableList().also { it.removeAt(i) } }) { Text("X") }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- setlists

@Serializable
data class ShareItem(val title: String, val book: String = "", val key: String = "")

@Serializable
data class SharedSetlist(val name: String, val items: List<ShareItem>)

@Composable
fun SetlistsScreen(lib: Library, platform: Platform, go: (Screen) -> Unit, back: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var confirmAll by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Bar("Setlists", back) {
            TextButton(onClick = {
                platform.pickText { txt ->
                    val sh = runCatching { json.decodeFromString<SharedSetlist>(txt) }.getOrNull()
                    if (sh == null) { msg = "That file is not a MiracleBook setlist."; return@pickText }
                    val all = lib.data.books.flatMap { it.songs }
                    var missed = 0
                    val entries = sh.items.mapNotNull { it2 ->
                        val m = all.firstOrNull { s -> normalize(s.title) == normalize(it2.title) && (it2.book.isBlank() || lib.book(s.bookId)?.name == it2.book) }
                            ?: all.firstOrNull { s -> normalize(s.title) == normalize(it2.title) }
                        if (m == null) { missed++; null } else SetEntry(m.id, it2.key)
                    }
                    val nm = if (lib.data.setlists.any { it.name == sh.name }) sh.name + " (imported)" else sh.name
                    lib.update { it.copy(setlists = it.setlists + SetList(newId(), nm, entries)) }
                    msg = "Imported \"$nm\": ${entries.size} songs" + if (missed > 0) ", $missed not in your library" else ""
                }
            }) { Text("Import") }
            TextButton(enabled = lib.data.setlists.isNotEmpty(), onClick = { confirmAll = true }) { Text("Delete all") }
        }
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("New setlist") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(enabled = name.isNotBlank(), onClick = {
                lib.update { it.copy(setlists = it.setlists + SetList(newId(), name.trim())) }; name = ""
            }) { Text("Create") }
        }
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(horizontal = 12.dp))
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(lib.data.setlists) { _, sl ->
                ListItem(
                    headlineContent = { Text(sl.name) },
                    supportingContent = { Text("${sl.entries.size} songs") },
                    modifier = Modifier.clickable { go(Screen.SetlistDetail(sl.id)) },
                )
                HorizontalDivider()
            }
        }
    }
    if (confirmAll) AlertDialog(
        onDismissRequest = { confirmAll = false },
        title = { Text("Delete all ${lib.data.setlists.size} setlists?") },
        text = { Text("Songs stay in your library.") },
        confirmButton = { TextButton(onClick = { lib.update { it.copy(setlists = emptyList()) }; confirmAll = false }) { Text("Delete all") } },
        dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancel") } },
    )
}

@Composable
fun SetlistDetailScreen(lib: Library, platform: Platform, id: String, go: (Screen) -> Unit, back: () -> Unit) {
    val sl = lib.setlist(id)
    if (sl == null) { LaunchedEffect(Unit) { back() }; return }
    var confirmDelete by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Bar(sl.name, back) {
            Button(enabled = sl.entries.isNotEmpty(), onClick = {
                val songs = sl.entries.mapNotNull { e -> lib.song(e.songId)?.let { s -> openQueue(lib, s).first() } }
                if (songs.isNotEmpty()) go(Screen.Viewer(songs, 0))
            }) { Text("Play") }
            TextButton(onClick = { confirmDelete = true }) { Text("Delete") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val lines = sl.entries.mapIndexed { i, e ->
                    val s = lib.song(e.songId)
                    "${i + 1}. ${s?.title ?: "?"}" + (if (e.key.isNotBlank()) " (${e.key})" else "") + (s?.let { "  -  ${lib.book(it.bookId)?.name ?: ""} p.${it.page + 1}" } ?: "")
                }
                platform.exportText("${sl.name}.txt", sl.name + "\n\n" + lines.joinToString("\n"))
            }) { Text("Send as text") }
            OutlinedButton(onClick = {
                val items = sl.entries.mapNotNull { e -> lib.song(e.songId)?.let { ShareItem(it.title, lib.book(it.bookId)?.name ?: "", e.key) } }
                platform.exportText("${sl.name}.miraclebook-setlist.json", json.encodeToString(SharedSetlist(sl.name, items)))
            }) { Text("Send as MiracleBook file") }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(sl.entries) { i, e ->
                val song = lib.song(e.songId)
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${i + 1}.", Modifier.width(32.dp))
                    Column(Modifier.weight(1f).clickable { song?.let { go(Screen.Viewer(sl.entries.mapNotNull { x -> lib.song(x.songId) }, i)) } }) {
                        Text(song?.title ?: "(missing song)")
                        Text(lib.book(song?.bookId ?: "")?.name ?: "", style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedTextField(
                        e.key, { k -> lib.updateSetlist(id) { s -> s.copy(entries = s.entries.toMutableList().also { it[i] = e.copy(key = k) }) } },
                        label = { Text("Key") }, singleLine = true, modifier = Modifier.width(80.dp),
                    )
                    TextButton(enabled = i > 0, onClick = { lib.updateSetlist(id) { s -> s.copy(entries = s.entries.toMutableList().also { l -> l.add(i - 1, l.removeAt(i)) }) } }) { Text("Up") }
                    TextButton(enabled = i < sl.entries.size - 1, onClick = { lib.updateSetlist(id) { s -> s.copy(entries = s.entries.toMutableList().also { l -> l.add(i + 1, l.removeAt(i)) }) } }) { Text("Dn") }
                    TextButton(onClick = { lib.updateSetlist(id) { s -> s.copy(entries = s.entries.toMutableList().also { it.removeAt(i) }) } }) { Text("X") }
                }
                HorizontalDivider()
            }
            if (sl.entries.isEmpty()) item { Text("Empty. Add songs from a book with + Setlist.", Modifier.padding(16.dp)) }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete setlist?") },
        text = { Text("Removes \"${sl.name}\". Songs stay in your library.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; lib.update { d -> d.copy(setlists = d.setlists.filter { it.id != id }) }; back() }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

// ---------------------------------------------------------------- parts folders

@Composable
fun FoldersScreen(lib: Library, go: (Screen) -> Unit, back: () -> Unit) {
    var name by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Bar("Parts folders", back)
        Text("One folder holds all parts of a song (trumpet 1, trombone, conductor...). Mark the part you play and it opens first.", Modifier.padding(horizontal = 12.dp))
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("New folder (song name)") }, singleLine = true, modifier = Modifier.weight(1f))
            Button(enabled = name.isNotBlank(), onClick = {
                val f = SongFolder(newId(), name.trim()); lib.update { it.copy(folders = it.folders + f) }; name = ""; go(Screen.FolderDetail(f.id))
            }) { Text("Create") }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(lib.data.folders) { _, f ->
                ListItem(headlineContent = { Text(f.name) }, supportingContent = { Text("${f.songIds.size} parts") }, modifier = Modifier.clickable { go(Screen.FolderDetail(f.id)) })
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun FolderDetailScreen(lib: Library, platform: Platform, id: String, go: (Screen) -> Unit, back: () -> Unit) {
    val f = lib.folder(id)
    if (f == null) { LaunchedEffect(Unit) { back() }; return }
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Bar(f.name, back) {
            Button(enabled = f.songIds.isNotEmpty(), onClick = {
                val s = lib.song(f.preferred) ?: f.songIds.firstNotNullOfOrNull { lib.song(it) }
                if (s != null) go(Screen.Viewer(listOf(s), 0))
            }) { Text("Open") }
            TextButton(onClick = {
                val files = f.songIds.mapNotNull { lib.song(it) }.mapNotNull { lib.book(it.bookId) }.distinctBy { it.file }.map { it.file to "${it.name}.pdf" }
                platform.exportFiles(files)
            }) { Text("Share PDFs") }
            TextButton(onClick = { lib.update { d -> d.copy(folders = d.folders.filter { it.id != id }) }; back() }) { Text("Delete") }
        }
        OutlinedTextField(q, { q = it }, label = { Text("Add a part: search songs") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(12.dp))
        if (q.isNotBlank()) {
            Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                lib.search(q).take(30).forEach { s ->
                    ListItem(
                        headlineContent = { Text(s.title) }, supportingContent = { Text(lib.book(s.bookId)?.name ?: "") },
                        modifier = Modifier.clickable {
                            lib.updateFolder(id) { it.copy(songIds = (it.songIds + s.id).distinct(), preferred = it.preferred.ifEmpty { s.id }) }; q = ""
                        },
                    )
                }
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(f.songIds) { _, sid ->
                val s = lib.song(sid)
                ListItem(
                    headlineContent = { Text(s?.title ?: "(missing)") },
                    supportingContent = { Text((lib.book(s?.bookId ?: "")?.name ?: "") + if (sid == f.preferred) "  ·  my part" else "") },
                    trailingContent = {
                        Row {
                            TextButton(onClick = { lib.updateFolder(id) { it.copy(preferred = sid) } }) { Text("My part") }
                            TextButton(onClick = { lib.updateFolder(id) { it.copy(songIds = it.songIds - sid, preferred = if (it.preferred == sid) "" else it.preferred) } }) { Text("X") }
                        }
                    },
                    modifier = Modifier.clickable { s?.let { go(Screen.Viewer(listOf(it), 0)) } },
                )
                HorizontalDivider()
            }
        }
    }
}

// ---------------------------------------------------------------- scanner

@Composable
fun ScannerScreen(lib: Library, platform: Platform, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val images = remember { mutableStateListOf<String>() }
    var bw by remember { mutableStateOf(true) }
    var crop by remember { mutableStateOf(true) }
    var name by remember { mutableStateOf("Scanned music") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(bottom = 8.dp)) {
        Bar("Scan music", back)
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Take a photo (or choose an image) of each page. MiracleBook trims the margins, applies an adaptive black-and-white filter and builds one multi-page PDF.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { platform.captureImage { images += it } }) { Text("Take photo") }
                OutlinedButton(onClick = { platform.pickImage { images += it } }) { Text("Choose image") }
                OutlinedButton(enabled = images.isNotEmpty(), onClick = { platform.deleteFile(images.last()); images.removeAt(images.lastIndex) }) { Text("Remove last") }
            }
            Text("${images.size} page(s) captured")
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(bw, { bw = it }); Text("  Black-and-white filter") }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(crop, { crop = it }); Text("  Crop margins") }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
            Button(enabled = images.isNotEmpty() && !busy, onClick = {
                scope.launch {
                    busy = true; msg = "Building PDF..."
                    val rel = "pdfs/${newId()}.pdf"
                    val pages = withContext(Dispatchers.Default) { runCatching { platform.imagesToPdf(images.toList(), bw, crop, rel) }.getOrDefault(0) }
                    if (pages > 0) {
                        lib.addBook(name.ifBlank { "Scanned music" }, rel, pages, false)
                        images.forEach { platform.deleteFile(it) }; images.clear()
                        msg = "Added \"$name\" ($pages pages) to your library."
                    } else msg = "Could not build the PDF."
                    busy = false
                }
            }) { Text("Make PDF") }
            if (busy) CircularProgressIndicator()
            if (msg.isNotEmpty()) Text(msg)
        }
    }
}

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen(lib: Library, platform: Platform, dbName: String, switchDb: (String) -> Unit, back: () -> Unit) {
    val s = lib.settings
    var msg by remember { mutableStateOf("") }
    var newDb by remember { mutableStateOf("") }
    var confirmRestore by remember { mutableStateOf<String?>(null) }
    val dbs = remember(dbName, msg) { (platform.readText("dbs.txt") ?: "").lines().map { it.trim() }.filter { it.isNotEmpty() }.let { if ("library" in it) it else listOf("library") + it } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Bar("Settings", back)
        Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Three-finger shortcut pads", style = MaterialTheme.typography.titleMedium)
            Text("Touch the score with three fingers to show these. Tap a pad to change what it does.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.pads.forEachIndexed { i, a ->
                    OutlinedButton(onClick = {
                        val next = PAD_ACTIONS[(PAD_ACTIONS.indexOf(a) + 1) % PAD_ACTIONS.size]
                        lib.updateSettings { it.copy(pads = it.pads.toMutableList().also { l -> l[i] = next }) }
                    }, modifier = Modifier.width(140.dp)) { Text(a) }
                }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(s.showTuner, { v -> lib.updateSettings { it.copy(showTuner = v) } }); Text("  Show tuner button") }
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(s.countIn, { v -> lib.updateSettings { it.copy(countIn = v) } }); Text("  Count-in bar before audio plays") }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Tuner / piano A4 = ${s.a4} Hz")
                OutlinedButton(onClick = { lib.updateSettings { it.copy(a4 = (it.a4 - 1).coerceAtLeast(400)) } }) { Text("-") }
                OutlinedButton(onClick = { lib.updateSettings { it.copy(a4 = (it.a4 + 1).coerceAtMost(480)) } }) { Text("+") }
            }
            HorizontalDivider()
            Text("Backup", style = MaterialTheme.typography.titleMedium)
            Text("Saves your library list, songs, setlists, folders and settings (not the PDFs themselves).")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { platform.exportText("MiracleBook-backup-$dbName.json", lib.exportJson()); msg = "Backup exported." }) { Text("Export backup") }
                OutlinedButton(onClick = { platform.pickText { confirmRestore = it } }) { Text("Restore backup") }
            }
            HorizontalDivider()
            Text("Databases (separate libraries)", style = MaterialTheme.typography.titleMedium)
            dbs.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d + if (d == dbName) "  (in use)" else "", Modifier.weight(1f))
                    TextButton(enabled = d != dbName, onClick = { switchDb(d) }) { Text("Switch") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(newDb, { newDb = it.filter { c -> c.isLetterOrDigit() || c == '_' } }, label = { Text("New database name") }, singleLine = true, modifier = Modifier.weight(1f))
                Button(enabled = newDb.isNotBlank(), onClick = {
                    platform.writeText("dbs.txt", (dbs + newDb).distinct().joinToString("\n")); val n = newDb; newDb = ""; switchDb(n)
                }) { Text("Create") }
            }
            if (msg.isNotEmpty()) Text(msg)
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            TextButton(onClick = { runCatching { uri.openUri(TIP_LINK) } }) { Text("Support MiracleBook") }
            Text("MiracleBook 1.5 · ${platform.name}", style = MaterialTheme.typography.bodySmall)
        }
    }
    confirmRestore?.let { txt ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text("Replace this library with the backup?") },
            text = { Text("The current books, setlists and folders in \"$dbName\" will be replaced. PDFs must already be on this device.") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { json.decodeFromString<LibraryData>(txt) }.onSuccess { lib.replaceAll(it); msg = "Backup restored." }.onFailure { msg = "That file is not a MiracleBook backup." }
                    confirmRestore = null
                }) { Text("Replace") }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = null }) { Text("Cancel") } },
        )
    }
}
