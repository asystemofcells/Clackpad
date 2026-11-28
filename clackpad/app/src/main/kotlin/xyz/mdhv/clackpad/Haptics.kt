package xyz.mdhv.clackpad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * One place for all vibration feel, shared by the IME service (typing haptics) and
 * the settings Test button. The key point: a named style must feel DIFFERENT from
 * the others on as many devices as possible. We try, in order:
 *   1. composition primitives (Click / Tick / Low-tick / Thud): best, newest motors
 *   2. predefined effects (EFFECT_CLICK / TICK / DOUBLE / HEAVY): Android 10+
 *   3. a style-varied waveform (distinct timing + amplitude): anything else
 * The waveform tier is why styles no longer collapse to one identical buzz on
 * motors that don't advertise primitive support.
 */
object Haptics {

    fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31)
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    /** Plain graded pulse ("Auto"): duration and amplitude scale with [intensity] (0..1). */
    fun playAuto(v: Vibrator, base: Long, intensity: Float) {
        val ms = (base * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L)
        if (Build.VERSION.SDK_INT >= 26) {
            val amp = if (v.hasAmplitudeControl())
                (Math.pow(intensity.toDouble(), 1.2).toFloat() * 255).toInt().coerceIn(1, 255)
            else VibrationEffect.DEFAULT_AMPLITUDE
            runCatching { v.vibrate(VibrationEffect.createOneShot(ms, amp)) }
        } else {
            @Suppress("DEPRECATION") v.vibrate(ms)
        }
    }

    /**
     * Play a named style at [intensity] (0..1). Returns true if a distinct effect was
     * played, false only if the device can't vibrate at all (caller then does Auto).
     */
    fun playStyled(v: Vibrator, style: String, intensity: Float): Boolean {
        if (!v.hasVibrator()) return false
        val scale = intensity.coerceIn(0.05f, 1f)

        // 1) Composition primitives: the richest, most distinct feel.
        if (Build.VERSION.SDK_INT >= 30) {
            val pClick = VibrationEffect.Composition.PRIMITIVE_CLICK
            val pTick = VibrationEffect.Composition.PRIMITIVE_TICK
            val pSoft = if (Build.VERSION.SDK_INT >= 31) VibrationEffect.Composition.PRIMITIVE_LOW_TICK else pTick
            val pHeavy = if (Build.VERSION.SDK_INT >= 31) VibrationEffect.Composition.PRIMITIVE_THUD else pClick
            val prim = when (style) {
                "click", "double" -> pClick
                "tick" -> pTick
                "soft" -> pSoft
                "heavy" -> pHeavy
                else -> -1
            }
            if (prim != -1 && runCatching { v.areAllPrimitivesSupported(prim) }.getOrDefault(false)) {
                val ok = runCatching {
                    val c = VibrationEffect.startComposition()
                    when (style) {
                        "double" -> { c.addPrimitive(pClick, scale); c.addPrimitive(pClick, scale, 90) }
                        "heavy" -> c.addPrimitive(prim, Math.min(1f, scale * 1.25f))
                        else -> c.addPrimitive(prim, scale)
                    }
                    v.vibrate(c.compose()); true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        // 2) Style-varied waveform, distinct timing/amplitude, works on any motor with
        // amplitude control (e.g. the RedMagic), and by timing alone on the rest. Placed
        // ABOVE predefined effects because several phones alias EFFECT_* to one buzz.
        val amp = (255 * scale).toInt().coerceIn(24, 255)
        val hasAmp = runCatching { v.hasAmplitudeControl() }.getOrDefault(false)
        val played = runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                if (hasAmp) {
                    val (timings, amps) = when (style) {
                        "click"  -> longArrayOf(0, 18) to intArrayOf(0, amp)
                        "tick"   -> longArrayOf(0, 8)  to intArrayOf(0, (amp * 0.65f).toInt().coerceAtLeast(20))
                        "soft"   -> longArrayOf(0, 16) to intArrayOf(0, (amp * 0.45f).toInt().coerceAtLeast(18))
                        "heavy"  -> longArrayOf(0, 34) to intArrayOf(0, amp)
                        "double" -> longArrayOf(0, 16, 55, 16) to intArrayOf(0, amp, 0, amp)
                        else -> return@runCatching false
                    }
                    v.vibrate(VibrationEffect.createWaveform(timings, amps, -1)); true
                } else {
                    // No amplitude control: differentiate by DURATION / pattern alone.
                    val timings = when (style) {
                        "click"  -> longArrayOf(0, 22)
                        "tick"   -> longArrayOf(0, 10)
                        "soft"   -> longArrayOf(0, 14)
                        "heavy"  -> longArrayOf(0, 42)
                        "double" -> longArrayOf(0, 18, 55, 18)
                        else -> return@runCatching false
                    }
                    v.vibrate(VibrationEffect.createWaveform(timings, -1)); true
                }
            } else false
        }.getOrDefault(false)
        if (played) return true

        // 3) Predefined effects: last resort (older devices / odd OEM stacks).
        if (Build.VERSION.SDK_INT >= 29) {
            val eff = when (style) {
                "click" -> VibrationEffect.EFFECT_CLICK
                "tick", "soft" -> VibrationEffect.EFFECT_TICK
                "double" -> VibrationEffect.EFFECT_DOUBLE_CLICK
                "heavy" -> VibrationEffect.EFFECT_HEAVY_CLICK
                else -> return false
            }
            return runCatching { v.vibrate(VibrationEffect.createPredefined(eff)); true }.getOrDefault(false)
        }
        return false
    }

    /**
     * Play a user-imported waveform (Haptics + Audio Workbench export): a JSON
     * object {"name":"...","timings":[ms,...],"amplitudes":[0-255,...]}; the same
     * arrays the Workbench's VibrationEffect exporter emits for createWaveform.
     * Amplitudes are scaled by [intensity]. Returns false when the JSON is absent
     * or invalid so the caller can fall back.
     */
    fun playCustom(v: Vibrator, json: String?, intensity: Float): Boolean {
        if (json.isNullOrBlank() || Build.VERSION.SDK_INT < 26) return false
        return runCatching {
            val o = org.json.JSONObject(json)
            val tArr = o.getJSONArray("timings")
            val n = tArr.length().coerceAtMost(64)
            if (n == 0) return false
            val timings = LongArray(n) { tArr.getLong(it).coerceIn(0L, 2000L) }
            val aArr = o.optJSONArray("amplitudes")
            val scale = intensity.coerceIn(0.05f, 1f)
            if (aArr != null && aArr.length() >= n && runCatching { v.hasAmplitudeControl() }.getOrDefault(false)) {
                val amps = IntArray(n) {
                    val a = aArr.getInt(it).coerceIn(0, 255)
                    if (a == 0) 0 else (a * scale).toInt().coerceIn(1, 255)
                }
                v.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            } else {
                v.vibrate(VibrationEffect.createWaveform(timings, -1))
            }
            true
        }.getOrDefault(false)
    }

    /**
     * A plain-text capability report the user can copy and send if a style feels wrong.
     * Lists the device, Android level, and exactly which haptic features the motor
     * advertises, so device-specific limits are diagnosable without a logcat.
     */
    fun report(ctx: Context): String {
        val v = vibrator(ctx)
        val sdk = Build.VERSION.SDK_INT
        val sb = StringBuilder()
        sb.append("Clackpad haptics report\n")
        sb.append("Device: ${Build.MANUFACTURER} ${Build.MODEL}\n")
        sb.append("Android API: $sdk\n")
        sb.append("hasVibrator: ${v?.hasVibrator() ?: false}\n")
        sb.append("hasAmplitudeControl: ${runCatching { v?.hasAmplitudeControl() }.getOrNull() ?: "n/a"}\n")
        if (v != null && Build.VERSION.SDK_INT >= 30) {
            val prims = linkedMapOf(
                "CLICK" to VibrationEffect.Composition.PRIMITIVE_CLICK,
                "TICK" to VibrationEffect.Composition.PRIMITIVE_TICK
            )
            if (Build.VERSION.SDK_INT >= 31) {
                prims["LOW_TICK"] = VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                prims["THUD"] = VibrationEffect.Composition.PRIMITIVE_THUD
                prims["SPIN"] = VibrationEffect.Composition.PRIMITIVE_SPIN
                prims["QUICK_RISE"] = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
            }
            sb.append("Primitives supported:\n")
            for ((name, id) in prims) {
                val ok = runCatching { v.areAllPrimitivesSupported(id) }.getOrDefault(false)
                sb.append("  $name: $ok\n")
            }
        } else {
            sb.append("Primitives: API < 30 (unavailable)\n")
        }
        return sb.toString()
    }
}
