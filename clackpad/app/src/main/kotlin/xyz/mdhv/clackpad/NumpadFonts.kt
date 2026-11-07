package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Typeface

/** One digit typeface of the keypad: its Classic cut, its thin Holo cut, and the optical nudge (in u) from the reference page. */
internal class NumpadFont(val classic: Typeface, val holo: Typeface, val adj: Float, val one: Typeface? = null)

/**
 * The keypad's six digit typefaces (res/font/kp_*.ttf: static, digit-only cuts of Arimo, Inter, DM Sans, Figtree, Geist
 * and Sora, made by scripts/gen_keypad_fonts.py, OFL-1.1, see the Licences screen). Arimo's "1" is set in Hanken Grotesk, as in
 * the reference. A font that fails to load falls back to the system sans, which never throws.
 */
internal class NumpadFonts(private val context: Context) {
    private val cache = HashMap<String, NumpadFont>()

    fun of(id: String): NumpadFont = cache.getOrPut(id) {
        when (id) {
            "inter" -> NumpadFont(load(R.font.kp_inter_c), load(R.font.kp_inter_h), 0.5f)
            "dmsans" -> NumpadFont(load(R.font.kp_dmsans_c), load(R.font.kp_dmsans_h), 0.2f)
            "figtree" -> NumpadFont(load(R.font.kp_figtree_c), load(R.font.kp_figtree_h), 0.6f)
            "geist" -> NumpadFont(load(R.font.kp_geist_c), load(R.font.kp_geist_h), 0.2f)
            "sora" -> NumpadFont(load(R.font.kp_sora_c), load(R.font.kp_sora_h), 1.1f)
            else -> NumpadFont(load(R.font.kp_arimo_c), load(R.font.kp_arimo_h), 0.1f, one = load(R.font.kp_hanken_c))
        }
    }

    private fun load(res: Int): Typeface = try { context.resources.getFont(res) } catch (e: Exception) { Typeface.SANS_SERIF }
}
