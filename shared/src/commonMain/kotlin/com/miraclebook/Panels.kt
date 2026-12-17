package com.miraclebook

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Metronome with its own volume, per-song tempo, accent and count-in. */
@Composable
fun MetronomePanel(lib: Library, platform: Platform, song: Song, running: Boolean, onRunning: (Boolean) -> Unit) {
    var bpm by remember(song.id) { mutableStateOf(if (song.bpm > 0) song.bpm else 100) }
    var beats by remember(song.id) { mutableStateOf(song.beats) }
    var vol by remember { mutableStateOf(lib.settings.metroVolume) }

    fun restart() {
        platform.stopLoop()
        if (running) platform.startLoop(barPcm(bpm, beats, vol), RATE)
    }
    DisposableEffect(Unit) { onDispose { platform.stopLoop() } }
    LaunchedEffect(running, bpm, beats, vol) { restart() }

    Column(Modifier.padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = { onRunning(!running) }) { Text(if (running) "Stop" else "Start") }
            OutlinedButton(onClick = { bpm = (bpm - 5).coerceAtLeast(20) }) { Text("-5") }
            OutlinedButton(onClick = { bpm = (bpm - 1).coerceAtLeast(20) }) { Text("-") }
            Text("$bpm BPM", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp))
            OutlinedButton(onClick = { bpm = (bpm + 1).coerceAtMost(300) }) { Text("+") }
            OutlinedButton(onClick = { bpm = (bpm + 5).coerceAtMost(300) }) { Text("+5") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Beats")
            OutlinedButton(onClick = { beats = (beats - 1).coerceAtLeast(1) }) { Text("-") }
            Text("$beats")
            OutlinedButton(onClick = { beats = (beats + 1).coerceAtMost(12) }) { Text("+") }
            Text("Volume")
            Slider(vol, { vol = it; lib.updateSettings { s -> s.copy(metroVolume = it) } }, valueRange = 0.05f..1f, modifier = Modifier.width(140.dp))
            TextButton(onClick = { lib.updateSong(song.id) { it.copy(bpm = bpm, beats = beats) } }) { Text("Save for this song") }
        }
    }
}

/** Attach recordings, play with speed/pitch changes, record yourself. */
@Composable
fun AudioPanel(lib: Library, platform: Platform, song: Song, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val p = platform.player
    var current by remember { mutableStateOf<AudioRef?>(null) }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableStateOf(0L) }
    var dur by remember { mutableStateOf(0L) }
    var speed by remember { mutableStateOf(lib.settings.playSpeed) }
    var semis by remember { mutableStateOf(0f) }
    var recording by remember { mutableStateOf(false) }
    var recFile by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    val live = lib.song(song.id) ?: song

    DisposableEffect(Unit) { onDispose { p.release(); if (recording) platform.stopRecording() } }
    LaunchedEffect(playing) {
        while (playing) { pos = p.positionMs(); dur = p.durationMs(); if (!p.isPlaying()) playing = false; delay(250) }
    }
    fun open(a: AudioRef) {
        p.release()
        if (p.load(a.file)) { current = a; dur = p.durationMs(); pos = 0; p.setSpeed(speed); p.setPitchSemitones(semis); msg = "" }
        else msg = "Could not open ${a.name} (format not supported on this device)"
    }

    Column(Modifier.padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Audio", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            OutlinedButton(onClick = {
                platform.pickAudio { f -> lib.updateSong(song.id) { it.copy(audio = it.audio + AudioRef(f.displayName, f.file)) } }
            }) { Text("Attach file") }
            OutlinedButton(onClick = {
                if (!recording) {
                    val rel = "audio/rec_${newId()}.${if (platform.name == "Android") "m4a" else "wav"}"
                    if (platform.startRecording(rel)) { recording = true; recFile = rel; msg = "Recording..." } else msg = "Could not start the microphone (allow permission, then try again)"
                } else {
                    platform.stopRecording(); recording = false; msg = "Saved"
                    lib.updateSong(song.id) { it.copy(audio = it.audio + AudioRef("Recording ${it.audio.size + 1}", recFile)) }
                }
            }) { Text(if (recording) "Stop recording" else "Record") }
            TextButton(onClick = onClose) { Text("Close") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            live.audio.forEach { a ->
                FilterChip(selected = current == a, onClick = { open(a) }, label = { Text(a.name, maxLines = 1) })
                TextButton(onClick = {
                    if (current == a) { p.release(); current = null; playing = false }
                    platform.deleteFile(a.file)
                    lib.updateSong(song.id) { it.copy(audio = it.audio.filter { x -> x != a }) }
                }) { Text("x") }
            }
            if (live.audio.isEmpty()) Text("No recordings yet. Attach a file or record yourself.")
        }
        if (current != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = {
                    if (p.isPlaying()) { p.pause(); playing = false }
                    else {
                        val go = {
                            p.play(); playing = true
                        }
                        if (lib.settings.countIn && pos == 0L) {
                            val bpm = if (song.bpm > 0) song.bpm else 100
                            scope.launch {
                                platform.playPcm(barPcm(bpm, song.beats, lib.settings.metroVolume), RATE)
                                delay((60000L / bpm) * song.beats)
                                go()
                            }
                        } else go()
                    }
                }) { Text(if (playing) "Pause" else "Play") }
                OutlinedButton(onClick = { p.seek(0); pos = 0 }) { Text("Start") }
                Slider(
                    value = if (dur > 0) pos.toFloat() / dur else 0f,
                    onValueChange = { v -> p.seek((v * dur).toLong()); pos = (v * dur).toLong() },
                    modifier = Modifier.weight(1f),
                )
                Text("${pos / 60000}:${((pos / 1000) % 60).toString().padStart(2, '0')}")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Speed ${(speed * 100).toInt()}%")
                Slider(speed, { speed = it; p.setSpeed(it); lib.updateSettings { s -> s.copy(playSpeed = it) } }, valueRange = 0.5f..1.5f, modifier = Modifier.width(160.dp))
                Text("Pitch ${if (semis > 0) "+" else ""}${semis.toInt()}")
                Slider(semis, { semis = it.toInt().toFloat(); p.setPitchSemitones(semis) }, valueRange = -6f..6f, steps = 11, modifier = Modifier.width(160.dp))
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }
}

/** Chromatic tuner using the microphone. */
@Composable
fun TunerPanel(lib: Library, platform: Platform, onClose: () -> Unit) {
    var reading by remember { mutableStateOf<NoteReading?>(null) }
    var msg by remember { mutableStateOf("Tap Start and play a note") }
    var on by remember { mutableStateOf(false) }
    val a4 = lib.settings.a4
    DisposableEffect(Unit) { onDispose { platform.stopMic() } }
    Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tuner  A=$a4", style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { lib.updateSettings { it.copy(a4 = (it.a4 - 1).coerceAtLeast(400)) } }) { Text("-") }
            OutlinedButton(onClick = { lib.updateSettings { it.copy(a4 = (it.a4 + 1).coerceAtMost(480)) } }) { Text("+") }
            Button(onClick = {
                if (on) { platform.stopMic(); on = false; msg = "Stopped" }
                else {
                    on = platform.startMic { buf -> reading = detectPitch(buf, lib.settings.a4) }
                    msg = if (on) "Listening..." else "Allow microphone access, then tap Start again"
                }
            }) { Text(if (on) "Stop" else "Start") }
            TextButton(onClick = onClose) { Text("Close") }
        }
        val r = reading
        if (r != null && on) {
            Text(r.name, fontSize = 48.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.width(240.dp).height(18.dp).border(1.dp, Color.Gray)) {
                Box(Modifier.align(Alignment.Center).width(2.dp).fillMaxHeight().background(Color.Gray))
                val off = (r.cents.coerceIn(-50, 50) / 50f)
                Box(
                    Modifier.align(Alignment.Center).offset(x = (off * 112).dp).width(14.dp).fillMaxHeight()
                        .background(if (kotlin.math.abs(r.cents) <= 5) Color(0xFF2E7D32) else Color(0xFFD32F2F)),
                )
            }
            Text("${if (r.cents > 0) "+" else ""}${r.cents} cents  ·  ${"%.1f".format(r.hz)} Hz")
        } else Text(msg)
    }
}

/** On-screen keyboard with built-in synthesized sounds. */
@Composable
fun PianoPanel(lib: Library, platform: Platform, onClose: () -> Unit) {
    var preset by remember { mutableStateOf(1) }
    var octave by remember { mutableStateOf(3) }
    val cache = remember { HashMap<Pair<Int, Int>, ShortArray>() }
    val scope = rememberCoroutineScope()
    var sf by remember { mutableStateOf<List<Sf2Sample>>(emptyList()) }
    var sfMsg by remember { mutableStateOf("") }
    fun play(m: Int) {
        scope.launch {
            val pcm = withContext(Dispatchers.Default) {
                cache.getOrPut(preset to m) {
                    if (preset >= PRESETS.size) sf.getOrNull(preset - PRESETS.size)?.let { Sf2.render(it, m) } ?: ShortArray(0)
                    else synthNote(midiFreq(m, lib.settings.a4), preset)
                }
            }
            if (pcm.isNotEmpty()) platform.playPcm(pcm, RATE)
        }
    }
    val base = 12 * (octave + 1)
    val white = listOf(0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23)
    val blackAfter = mapOf(0 to 1, 2 to 3, 5 to 6, 7 to 8, 9 to 10, 12 to 13, 14 to 15, 17 to 18, 19 to 20, 21 to 22)
    val names = listOf("C", "D", "E", "F", "G", "A", "B")
    Column(Modifier.padding(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Piano", style = MaterialTheme.typography.titleMedium)
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { open = true }) { Text(if (preset < PRESETS.size) PRESETS[preset] else sf.getOrNull(preset - PRESETS.size)?.name ?: "SoundFont") }
                DropdownMenu(open, { open = false }) {
                    PRESETS.forEachIndexed { i, n -> DropdownMenuItem(text = { Text(n) }, onClick = { preset = i; open = false }) }
                    sf.forEachIndexed { i, s -> DropdownMenuItem(text = { Text("SF: ${s.name}") }, onClick = { preset = PRESETS.size + i; open = false }) }
                }
            }
            OutlinedButton(onClick = {
                platform.pickSoundFont { name, bytes ->
                    scope.launch {
                        val list = withContext(Dispatchers.Default) { Sf2.parse(bytes) }
                        cache.keys.removeAll { it.first >= PRESETS.size }
                        sf = list
                        if (list.isNotEmpty()) { preset = PRESETS.size; sfMsg = "$name: ${list.size} sounds loaded" } else sfMsg = "No usable samples in $name"
                    }
                }
            }) { Text("Load .sf2") }
            OutlinedButton(onClick = { octave = (octave - 1).coerceAtLeast(0) }) { Text("Oct -") }
            Text("C$octave")
            OutlinedButton(onClick = { octave = (octave + 1).coerceAtMost(6) }) { Text("Oct +") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onClose) { Text("Close") }
        }
        if (sfMsg.isNotEmpty()) Text(sfMsg, style = MaterialTheme.typography.bodySmall)
        BoxWithConstraints(Modifier.fillMaxWidth().height(130.dp)) {
            val kw = maxWidth / white.size
            Row(Modifier.fillMaxSize()) {
                white.forEachIndexed { i, off ->
                    Box(
                        Modifier.width(kw).fillMaxHeight().border(1.dp, Color.DarkGray).background(Color.White).clickable { play(base + off) },
                        contentAlignment = Alignment.BottomCenter,
                    ) { Text(if (off % 12 == 0 || true) names[i % 7] else "", color = Color.Gray, fontSize = 11.sp) }
                }
            }
            white.forEachIndexed { i, off ->
                val b = blackAfter[off] ?: return@forEachIndexed
                Box(
                    Modifier.offset(x = kw * (i + 1) - kw * 0.3f).width(kw * 0.6f).height(80.dp)
                        .background(Color.Black).clickable { play(base + b) },
                )
            }
        }
    }
}
