package com.clackpad.ime

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * On-device synthesis of mechanical-switch key click sounds. No bundled
 * recordings, no downloads — each profile is generated into a tiny WAV in the
 * cache the first time it's needed, then loaded by SoundPool (service) or the
 * Settings preview pool. Approximations of the feel of each switch:
 *   blue  — clicky (sharp double transient, bright)
 *   brown — tactile (soft thock with a body)
 *   red   — linear (clean low pop)
 *   black — heavy linear (deeper, longer)
 */
object KeySoundSynth {

    /** Synthesized switch names (selectable values + preview keys). */
    val SWITCHES = listOf("blue", "brown", "red", "black")

    /** Display labels for the tiles. */
    val LABELS = mapOf(
        "blue" to "Cherry Blue", "brown" to "Cherry Brown",
        "red" to "Cherry Red", "black" to "Cherry Black"
    )

    private const val SR = 44100

    /** Generate any missing switch WAVs; returns name → absolute file path. */
    fun ensureFiles(ctx: Context): Map<String, String> {
        val dir = File(ctx.cacheDir, "keysounds").apply { mkdirs() }
        val out = HashMap<String, String>()
        for (name in SWITCHES) {
            val f = File(dir, "$name.wav")
            if (!f.exists() || f.length() < 64L) runCatching { writeWav(f, synth(name)) }
            if (f.exists()) out[name] = f.absolutePath
        }
        return out
    }

    private fun synth(name: String): ShortArray {
        val rnd = Random(name.hashCode().toLong())
        val dur: Double; val toneF: Double; val decay: Double
        val noiseAmt: Double; val toneAmt: Double; val clicky: Boolean; val gain: Double
        when (name) {
            "blue"  -> { dur = 0.11; toneF = 3200.0; decay = 0.018; noiseAmt = 0.75; toneAmt = 0.45; clicky = true;  gain = 0.95 }
            "brown" -> { dur = 0.12; toneF = 1300.0; decay = 0.030; noiseAmt = 0.45; toneAmt = 0.65; clicky = false; gain = 0.90 }
            "red"   -> { dur = 0.10; toneF = 820.0;  decay = 0.024; noiseAmt = 0.40; toneAmt = 0.55; clicky = false; gain = 0.85 }
            "black" -> { dur = 0.13; toneF = 560.0;  decay = 0.040; noiseAmt = 0.35; toneAmt = 0.70; clicky = false; gain = 0.98 }
            else    -> { dur = 0.10; toneF = 1000.0; decay = 0.025; noiseAmt = 0.50; toneAmt = 0.50; clicky = false; gain = 0.90 }
        }
        val n = (SR * dur).toInt()
        val buf = ShortArray(n)
        var lp = 0.0
        val lpA = 0.35   // one-pole lowpass to soften the noise burst
        for (i in 0 until n) {
            val t = i.toDouble() / SR
            val env = exp(-t / decay)
            val noise = rnd.nextDouble() * 2 - 1
            lp += lpA * (noise - lp)
            var s = (noiseAmt * lp + toneAmt * sin(2 * PI * toneF * t)) * env
            if (clicky) {
                // a second, brighter transient ~6ms in — the click "jacket"
                val t2 = t - 0.006
                if (t2 > 0) {
                    val env2 = exp(-t2 / 0.010)
                    s += 0.8 * ((rnd.nextDouble() * 2 - 1) * 0.6 + sin(2 * PI * 5200.0 * t2) * 0.5) * env2
                }
            }
            s = max(-1.0, min(1.0, s * gain))
            buf[i] = (s * 32000).toInt().toShort()
        }
        return buf
    }

    private fun writeWav(f: File, pcm: ShortArray) {
        val dataLen = pcm.size * 2
        val byteRate = SR * 2
        RandomAccessFile(f, "rw").use { raf ->
            raf.setLength(0)
            fun le32(v: Int) = raf.write(byteArrayOf(
                (v and 0xff).toByte(), ((v shr 8) and 0xff).toByte(),
                ((v shr 16) and 0xff).toByte(), ((v shr 24) and 0xff).toByte()))
            fun le16(v: Int) = raf.write(byteArrayOf((v and 0xff).toByte(), ((v shr 8) and 0xff).toByte()))
            raf.writeBytes("RIFF"); le32(36 + dataLen); raf.writeBytes("WAVE")
            raf.writeBytes("fmt "); le32(16); le16(1); le16(1); le32(SR); le32(byteRate); le16(2); le16(16)
            raf.writeBytes("data"); le32(dataLen)
            val bytes = ByteArray(dataLen)
            for (i in pcm.indices) {
                val v = pcm[i].toInt()
                bytes[i * 2] = (v and 0xff).toByte()
                bytes[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
            }
            raf.write(bytes)
        }
    }
}
