package com.miraclebook

import kotlin.math.*

const val RATE = 44100

val PRESETS = listOf("Sine", "Soft piano", "Electric piano", "Organ", "Bell", "Strings", "Flute", "Square", "Saw lead", "Pluck")

/** Generates one note (mono 16-bit) with a simple additive/FM recipe per preset. */
fun synthNote(freq: Double, preset: Int, ms: Int = 1600): ShortArray {
    val n = RATE * ms / 1000
    val out = ShortArray(n)
    val tw = 2 * PI * freq / RATE
    for (i in 0 until n) {
        val t = i.toDouble() / RATE
        val ph = tw * i
        var v: Double
        var env: Double
        when (preset) {
            0 -> { v = sin(ph); env = exp(-t * 1.2) }
            1 -> { v = sin(ph) + 0.5 * sin(2 * ph) * exp(-t * 3) + 0.25 * sin(3 * ph) * exp(-t * 5) + 0.12 * sin(4 * ph) * exp(-t * 7); env = exp(-t * 2.2) }
            2 -> { v = sin(ph + 1.8 * exp(-t * 6) * sin(ph)); env = exp(-t * 1.6) }
            3 -> { v = sin(ph) + 0.6 * sin(2 * ph) + 0.4 * sin(3 * ph) + 0.3 * sin(4 * ph); env = if (t < ms / 1000.0 - 0.1) 1.0 else 0.0; env *= min(1.0, t * 40) }
            4 -> { v = sin(ph) * exp(-t * 2) + 0.5 * sin(2.76 * ph) * exp(-t * 3.5) + 0.3 * sin(5.4 * ph) * exp(-t * 6); env = 1.0 }
            5 -> { v = (2 * ((freq * t) % 1.0) - 1) * 0.5 + (2 * ((freq * 1.005 * t) % 1.0) - 1) * 0.5; env = min(1.0, t * 3) * exp(-t * 0.8) }
            6 -> { v = sin(ph) + 0.15 * sin(2 * ph) + 0.05 * sin(3 * ph); env = min(1.0, t * 12) * exp(-t * 0.9) }
            7 -> { v = if (sin(ph) >= 0) 1.0 else -1.0; env = exp(-t * 1.5) * 0.6 }
            8 -> { v = 2 * ((freq * t) % 1.0) - 1; env = min(1.0, t * 30) * exp(-t * 1.2) * 0.7 }
            else -> { v = (2 * ((freq * t) % 1.0) - 1) * exp(-t * 14) + sin(ph) * 0.5; env = exp(-t * 3) }
        }
        val a = min(1.0, t * 300) // click-free attack
        out[i] = (v * env * a * 9000).toInt().coerceIn(-32000, 32000).toShort()
    }
    return out
}

fun midiFreq(m: Int, a4: Int = 440) = a4 * 2.0.pow((m - 69) / 12.0)

private fun click(accent: Boolean, vol: Float): ShortArray {
    val f = if (accent) 2200.0 else 1500.0
    val n = RATE * 35 / 1000
    return ShortArray(n) { i ->
        val t = i.toDouble() / RATE
        (sin(2 * PI * f * t) * exp(-t * 90) * 30000 * vol).toInt().toShort()
    }
}

/** One bar of metronome clicks; looping it keeps perfect time. */
fun barPcm(bpm: Int, beats: Int, vol: Float): ShortArray {
    val beatLen = (RATE * 60.0 / bpm.coerceIn(20, 300)).toInt()
    val out = ShortArray(beatLen * beats.coerceIn(1, 12))
    for (b in 0 until beats.coerceIn(1, 12)) {
        val c = click(b == 0, vol)
        c.copyInto(out, b * beatLen, 0, minOf(c.size, beatLen))
    }
    return out
}

class NoteReading(val name: String, val cents: Int, val hz: Double)

/** YIN-style pitch detection on a mono buffer. Returns null for silence / no clear pitch. */
fun detectPitch(buf: ShortArray, a4: Int = 440): NoteReading? {
    val n = minOf(buf.size, 4096)
    if (n < 2048) return null
    var energy = 0.0
    for (i in 0 until n) energy += buf[i].toDouble() * buf[i]
    if (sqrt(energy / n) < 250) return null
    val maxTau = minOf(n / 2, 1500)
    val d = DoubleArray(maxTau)
    for (tau in 1 until maxTau) {
        var s = 0.0
        for (i in 0 until n - maxTau) { val x = (buf[i] - buf[i + tau]).toDouble(); s += x * x }
        d[tau] = s
    }
    var run = 0.0
    val cm = DoubleArray(maxTau)
    cm[0] = 1.0
    for (tau in 1 until maxTau) { run += d[tau]; cm[tau] = d[tau] * tau / (if (run == 0.0) 1.0 else run) }
    var tau = 30
    var found = -1
    while (tau < maxTau - 1) {
        if (cm[tau] < 0.15) { while (tau + 1 < maxTau - 1 && cm[tau + 1] < cm[tau]) tau++; found = tau; break }
        tau++
    }
    if (found < 0) return null
    val a = cm[found - 1]; val b = cm[found]; val c = cm[found + 1]
    val shift = (a - c) / (2 * (a - 2 * b + c)).let { if (it == 0.0) 1.0 else it }
    val hz = RATE / (found + shift.coerceIn(-1.0, 1.0))
    if (hz < 40 || hz > 2000) return null
    val midi = 69 + 12 * ln(hz / a4) / ln(2.0)
    val r = midi.roundToInt()
    val names = listOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    return NoteReading(names[((r % 12) + 12) % 12] + (r / 12 - 1), ((midi - r) * 100).roundToInt(), hz)
}

/** Edits an image into a clean black-and-white sheet and trims the margins. Returns pixels, w, h. */
object ScanFilter {
    fun process(argb: IntArray, w: Int, h: Int, bw: Boolean, crop: Boolean): Triple<IntArray, Int, Int> {
        val gray = IntArray(w * h) { i ->
            val p = argb[i]
            ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
        }
        val out = IntArray(w * h)
        if (bw) {
            val integral = LongArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var row = 0L
                for (x in 0 until w) {
                    row += gray[y * w + x]
                    integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + row
                }
            }
            val r = maxOf(8, minOf(w, h) / 40)
            for (y in 0 until h) {
                val y0 = maxOf(0, y - r); val y1 = minOf(h, y + r + 1)
                for (x in 0 until w) {
                    val x0 = maxOf(0, x - r); val x1 = minOf(w, x + r + 1)
                    val sum = integral[y1 * (w + 1) + x1] - integral[y0 * (w + 1) + x1] - integral[y1 * (w + 1) + x0] + integral[y0 * (w + 1) + x0]
                    val mean = sum / ((x1 - x0) * (y1 - y0))
                    out[y * w + x] = if (gray[y * w + x] < mean * 0.86) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
                }
            }
        } else for (i in out.indices) out[i] = argb[i] or 0xFF000000.toInt()
        if (!crop) return Triple(out, w, h)
        var minX = w; var maxX = -1; var minY = h; var maxY = -1
        val rowDark = IntArray(h); val colDark = IntArray(w)
        for (y in 0 until h) for (x in 0 until w) if ((out[y * w + x] and 255) < 128) { rowDark[y]++; colDark[x]++ }
        val minRow = maxOf(2, w / 200); val minCol = maxOf(2, h / 200)
        for (y in 0 until h) if (rowDark[y] >= minRow) { if (y < minY) minY = y; maxY = y }
        for (x in 0 until w) if (colDark[x] >= minCol) { if (x < minX) minX = x; maxX = x }
        if (maxX <= minX || maxY <= minY) return Triple(out, w, h)
        val m = maxOf(10, minOf(w, h) / 50)
        val x0 = maxOf(0, minX - m); val y0 = maxOf(0, minY - m)
        val x1 = minOf(w - 1, maxX + m); val y1 = minOf(h - 1, maxY + m)
        val nw = x1 - x0 + 1; val nh = y1 - y0 + 1
        val res = IntArray(nw * nh)
        for (y in 0 until nh) for (x in 0 until nw) res[y * nw + x] = out[(y + y0) * w + x + x0]
        return Triple(res, nw, nh)
    }
}
