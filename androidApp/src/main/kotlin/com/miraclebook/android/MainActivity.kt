package com.miraclebook.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.ExifInterface
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.miraclebook.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import kotlin.math.pow

class AndroidPdfEngine(private val dir: File) : PdfEngine {
    private class Handle(val pfd: ParcelFileDescriptor, val renderer: PdfRenderer)
    private val handles = HashMap<String, Handle>()
    private val docs = HashMap<String, PDDocument>()

    @Synchronized
    private fun handle(file: String): Handle = handles.getOrPut(file) {
        val pfd = ParcelFileDescriptor.open(File(dir, file), ParcelFileDescriptor.MODE_READ_ONLY)
        Handle(pfd, PdfRenderer(pfd))
    }

    @Synchronized
    override fun pageCount(file: String): Int = handle(file).renderer.pageCount

    @Synchronized
    override fun render(file: String, page: Int, widthPx: Int): ImageBitmap? {
        val r = handle(file).renderer
        if (page !in 0 until r.pageCount) return null
        r.openPage(page).use { p ->
            val w = widthPx.coerceIn(100, 2600)
            val h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp.asImageBitmap()
        }
    }

    override val hasOcr = true
    private val recognizer by lazy { com.google.mlkit.vision.text.TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun ocrWords(file: String, page: Int): List<OcrWord> {
        val bmp: Bitmap = synchronized(this) {
            val r = handle(file).renderer
            if (page !in 0 until r.pageCount) return emptyList()
            r.openPage(page).use { p ->
                val w = 1700
                val h = (w.toFloat() * p.height / p.width).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    p.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
        val res = com.google.android.gms.tasks.Tasks.await(recognizer.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)))
        bmp.recycle()
        return res.textBlocks.flatMap { it.lines }.flatMap { it.elements }.mapNotNull { e ->
            e.boundingBox?.let { b -> OcrWord(e.text, b.left, b.top, b.width(), b.height()) }
        }
    }

    @Synchronized
    override fun text(file: String, page: Int): String {
        val doc = docs.getOrPut(file) { PDDocument.load(File(dir, file)) }
        val s = PDFTextStripper()
        s.sortByPosition = true
        s.startPage = page + 1
        s.endPage = page + 1
        return s.getText(doc)
    }
}

class AndroidAudioPlayer(private val root: File) : AudioPlayer {
    private var mp: MediaPlayer? = null
    private var speed = 1f
    private var pitch = 1f
    override fun load(file: String): Boolean {
        release()
        return try {
            val m = MediaPlayer()
            m.setDataSource(File(root, file).absolutePath)
            m.prepare()
            mp = m
            true
        } catch (e: Exception) { false }
    }
    private fun applyParams() {
        val m = mp ?: return
        runCatching {
            val was = m.isPlaying
            m.playbackParams = m.playbackParams.setSpeed(speed).setPitch(pitch)
            if (!was && m.isPlaying) m.pause()
        }
    }
    override fun play() { mp?.start(); applyParams() }
    override fun pause() { runCatching { mp?.pause() } }
    override fun seek(ms: Long) { mp?.seekTo(ms.toInt()) }
    override fun positionMs() = runCatching { mp?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
    override fun durationMs() = runCatching { mp?.duration?.toLong() ?: 0L }.getOrDefault(0L)
    override fun isPlaying() = runCatching { mp?.isPlaying == true }.getOrDefault(false)
    override fun setSpeed(f: Float) { speed = f; applyParams() }
    override fun setPitchSemitones(s: Float) { pitch = 2.0.pow(s / 12.0).toFloat(); applyParams() }
    override fun release() { runCatching { mp?.release() }; mp = null }
}

class AndroidPlatform(private val act: ComponentActivity) : Platform {
    private val root = File(act.filesDir, "miraclebook").also { for (d in listOf("pdfs", "audio", "scans")) File(it, d).mkdirs() }
    private val handler = Handler(Looper.getMainLooper())
    override val name = "Android"
    override val pdf = AndroidPdfEngine(root)
    override val player: AudioPlayer = AndroidAudioPlayer(root)

    private var onPdf: ((PickedFile) -> Unit)? = null
    private var onTxt: ((String) -> Unit)? = null
    private var onAudio: ((PickedFile) -> Unit)? = null
    private var onImg: ((String) -> Unit)? = null
    private var camRel: String = ""

    private fun copyIn(uri: Uri, rel: String) {
        act.contentResolver.openInputStream(uri)?.use { i -> File(root, rel).outputStream().use { o -> i.copyTo(o) } }
    }

    private val pdfLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Thread {
            val name = displayName(uri)
            val rel = "pdfs/${newId()}.pdf"
            copyIn(uri, rel)
            act.runOnUiThread { onPdf?.invoke(PickedFile(name, rel)) }
        }.start()
    }
    private val txtLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onTxt?.invoke(act.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: "")
    }
    private val audioLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Thread {
            val name = displayName(uri)
            val ext = name.substringAfterLast('.', "m4a").take(5)
            val rel = "audio/${newId()}.$ext"
            copyIn(uri, rel)
            act.runOnUiThread { onAudio?.invoke(PickedFile(name, rel)) }
        }.start()
    }
    private val imgLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Thread {
            val rel = "scans/${newId()}.jpg"
            copyIn(uri, rel)
            act.runOnUiThread { onImg?.invoke(rel) }
        }.start()
    }
    private val camLauncher = act.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) onImg?.invoke(camRel) else File(root, camRel).delete()
    }
    private var onSf: ((String, ByteArray) -> Unit)? = null
    private val sfLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) Thread {
            val name = displayName(uri)
            val bytes = act.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
            act.runOnUiThread { onSf?.invoke(name, bytes) }
        }.start()
    }
    override fun pickSoundFont(onBytes: (String, ByteArray) -> Unit) { onSf = onBytes; sfLauncher.launch(arrayOf("*/*")) }
    private val permLauncher = act.registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private fun displayName(uri: Uri): String =
        act.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && i >= 0) c.getString(i) else null
        } ?: "Imported file"

    private fun hasMic() = ContextCompat.checkSelfPermission(act, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun readText(rel: String): String? = File(root, rel).takeIf { it.exists() }?.readText()
    override fun writeText(rel: String, text: String) { File(root, rel).writeText(text) }
    override fun deleteFile(rel: String) { File(root, rel).delete() }
    override fun absolutePath(rel: String) = File(root, rel).absolutePath
    private val pdfsLauncher = act.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) Thread {
            for (uri in uris) importUri(uri)
        }.start()
    }
    private val folderLauncher = act.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) Thread {
            fun walk(d: androidx.documentfile.provider.DocumentFile) {
                for (f in d.listFiles().sortedBy { it.name?.lowercase() ?: "" }) {
                    if (f.isDirectory) walk(f)
                    else if ((f.name ?: "").lowercase().endsWith(".pdf")) importUri(f.uri, f.name)
                }
            }
            androidx.documentfile.provider.DocumentFile.fromTreeUri(act, tree)?.let { walk(it) }
        }.start()
    }
    private fun importUri(uri: Uri, nameHint: String? = null) {
        val name = nameHint ?: displayName(uri)
        val rel = "pdfs/${newId()}.pdf"
        runCatching { copyIn(uri, rel) }.onSuccess { act.runOnUiThread { onPdf?.invoke(PickedFile(name, rel)) } }
    }
    override fun pickPdfs(onPicked: (PickedFile) -> Unit) { onPdf = onPicked; pdfsLauncher.launch(arrayOf("application/pdf")) }
    override fun pickPdfFolder(onPicked: (PickedFile) -> Unit) { onPdf = onPicked; folderLauncher.launch(null) }
    override fun pickPdf(onPicked: (PickedFile) -> Unit) { onPdf = onPicked; pdfLauncher.launch(arrayOf("application/pdf")) }
    override fun pickText(onText: (String) -> Unit) { onTxt = onText; txtLauncher.launch(arrayOf("text/*", "application/json", "application/csv", "application/octet-stream")) }
    override fun pickAudio(onPicked: (PickedFile) -> Unit) { onAudio = onPicked; audioLauncher.launch(arrayOf("audio/*")) }
    override fun pickImage(onImage: (String) -> Unit) { onImg = onImage; imgLauncher.launch(arrayOf("image/*")) }
    override fun captureImage(onImage: (String) -> Unit) {
        onImg = onImage
        camRel = "scans/${newId()}.jpg"
        val f = File(root, camRel)
        val uri = FileProvider.getUriForFile(act, "com.miraclebook.app.fileprovider", f)
        camLauncher.launch(uri)
    }

    override fun imagesToPdf(images: List<String>, bw: Boolean, crop: Boolean, outRel: String): Int {
        val doc = PdfDocument()
        var n = 0
        for (rel in images) {
            val f = File(root, rel)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2600) sample *= 2
            var bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: continue
            val rot = when (ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
            if (rot != 0f) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot) }, true)
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val (res, w, h) = ScanFilter.process(px, bmp.width, bmp.height, bw, crop)
            val out = Bitmap.createBitmap(res, w, h, Bitmap.Config.ARGB_8888)
            val pw = 595; val ph = (h * 595f / w).toInt().coerceAtLeast(1)
            val page = doc.startPage(PdfDocument.PageInfo.Builder(pw, ph, ++n).create())
            page.canvas.drawBitmap(out, null, RectF(0f, 0f, pw.toFloat(), ph.toFloat()), null)
            doc.finishPage(page)
        }
        if (n == 0) return 0
        File(root, outRel).outputStream().use { doc.writeTo(it) }
        doc.close()
        return n
    }

    private fun shareDir() = File(act.cacheDir, "share").also { it.mkdirs() }
    private fun uriFor(f: File) = FileProvider.getUriForFile(act, "com.miraclebook.app.fileprovider", f)

    override fun exportText(fileName: String, text: String) {
        val f = File(shareDir(), fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
        f.writeText(text)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = if (fileName.endsWith(".json")) "application/json" else "text/plain"
            putExtra(Intent.EXTRA_STREAM, uriFor(f))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        act.startActivity(Intent.createChooser(i, "Share $fileName"))
    }

    override fun exportFiles(files: List<Pair<String, String>>) {
        val uris = ArrayList<Uri>()
        for ((rel, name) in files) {
            val f = File(shareDir(), name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
            File(root, rel).copyTo(f, overwrite = true)
            uris += uriFor(f)
        }
        if (uris.isEmpty()) return
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        act.startActivity(Intent.createChooser(i, "Share parts"))
    }

    // ---- sound out ----
    private fun track(samples: ShortArray, rate: Int): AudioTrack {
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(samples.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(samples, 0, samples.size)
        return t
    }

    override fun playPcm(samples: ShortArray, rate: Int) {
        val t = track(samples, rate)
        t.play()
        handler.postDelayed({ runCatching { t.release() } }, samples.size * 1000L / rate + 300)
    }

    private var loopTrack: AudioTrack? = null
    override fun startLoop(samples: ShortArray, rate: Int) {
        stopLoop()
        val t = track(samples, rate)
        t.setLoopPoints(0, samples.size, -1)
        t.play()
        loopTrack = t
    }
    override fun stopLoop() { runCatching { loopTrack?.stop(); loopTrack?.release() }; loopTrack = null }

    // ---- microphone ----
    private var rec: AudioRecord? = null
    @Volatile private var micOn = false
    override fun startMic(onSamples: (ShortArray) -> Unit): Boolean {
        if (!hasMic()) { permLauncher.launch(Manifest.permission.RECORD_AUDIO); return false }
        stopMic()
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16384))
        if (r.state != AudioRecord.STATE_INITIALIZED) return false
        rec = r; micOn = true; r.startRecording()
        Thread {
            val buf = ShortArray(4096)
            while (micOn) {
                var got = 0
                while (got < buf.size && micOn) { val n = r.read(buf, got, buf.size - got); if (n <= 0) break; got += n }
                if (got == buf.size) { val copy = buf.copyOf(); handler.post { if (micOn) onSamples(copy) } }
            }
        }.start()
        return true
    }
    override fun stopMic() { micOn = false; runCatching { rec?.stop(); rec?.release() }; rec = null }

    private var recorder: MediaRecorder? = null
    override fun startRecording(rel: String): Boolean {
        if (!hasMic()) { permLauncher.launch(Manifest.permission.RECORD_AUDIO); return false }
        return try {
            val r = MediaRecorder(act)
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setOutputFile(File(root, rel).absolutePath)
            r.prepare(); r.start()
            recorder = r
            true
        } catch (e: Exception) { false }
    }
    override fun stopRecording() { runCatching { recorder?.stop(); recorder?.release() }; recorder = null }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        val platform = AndroidPlatform(this)
        setContent { App(platform) }
    }
}
