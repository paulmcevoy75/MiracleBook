package com.miraclebook

import kotlin.math.pow

/** One recorded sample from a SoundFont file. */
class Sf2Sample(val name: String, val data: ShortArray, val rate: Int, val rootKey: Int, val loopStart: Int, val loopEnd: Int)

/**
 * Minimal SoundFont 2 reader: pulls the raw samples out of the file so they can be played at any
 * pitch by resampling. (Presets, zones and envelopes are not interpreted.)
 */
object Sf2 {
    private fun u32(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8) or ((b[o + 2].toInt() and 255) shl 16) or ((b[o + 3].toInt() and 255) shl 24)
    private fun u16(b: ByteArray, o: Int) = (b[o].toInt() and 255) or ((b[o + 1].toInt() and 255) shl 8)
    private fun tag(b: ByteArray, o: Int) = String(b, o, 4, Charsets.ISO_8859_1)

    fun parse(b: ByteArray, maxSamples: Int = 400): List<Sf2Sample> {
        if (b.size < 12 || tag(b, 0) != "RIFF" || tag(b, 8) != "sfbk") return emptyList()
        var smplOff = -1; var smplLen = 0
        var shdrOff = -1; var shdrLen = 0
        var pos = 12
        while (pos + 8 <= b.size) {
            val id = tag(b, pos); val len = u32(b, pos + 4)
            if (id == "LIST") {
                val type = tag(b, pos + 8)
                var q = pos + 12
                val end = minOf(b.size, pos + 8 + len)
                while (q + 8 <= end) {
                    val sid = tag(b, q); val slen = u32(b, q + 4)
                    if (type == "sdta" && sid == "smpl") { smplOff = q + 8; smplLen = slen }
                    if (type == "pdta" && sid == "shdr") { shdrOff = q + 8; shdrLen = slen }
                    q += 8 + slen + (slen and 1)
                }
            }
            pos += 8 + len + (len and 1)
        }
        if (smplOff < 0 || shdrOff < 0) return emptyList()
        val out = mutableListOf<Sf2Sample>()
        val count = shdrLen / 46 - 1 // last record is the terminator
        for (i in 0 until count) {
            if (out.size >= maxSamples) break
            val o = shdrOff + i * 46
            val name = String(b, o, 20, Charsets.ISO_8859_1).trimEnd('\u0000', ' ')
            val start = u32(b, o + 20); val end = u32(b, o + 24)
            val ls = u32(b, o + 28); val le = u32(b, o + 32)
            val rate = u32(b, o + 36); val key = b[o + 40].toInt() and 255
            val type = u16(b, o + 44)
            if (type and 0x8000 != 0 || end - start < 64 || (start + (end - start)) * 2 > smplLen) continue
            if (type and 7 != 1 && type and 7 != 4 && type and 7 != 2) continue // mono / left / right
            val data = ShortArray(end - start) { k ->
                val bo = smplOff + (start + k) * 2
                ((b[bo + 1].toInt() shl 8) or (b[bo].toInt() and 255)).toShort()
            }
            out += Sf2Sample(name, data, if (rate > 0) rate else 44100, if (key in 0..127) key else 60, (ls - start).coerceAtLeast(0), (le - start).coerceAtLeast(0))
        }
        return out
    }

    /** Plays [s] at MIDI note [midi]: resamples to the right pitch and sustains by looping when the sample has a loop. */
    fun render(s: Sf2Sample, midi: Int, ms: Int = 1800): ShortArray {
        val ratio = 2.0.pow((midi - s.rootKey) / 12.0) * s.rate / RATE
        val outLen = RATE * ms / 1000
        val out = ShortArray(outLen)
        val hasLoop = s.loopEnd - s.loopStart > 32 && s.loopEnd <= s.data.size
        var p = 0.0
        for (i in 0 until outLen) {
            if (hasLoop && p >= s.loopEnd) p -= (s.loopEnd - s.loopStart)
            val k = p.toInt()
            if (k + 1 >= s.data.size) break
            val f = (p - k).toFloat()
            var v = s.data[k] * (1 - f) + s.data[k + 1] * f
            val fadeOut = minOf(1f, (outLen - i) / 4000f)
            v *= fadeOut
            out[i] = v.toInt().coerceIn(-32768, 32767).toShort()
            p += ratio
        }
        return out
    }
}
