package com.miraclebook

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * page / end are 0-based "virtual" page numbers (when a book splits double-page scans, each PDF page
 * counts as two). end = -1 means "to the end of the book".
 * jumps: when turning forward from page X, go to page jumps[X] instead (D.S., D.C., coda, repeats).
 */
@Serializable
data class AudioRef(val name: String, val file: String)

@Serializable
data class Song(
    val id: String,
    val title: String,
    val bookId: String,
    val page: Int,
    val end: Int = -1,
    val bpm: Int = 0,
    val beats: Int = 4,
    val jumps: Map<Int, Int> = emptyMap(),
    val audio: List<AudioRef> = emptyList(),
)

/**
 * pageOffset: pdf page index = printed page - 1 + pageOffset.
 * split = every PDF page holds two music pages side by side (double-page scan).
 */
@Serializable
data class Book(
    val id: String,
    val name: String,
    val file: String,
    val pageCount: Int,
    val fakebook: Boolean = false,
    val pageOffset: Int = 0,
    val split: Boolean = false,
    val songs: List<Song> = emptyList(),
) {
    val virtualPages get() = if (split) pageCount * 2 else pageCount
}

@Serializable
data class SetEntry(val songId: String, val key: String = "")

@Serializable
data class SetList(val id: String, val name: String, val entries: List<SetEntry> = emptyList())

/** All parts of one song (trumpet 1, trombone, conductor...). preferred opens first. */
@Serializable
data class SongFolder(val id: String, val name: String, val songIds: List<String> = emptyList(), val preferred: String = "")

@Serializable
data class Settings(
    val pads: List<String> = listOf("Next song", "Prev song", "Metronome", "Annotate", "Two pages", "Audio"),
    val showTuner: Boolean = true,
    val a4: Int = 440,
    val metroVolume: Float = 0.7f,
    val countIn: Boolean = true,
    val playSpeed: Float = 1f,
)

@Serializable
data class LibraryData(
    val books: List<Book> = emptyList(),
    val setlists: List<SetList> = emptyList(),
    val folders: List<SongFolder> = emptyList(),
    val settings: Settings = Settings(),
)

/** kinds: pen, highlight, text, symbol, tab. Coordinates are fractions of the page (0..1). */
@Serializable
data class Ann(
    val id: String,
    val page: Int,
    val kind: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val pts: List<Float> = emptyList(),
    val text: String = "",
    val color: Long = 0xFF000000,
    val size: Float = 0.03f,
)

data class PickedFile(val displayName: String, val file: String)

interface PdfEngine {
    fun pageCount(file: String): Int
    /** Renders a page to the given pixel width (height follows the page's aspect ratio). */
    fun render(file: String, page: Int, widthPx: Int): ImageBitmap?
    fun text(file: String, page: Int): String
    /** Recognises the words on a scanned page (slow: seconds per page). */
    fun ocrWords(file: String, page: Int): List<OcrWord>
    /** Page text with the words regrouped into the rows they sit on (works across index columns). */
    fun ocr(file: String, page: Int): String = OcrLayout.toText(ocrWords(file, page))
    val hasOcr: Boolean
}

class OcrWord(val text: String, val x: Int, val y: Int, val w: Int, val h: Int)

object OcrLayout {
    /** Joins words that share a baseline into one line, separating far-apart columns with wide gaps. */
    fun toText(words: List<OcrWord>): String {
        if (words.isEmpty()) return ""
        val med = words.map { it.h }.sorted()[words.size / 2].coerceAtLeast(6)
        val sorted = words.sortedBy { it.y + it.h / 2 }
        val rows = mutableListOf<MutableList<OcrWord>>()
        var rowY = -10_000.0
        for (w in sorted) {
            val yc = w.y + w.h / 2.0
            if (rows.isEmpty() || yc - rowY > med * 0.55) { rows += mutableListOf(w); rowY = yc }
            else { rows.last() += w; rowY = rows.last().map { it.y + it.h / 2.0 }.average() }
        }
        return rows.joinToString("\n") { r ->
            val line = r.sortedBy { it.x }
            val sb = StringBuilder()
            var prevEnd = Int.MIN_VALUE
            for (w in line) {
                if (sb.isNotEmpty()) sb.append(if (w.x - prevEnd > med * 2.2) "   " else " ")
                sb.append(w.text); prevEnd = w.x + w.w
            }
            sb.toString()
        }
    }
}

interface AudioPlayer {
    fun load(file: String): Boolean
    fun play()
    fun pause()
    fun seek(ms: Long)
    fun positionMs(): Long
    fun durationMs(): Long
    fun isPlaying(): Boolean
    fun setSpeed(f: Float)
    fun setPitchSemitones(s: Float)
    fun release()
}

interface Platform {
    val name: String
    val pdf: PdfEngine
    val player: AudioPlayer
    fun readText(rel: String): String?
    fun writeText(rel: String, text: String)
    fun deleteFile(rel: String)
    fun absolutePath(rel: String): String
    /** Lets the user choose a PDF; it is copied into app storage and reported back. */
    fun pickPdf(onPicked: (PickedFile) -> Unit)
    fun pickText(onText: (String) -> Unit)
    /** Several PDFs at once; onPicked is called once per file as each is copied in. */
    fun pickPdfs(onPicked: (PickedFile) -> Unit)
    /** A whole folder (and its sub-folders): every PDF in it is copied in, onPicked called once per file. */
    fun pickPdfFolder(onPicked: (PickedFile) -> Unit)
    fun pickAudio(onPicked: (PickedFile) -> Unit)
    /** Lets the user choose a SoundFont (.sf2); its bytes come back (read off the main thread if large). */
    fun pickSoundFont(onBytes: (String, ByteArray) -> Unit)
    /** Stores a chosen image and reports its stored path. */
    fun pickImage(onImage: (String) -> Unit)
    /** Camera on phones and tablets; an image chooser on Windows. */
    fun captureImage(onImage: (String) -> Unit)
    /** Builds a PDF from stored images (blocking; call off the main thread). Returns the page count. */
    fun imagesToPdf(images: List<String>, bw: Boolean, crop: Boolean, outRel: String): Int
    /** Share sheet on Android, Save dialog on Windows. */
    fun exportText(fileName: String, text: String)
    /** Shares stored files (rel path to suggested name), e.g. the PDFs of a song folder. */
    fun exportFiles(files: List<Pair<String, String>>)
    fun playPcm(samples: ShortArray, rate: Int)
    fun startLoop(samples: ShortArray, rate: Int)
    fun stopLoop()
    /** Starts the microphone. Returns false when it could not start (permission asked, try again). */
    fun startMic(onSamples: (ShortArray) -> Unit): Boolean
    fun stopMic()
    fun startRecording(rel: String): Boolean
    fun stopRecording()
}

val json = Json { ignoreUnknownKeys = true; prettyPrint = false; encodeDefaults = true }

fun newId(): String = (1..12).map { "0123456789abcdef".random() }.joinToString("")

class Library(private val platform: Platform, val dbName: String = "library") {
    private val dbFile = "$dbName.json"
    var data by mutableStateOf(LibraryData())
        private set
    private val annCache = HashMap<String, SnapshotStateList<Ann>>()

    init {
        platform.readText(dbFile)?.let { runCatching { data = json.decodeFromString<LibraryData>(it) } }
    }

    fun update(f: (LibraryData) -> LibraryData) {
        data = f(data)
        platform.writeText(dbFile, json.encodeToString(data))
    }

    fun replaceAll(d: LibraryData) = update { d }
    fun exportJson(): String = json.encodeToString(data)

    val settings get() = data.settings
    fun updateSettings(f: (Settings) -> Settings) = update { it.copy(settings = f(it.settings)) }

    fun book(id: String) = data.books.firstOrNull { it.id == id }
    fun song(id: String) = data.books.flatMap { it.songs }.firstOrNull { it.id == id }
    fun setlist(id: String) = data.setlists.firstOrNull { it.id == id }
    fun folder(id: String) = data.folders.firstOrNull { it.id == id }
    fun folderOf(songId: String) = data.folders.firstOrNull { songId in it.songIds }

    fun updateBook(id: String, f: (Book) -> Book) =
        update { d -> d.copy(books = d.books.map { if (it.id == id) f(it) else it }) }

    fun updateSong(songId: String, f: (Song) -> Song) =
        update { d -> d.copy(books = d.books.map { b -> b.copy(songs = b.songs.map { if (it.id == songId) f(it) else it }) }) }

    fun updateSetlist(id: String, f: (SetList) -> SetList) =
        update { d -> d.copy(setlists = d.setlists.map { if (it.id == id) f(it) else it }) }

    fun updateFolder(id: String, f: (SongFolder) -> SongFolder) =
        update { d -> d.copy(folders = d.folders.map { if (it.id == id) f(it) else it }) }

    fun addBook(name: String, file: String, pageCount: Int, fakebook: Boolean) {
        val id = newId()
        val songs = if (fakebook) emptyList() else listOf(Song(newId(), name, id, 0))
        update { it.copy(books = it.books + Book(id, name, file, pageCount, fakebook, 0, false, songs)) }
    }

    fun deleteBook(id: String) {
        val b = book(id) ?: return
        val ids = b.songs.map { it.id }.toSet()
        platform.deleteFile(b.file)
        platform.deleteFile("ann_$id.json")
        annCache.remove(id)
        update { d ->
            d.copy(
                books = d.books.filter { it.id != id },
                setlists = d.setlists.map { s -> s.copy(entries = s.entries.filter { it.songId !in ids }) },
                folders = d.folders.map { f -> f.copy(songIds = f.songIds.filter { it !in ids }) },
            )
        }
    }

    fun search(q: String): List<Song> {
        val n = normalize(q)
        if (n.isEmpty()) return emptyList()
        return data.books.flatMap { it.songs }.filter { normalize(it.title).contains(n) }
            .sortedBy { it.title.lowercase() }
    }

    // ---- annotations (stored per book) ----
    fun annotations(bookId: String): SnapshotStateList<Ann> = annCache.getOrPut(bookId) {
        val list = mutableStateListOf<Ann>()
        platform.readText("ann_$bookId.json")?.let { runCatching { list.addAll(json.decodeFromString<List<Ann>>(it)) } }
        list
    }

    fun saveAnnotations(bookId: String) {
        platform.writeText("ann_$bookId.json", json.encodeToString(annotations(bookId).toList()))
    }
}

fun normalize(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }
