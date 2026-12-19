import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.miraclebook.*
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.FileDialog
import java.awt.Frame
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import javax.sound.sampled.*
import javax.swing.JFileChooser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow

class DesktopPdfEngine(private val dir: File) : PdfEngine {
    private val docs = HashMap<String, PDDocument>()
    private val renderers = HashMap<String, PDFRenderer>()

    @Synchronized
    private fun doc(file: String): PDDocument = docs.getOrPut(file) { Loader.loadPDF(File(dir, file)) }

    @Synchronized
    override fun pageCount(file: String) = doc(file).numberOfPages

    @Synchronized
    override fun render(file: String, page: Int, widthPx: Int): ImageBitmap? {
        val d = doc(file)
        if (page !in 0 until d.numberOfPages) return null
        val r = renderers.getOrPut(file) { PDFRenderer(d) }
        val wPts = d.getPage(page).cropBox.width.coerceAtLeast(1f)
        val scale = (widthPx.coerceIn(100, 3000) / wPts)
        return r.renderImage(page, scale).toComposeImageBitmap()
    }

    @Synchronized
    override fun text(file: String, page: Int): String {
        val s = PDFTextStripper()
        s.sortByPosition = true
        s.startPage = page + 1
        s.endPage = page + 1
        return s.getText(doc(file))
    }

    // ---- OCR through Windows' built-in text recognition (no download needed) ----
    override val hasOcr = true
    private var ocrProc: Process? = null
    private var ocrIn: java.io.BufferedWriter? = null
    private var ocrOut: java.io.BufferedReader? = null
    private val script = """
[Console]::OutputEncoding = [Text.Encoding]::UTF8
${'$'}ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime
[void][Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
[void][Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics.Imaging,ContentType=WindowsRuntime]
[void][Windows.Storage.StorageFile,Windows.Storage,ContentType=WindowsRuntime]
${'$'}asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
function Await(${'$'}op, ${'$'}type) { ${'$'}t = ${'$'}asTask.MakeGenericMethod(${'$'}type).Invoke(${'$'}null, @(${'$'}op)); ${'$'}t.Wait(-1) | Out-Null; ${'$'}t.Result }
${'$'}engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages()
while ((${'$'}path = [Console]::In.ReadLine()) -ne ${'$'}null) {
  try {
    ${'$'}file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync(${'$'}path)) ([Windows.Storage.StorageFile])
    ${'$'}stream = Await (${'$'}file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
    ${'$'}dec = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync(${'$'}stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    ${'$'}bmp = Await (${'$'}dec.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    ${'$'}res = Await (${'$'}engine.RecognizeAsync(${'$'}bmp)) ([Windows.Media.Ocr.OcrResult])
    foreach (${'$'}l in ${'$'}res.Lines) { foreach (${'$'}w in ${'$'}l.Words) { ${'$'}r = ${'$'}w.BoundingRect; [Console]::Out.WriteLine(('{0}|{1}|{2}|{3}|{4}' -f [int]${'$'}r.X, [int]${'$'}r.Y, [int]${'$'}r.Width, [int]${'$'}r.Height, ${'$'}w.Text)) } }
  } catch { }
  [Console]::Out.WriteLine('<<<END>>>')
  [Console]::Out.Flush()
}
"""

    @Synchronized
    override fun ocrWords(file: String, page: Int): List<OcrWord> {
        val d = doc(file)
        if (page !in 0 until d.numberOfPages) return emptyList()
        val r = renderers.getOrPut(file) { PDFRenderer(d) }
        val wPts = d.getPage(page).cropBox.width.coerceAtLeast(1f)
        val img = r.renderImage(page, 1700f / wPts)
        val png = File(dir, "ocr_tmp.png")
        ImageIO.write(img, "png", png)
        if (ocrProc == null) {
            val ps1 = File(dir, "ocr.ps1")
            ps1.writeText(script, Charsets.UTF_8)
            val p = ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", ps1.absolutePath).redirectErrorStream(false).start()
            ocrProc = p
            ocrIn = p.outputStream.bufferedWriter(Charsets.UTF_8)
            ocrOut = p.inputStream.bufferedReader(Charsets.UTF_8)
            Runtime.getRuntime().addShutdownHook(Thread { runCatching { p.destroy() } })
        }
        ocrIn!!.write(png.absolutePath + "\n"); ocrIn!!.flush()
        val words = mutableListOf<OcrWord>()
        while (true) {
            val line = ocrOut!!.readLine() ?: break
            if (line == "<<<END>>>") break
            val p = line.split('|', limit = 5)
            if (p.size == 5) words += OcrWord(p[4], p[0].toIntOrNull() ?: 0, p[1].toIntOrNull() ?: 0, p[2].toIntOrNull() ?: 0, p[3].toIntOrNull() ?: 0)
        }
        return words
    }
}

/** Plays WAV/MP3 with speed and pitch changes (pitch via resampling, tempo via overlap-add time stretch). */
class DesktopAudioPlayer(private val root: File) : AudioPlayer {
    private var src = ShortArray(0)            // stereo interleaved, 44.1 kHz
    private var proc = ShortArray(0)
    private var speed = 1f
    private var pitch = 1f
    @Volatile private var posFrames = 0
    @Volatile private var playing = false
    @Volatile private var gen = 0
    private var line: SourceDataLine? = null
    private val lock = Any()

    override fun load(file: String): Boolean {
        release()
        return try {
            val raw = AudioSystem.getAudioInputStream(File(root, file))
            val base = raw.format
            val pcm = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, base.sampleRate.takeIf { it > 0 } ?: 44100f, 16, base.channels, base.channels * 2, base.sampleRate.takeIf { it > 0 } ?: 44100f, false)
            val dec = AudioSystem.getAudioInputStream(pcm, raw)
            val out = ByteArrayOutputStream()
            dec.copyTo(out)
            val b = out.toByteArray()
            val n = b.size / 2
            val s = ShortArray(n) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 255)).toShort() }
            val ch = pcm.channels
            val rate = pcm.sampleRate.toDouble()
            // to stereo 44.1k
            val frames = n / ch
            val ratio = rate / 44100.0
            val outFrames = (frames / ratio).toInt()
            val st = ShortArray(outFrames * 2)
            for (i in 0 until outFrames) {
                val p = (i * ratio).toInt().coerceAtMost(frames - 1)
                val l = s[p * ch]; val r = if (ch > 1) s[p * ch + 1] else l
                st[2 * i] = l; st[2 * i + 1] = r
            }
            src = st; posFrames = 0
            rebuild()
            true
        } catch (e: Throwable) { false }
    }

    private fun resample(x: ShortArray, factor: Double): ShortArray {
        if (abs(factor - 1.0) < 1e-4) return x
        val frames = x.size / 2
        val outFrames = (frames / factor).toInt()
        val o = ShortArray(outFrames * 2)
        for (j in 0 until outFrames) {
            val p = j * factor; val i = p.toInt(); val f = (p - i).toFloat()
            if (i + 1 >= frames) break
            for (c in 0..1) o[2 * j + c] = (x[2 * i + c] * (1 - f) + x[2 * (i + 1) + c] * f).toInt().toShort()
        }
        return o
    }

    private fun stretch(x: ShortArray, ratio: Double): ShortArray {
        if (abs(ratio - 1.0) < 1e-3) return x
        val frames = x.size / 2
        val frame = 2048; val hs = frame / 2; val tol = 300
        val ha = hs / ratio
        val outFrames = (frames * ratio).toInt()
        if (frames < frame * 3) return x
        val out = FloatArray(outFrames * 2 + frame * 2)
        val win = FloatArray(frame) { (0.5 - 0.5 * kotlin.math.cos(2 * PI * it / frame)).toFloat() }
        var prev = 0
        var k = 0
        while (k * hs + frame < outFrames) {
            val target = (k * ha).toInt()
            var best = target.coerceIn(0, frames - frame - 1)
            if (k > 0) {
                val natural = prev + hs
                var bestC = -Double.MAX_VALUE
                val lo = maxOf(0, target - tol); val hi = minOf(frames - frame - 1, target + tol)
                if (natural + hs < frames) {
                    var c = lo
                    while (c <= hi) {
                        var s = 0.0
                        var i = 0
                        while (i < hs) { s += x[2 * (natural + i)].toDouble() * x[2 * (c + i)]; i += 6 }
                        if (s > bestC) { bestC = s; best = c }
                        c += 3
                    }
                }
            }
            for (i in 0 until frame) {
                val o = (k * hs + i) * 2
                out[o] += x[2 * (best + i)] * win[i]
                out[o + 1] += x[2 * (best + i) + 1] * win[i]
            }
            prev = best
            k++
        }
        return ShortArray(outFrames * 2) { out[it].toInt().coerceIn(-32768, 32767).toShort() }
    }

    private fun rebuild() {
        val p = pitch.toDouble(); val s = speed.toDouble()
        val a = resample(src, p)               // duration / p
        proc = stretch(a, p / s)               // duration / s
    }

    private fun ensureLine() {
        if (line == null) {
            val l = AudioSystem.getSourceDataLine(AudioFormat(44100f, 16, 2, true, false))
            l.open(AudioFormat(44100f, 16, 2, true, false), 44100 * 4 / 4)
            line = l
        }
    }

    override fun play() {
        if (playing || proc.isEmpty()) return
        ensureLine()
        playing = true
        val my = ++gen
        line!!.start()
        Thread {
            val buf = ByteArray(8192)
            while (playing && my == gen) {
                val data = synchronized(lock) { proc }
                val frames = data.size / 2
                if (posFrames >= frames) { playing = false; break }
                val n = minOf(buf.size / 4, frames - posFrames)
                for (i in 0 until n * 2) {
                    val v = data[posFrames * 2 + i].toInt()
                    buf[2 * i] = v.toByte(); buf[2 * i + 1] = (v shr 8).toByte()
                }
                line!!.write(buf, 0, n * 4)
                posFrames += n
            }
            if (my == gen) { playing = false; runCatching { line?.drain() } }
        }.start()
    }

    override fun pause() { playing = false; gen++; runCatching { line?.stop(); line?.flush() } }
    override fun seek(ms: Long) { posFrames = (ms * 44100 / 1000).toInt().coerceIn(0, maxOf(0, proc.size / 2)); runCatching { line?.flush() } }
    override fun positionMs() = posFrames * 1000L / 44100
    override fun durationMs() = proc.size / 2 * 1000L / 44100
    override fun isPlaying() = playing
    private fun reprocess() {
        val frac = if (proc.isNotEmpty()) posFrames.toDouble() / (proc.size / 2) else 0.0
        val was = playing
        if (was) pause()
        synchronized(lock) { rebuild() }
        posFrames = (frac * (proc.size / 2)).toInt()
        if (was) play()
    }
    override fun setSpeed(f: Float) { speed = f; if (src.isNotEmpty()) Thread { reprocess() }.start() }
    override fun setPitchSemitones(s: Float) { pitch = 2.0.pow(s / 12.0).toFloat(); if (src.isNotEmpty()) Thread { reprocess() }.start() }
    override fun release() { playing = false; gen++; runCatching { line?.close() }; line = null; src = ShortArray(0); proc = ShortArray(0); posFrames = 0 }
}

class DesktopPlatform : Platform {
    private val root = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "MiracleBook").also { for (d in listOf("pdfs", "audio", "scans")) File(it, d).mkdirs() }
    override val name = "Windows"
    override val pdf = DesktopPdfEngine(root)
    override val player: AudioPlayer = DesktopAudioPlayer(root)

    private fun choose(title: String, ext: List<String>): File? {
        val d = FileDialog(null as Frame?, title, FileDialog.LOAD)
        d.setFilenameFilter { _, n -> ext.any { n.lowercase().endsWith(it) } }
        d.isVisible = true
        val f = d.file ?: return null
        return File(d.directory, f)
    }

    override fun readText(rel: String) = File(root, rel).takeIf { it.exists() }?.readText()
    override fun writeText(rel: String, text: String) { File(root, rel).writeText(text) }
    override fun deleteFile(rel: String) { File(root, rel).delete() }
    override fun absolutePath(rel: String) = File(root, rel).absolutePath
    override fun pickPdf(onPicked: (PickedFile) -> Unit) {
        val src = choose("Choose a PDF", listOf(".pdf")) ?: return
        val rel = "pdfs/${newId()}.pdf"
        src.copyTo(File(root, rel), overwrite = true)
        onPicked(PickedFile(src.name, rel))
    }
    private fun copyPdfs(files: List<File>, onPicked: (PickedFile) -> Unit) {
        Thread {
            for (src in files) {
                val rel = "pdfs/${newId()}.pdf"
                runCatching { src.copyTo(File(root, rel), overwrite = true) }.onSuccess {
                    javax.swing.SwingUtilities.invokeLater { onPicked(PickedFile(src.name, rel)) }
                }
            }
        }.start()
    }
    override fun pickPdfs(onPicked: (PickedFile) -> Unit) {
        val d = FileDialog(null as Frame?, "Choose one or more PDFs (Ctrl/Shift-click for many)", FileDialog.LOAD)
        d.isMultipleMode = true
        d.setFilenameFilter { _, n -> n.lowercase().endsWith(".pdf") }
        d.isVisible = true
        copyPdfs(d.files.filter { it.name.lowercase().endsWith(".pdf") }, onPicked)
    }
    override fun pickPdfFolder(onPicked: (PickedFile) -> Unit) {
        val c = javax.swing.JFileChooser()
        c.dialogTitle = "Choose a folder of PDFs (sub-folders are included)"
        c.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        if (c.showOpenDialog(null) != javax.swing.JFileChooser.APPROVE_OPTION) return
        val pdfs = c.selectedFile.walkTopDown().filter { it.isFile && it.name.lowercase().endsWith(".pdf") }.sortedBy { it.name.lowercase() }.toList()
        copyPdfs(pdfs, onPicked)
    }
    override fun pickText(onText: (String) -> Unit) {
        val src = choose("Choose a CSV, JSON or text file", listOf(".csv", ".txt", ".tsv", ".json")) ?: return
        onText(src.readText())
    }
    override fun pickAudio(onPicked: (PickedFile) -> Unit) {
        val src = choose("Choose an audio file", listOf(".wav", ".mp3", ".aif", ".aiff", ".au", ".m4a", ".ogg", ".flac")) ?: return
        val rel = "audio/${newId()}.${src.extension}"
        src.copyTo(File(root, rel), overwrite = true)
        onPicked(PickedFile(src.name, rel))
    }
    override fun pickSoundFont(onBytes: (String, ByteArray) -> Unit) {
        val src = choose("Choose a SoundFont", listOf(".sf2")) ?: return
        onBytes(src.name, src.readBytes())
    }
    override fun pickImage(onImage: (String) -> Unit) {
        val src = choose("Choose a page image", listOf(".jpg", ".jpeg", ".png", ".bmp", ".gif")) ?: return
        val rel = "scans/${newId()}.${src.extension}"
        src.copyTo(File(root, rel), overwrite = true)
        onImage(rel)
    }
    override fun captureImage(onImage: (String) -> Unit) = pickImage(onImage)

    override fun imagesToPdf(images: List<String>, bw: Boolean, crop: Boolean, outRel: String): Int {
        val doc = PDDocument()
        var n = 0
        for (rel in images) {
            val img = runCatching { ImageIO.read(File(root, rel)) }.getOrNull() ?: continue
            val w = img.width; val h = img.height
            val px = IntArray(w * h)
            img.getRGB(0, 0, w, h, px, 0, w)
            val (res, nw, nh) = ScanFilter.process(px, w, h, bw, crop)
            val out = BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB)
            out.setRGB(0, 0, nw, nh, res, 0, nw)
            val pw = 595f; val ph = nh * 595f / nw
            val page = PDPage(PDRectangle(pw, ph))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { it.drawImage(LosslessFactory.createFromImage(doc, out), 0f, 0f, pw, ph) }
            n++
        }
        if (n > 0) doc.save(File(root, outRel))
        doc.close()
        return n
    }

    override fun exportText(fileName: String, text: String) {
        val d = FileDialog(null as Frame?, "Save $fileName", FileDialog.SAVE)
        d.file = fileName
        d.isVisible = true
        val f = d.file ?: return
        File(d.directory, f).writeText(text)
    }

    override fun exportFiles(files: List<Pair<String, String>>) {
        val c = JFileChooser().apply { dialogTitle = "Choose a folder to copy the PDFs into"; fileSelectionMode = JFileChooser.DIRECTORIES_ONLY }
        if (c.showSaveDialog(null) != JFileChooser.APPROVE_OPTION) return
        for ((rel, name) in files) File(root, rel).copyTo(File(c.selectedFile, name.replace(Regex("[\\\\/:*?\"<>|]"), "_")), overwrite = true)
    }

    // ---- sound ----
    private val fmt = AudioFormat(44100f, 16, 1, true, false)
    private fun bytes(s: ShortArray) = ByteArray(s.size * 2).also { for (i in s.indices) { it[2 * i] = s[i].toByte(); it[2 * i + 1] = (s[i].toInt() shr 8).toByte() } }

    override fun playPcm(samples: ShortArray, rate: Int) {
        Thread {
            runCatching {
                val l = AudioSystem.getSourceDataLine(fmt)
                l.open(fmt); l.start()
                val b = bytes(samples)
                l.write(b, 0, b.size)
                l.drain(); l.close()
            }
        }.start()
    }

    @Volatile private var loopOn = false
    private var loopLine: SourceDataLine? = null
    override fun startLoop(samples: ShortArray, rate: Int) {
        stopLoop()
        loopOn = true
        Thread {
            runCatching {
                val l = AudioSystem.getSourceDataLine(fmt)
                l.open(fmt, 8820); l.start(); loopLine = l
                val b = bytes(samples)
                while (loopOn) l.write(b, 0, b.size)
                l.stop(); l.flush(); l.close()
            }
        }.start()
    }
    override fun stopLoop() { loopOn = false; runCatching { loopLine?.stop(); loopLine?.flush() }; loopLine = null }

    @Volatile private var micOn = false
    private var micLine: TargetDataLine? = null
    override fun startMic(onSamples: (ShortArray) -> Unit): Boolean {
        stopMic()
        return try {
            val l = AudioSystem.getTargetDataLine(fmt)
            l.open(fmt); l.start(); micLine = l; micOn = true
            Thread {
                val b = ByteArray(8192)
                while (micOn) {
                    var got = 0
                    while (got < b.size && micOn) { val r = l.read(b, got, b.size - got); if (r <= 0) break; got += r }
                    if (got == b.size) onSamples(ShortArray(4096) { ((b[2 * it + 1].toInt() shl 8) or (b[2 * it].toInt() and 255)).toShort() })
                }
            }.start()
            true
        } catch (e: Exception) { false }
    }
    override fun stopMic() { micOn = false; runCatching { micLine?.stop(); micLine?.close() }; micLine = null }

    private var recLine: TargetDataLine? = null
    override fun startRecording(rel: String): Boolean = try {
        val l = AudioSystem.getTargetDataLine(fmt)
        l.open(fmt); l.start(); recLine = l
        Thread { runCatching { AudioSystem.write(AudioInputStream(l), AudioFileFormat.Type.WAVE, File(root, rel)) } }.start()
        true
    } catch (e: Exception) { false }
    override fun stopRecording() { runCatching { recLine?.stop(); recLine?.close() }; recLine = null }
}

/** Developer helper: writes a small fake "fakebook" PDF (contents pages + chart pages) for testing the indexer. */
fun makeTestPdf(path: String) {
    val titles = listOf(
        "Autumn Leaves", "Blue Bossa", "Take the A Train", "All of Me", "500 Miles High", "Summertime", "Satin Doll", "So What",
        "Footprints", "Cherokee", "Girl from Ipanema", "My Funny Valentine", "Stella by Starlight", "Body and Soul", "Round Midnight",
        "Misty", "Yesterdays", "Well You Needn't", "Night and Day", "Ain't Misbehavin'", "Alone Together", "Beautiful Love",
        "Caravan", "Days of Wine and Roses", "Fly Me to the Moon", "Georgia on My Mind", "Honeysuckle Rose", "I Got Rhythm",
        "Just Friends", "Lady Bird", "Moonlight in Vermont", "Nardis", "On Green Dolphin Street", "Perdido", "Recorda Me",
        "Solar", "Tune Up", "Undecided", "Valse Hot", "Wave",
    )
    val doc = PDDocument()
    val font = org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA)
    val bold = org.apache.pdfbox.pdmodel.font.PDType1Font(org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA_BOLD)
    fun page(draw: (PDPageContentStream) -> Unit) {
        val p = PDPage(PDRectangle.LETTER); doc.addPage(p)
        PDPageContentStream(doc, p).use(draw)
    }
    page { c -> c.beginText(); c.setFont(bold, 36f); c.newLineAtOffset(120f, 400f); c.showText("TEST FAKEBOOK"); c.endText() }
    val perPage = 20
    for (tp in 0 until 2) page { c ->
        c.beginText(); c.setFont(bold, 18f); c.newLineAtOffset(60f, 740f); c.showText("CONTENTS"); c.endText()
        for (i in 0 until perPage) {
            val idx = tp * perPage + i
            c.beginText(); c.setFont(font, 12f); c.newLineAtOffset(60f, 700f - i * 28f)
            c.showText("${titles[idx]} ........ ${idx + 1}"); c.endText()
        }
    }
    for (i in titles.indices) page { c ->
        c.beginText(); c.setFont(bold, 22f); c.newLineAtOffset(60f, 730f); c.showText(titles[i]); c.endText()
        for (s in 0 until 6) for (l in 0 until 5) {
            c.moveTo(60f, 650f - s * 90f - l * 7f); c.lineTo(550f, 650f - s * 90f - l * 7f); c.stroke()
        }
        c.beginText(); c.setFont(font, 11f); c.newLineAtOffset(300f, 30f); c.showText("${i + 1}"); c.endText()
    }
    doc.save(File(path)); doc.close()
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--make-test-pdf") { makeTestPdf(args[1]); return }
    if (args.firstOrNull() == "--ocr-dump") {
        val f = File(args[1].let { if (it.startsWith("@")) File(it.substring(1)).readLines().first() else it }); val eng = DesktopPdfEngine(f.parentFile)
        for (p in args.drop(2).map { it.toInt() }) {
            val t0 = System.currentTimeMillis()
            val t = eng.ocr(f.name, p)
            println("PAGE $p (${(System.currentTimeMillis() - t0)} ms, ${t.length} chars)\n" + t.lines().take(25).joinToString("\n") + "\n-----")
        }
        return
    }
    if (args.firstOrNull() == "--test-index") {
        val paths = args.drop(1).flatMap { a -> if (a.startsWith("@")) File(a.substring(1)).readLines().filter { it.isNotBlank() } else listOf(a) }
        for (path in paths) {
            val f = File(path)
            val t0 = System.currentTimeMillis()
            try {
                val eng = DesktopPdfEngine(f.parentFile)
                val n = eng.pageCount(f.name)
                val res = IndexParser.autoIndex(eng, f.name, n)
                val toc = res.entries; val off = res.offset
                val reader = PageReader(eng, f.name)
                val ok = if (off != null) toc.take(40).count { e ->
                    val p = e.printed - 1 + off
                    p in 0 until n && normalize(reader.text(p)).contains(normalize(e.title))
                } else 0
                println("RESULT ${f.name}: pages=$n scanned=${res.scanned} toc=${toc.size} offset=$off verified=$ok/${minOf(40, toc.size)} ${(System.currentTimeMillis() - t0) / 1000}s first=${toc.take(4).map { it.title + "@" + it.printed }}")
            } catch (e: Throwable) { println("RESULT ${f.name}: ERROR ${e.javaClass.simpleName} ${e.message}") }
        }
        return
    }
    runApp()
}

fun runApp() = application {
    val platform = remember { DesktopPlatform() }
    Window(onCloseRequest = ::exitApplication, title = "MiracleBook", state = rememberWindowState(width = 1100.dp, height = 800.dp)) {
        App(platform)
    }
}
