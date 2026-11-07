package xyz.mdhv.clackpad

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Plays the keypad's haptic profiles on the device vibrator.
 *
 * Modes (chosen in Settings > Numpad): tick, click, thock. Android HapticFeedbackConstants names arrive as `name`
 * (VIRTUAL_KEY, KEYBOARD_TAP, KEYBOARD_PRESS, KEYBOARD_RELEASE, CLOCK_TICK). Uses the app's existing VIBRATE permission.. Delete is a little stronger,
 * and its hold-to-repeat sends CLOCK_TICK. On Android 10+ the system's predefined effects are used;
 * older devices get timed one-shots and waveforms that mirror the browser patterns.
 */
class KeypadHaptics(context: Context) {
    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    fun play(name: String, key: String, mode: String) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val del = key == "Backspace"
        val effect: VibrationEffect = when (name) {
            "CLOCK_TICK" -> oneShot(v, 5, 100)
            "KEYBOARD_RELEASE" -> oneShot(v, 4, 70)
            else -> when (mode) {
                "tick" -> predefinedOr(EFFECT_TICK_ID, EFFECT_CLICK_ID, del) { oneShot(v, if (del) 10 else 6, 120) }
                "thock" -> predefinedOr(EFFECT_HEAVY_CLICK_ID, EFFECT_HEAVY_CLICK_ID, del) {
                    if (del) waveform(v, longArrayOf(0, 20, 24, 8), intArrayOf(0, 255, 0, 180))
                    else waveform(v, longArrayOf(0, 14, 22, 5), intArrayOf(0, 255, 0, 140))
                }
                else -> predefinedOr(EFFECT_CLICK_ID, EFFECT_HEAVY_CLICK_ID, del) { oneShot(v, if (del) 18 else 12, 200) }
            }
        }
        try {
            v.vibrate(effect)
        } catch (e: Exception) {
            // vibration is best effort (and never logged: a key press is not something to write down)
        }
    }

    fun cancel() {
        vibrator?.cancel()
    }

    private fun predefinedOr(normal: Int, strong: Int, del: Boolean, fallback: () -> VibrationEffect): VibrationEffect =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(if (del) strong else normal)
        } else {
            fallback()
        }

    private fun oneShot(v: Vibrator, ms: Long, amplitude: Int): VibrationEffect =
        VibrationEffect.createOneShot(ms, if (v.hasAmplitudeControl()) amplitude else VibrationEffect.DEFAULT_AMPLITUDE)

    private fun waveform(v: Vibrator, timings: LongArray, amplitudes: IntArray): VibrationEffect =
        if (v.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, amplitudes, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }

    private companion object {
        // VibrationEffect.EFFECT_* values (API 29), written out so the file compiles against minSdk 26.
        const val EFFECT_CLICK_ID = 0
        const val EFFECT_TICK_ID = 2
        const val EFFECT_HEAVY_CLICK_ID = 5
    }
}
