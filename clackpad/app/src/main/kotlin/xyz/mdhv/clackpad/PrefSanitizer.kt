package xyz.mdhv.clackpad

import android.content.SharedPreferences

/**
 * Makes `clackpad_prefs` safe to read. Two repairs, both driven by tables generated from the sources ([PrefTypes]):
 *  - a stored value whose TYPE is not one the code reads that key with is dropped (it then reads as its default).
 *    SharedPreferences.getInt on a String, getBoolean on an Int... throws ClassCastException, and a restored Auto Backup
 *    from another build, a hand-edited settings import or a half-applied downgrade can leave exactly that behind; one
 *    such key used to be enough to keep the keyboard or Settings from starting. A NaN or infinite float is dropped too.
 *  - the layers keymap (`keymap_v1`) is dropped if it does not validate and rewritten canonical if it does ([KeymapModel.parse]).
 *  - the Numpad section's two string settings are repaired to values the keypad knows: `numpad_options` becomes its canonical
 *    JSON (known keys, known values, see [NumpadOptions.sanitize]) and an unknown `numpad_scope` is dropped (default: payment apps).
 *  - `user_corrections` (the My corrections rules) is repaired to the valid typo -> fix pairs ([UserCorrections.sanitize]) and removed when none is left.
 *  - a slider-backed number outside its slider's own bounds is clamped into them (a chin height of Int.MIN_VALUE used to
 *    lay the keyboard out 16 million pixels tall).
 * Runs once per process start from [ClackpadApp.onCreate], so it covers the IME and Settings alike, and after a
 * settings import. Idempotent; one pass over the map. Never throws.
 */
object PrefSanitizer {
    /** Returns how many values were removed or clamped. */
    fun sanitize(
        p: SharedPreferences,
        table: Map<String, String> = PrefTypes.TABLE,
        ranges: Map<String, Pair<Double, Double>> = PrefTypes.RANGES,
    ): Int = runCatching {
        var edit: SharedPreferences.Editor? = null
        fun ed() = edit ?: p.edit().also { edit = it }
        var n = 0
        for ((k, v) in p.all) {
            val allowed = table[k] ?: continue
            if (v == null) continue
            if (!matches(allowed, v)) { ed().remove(k); n++; continue }
            if (k == NumpadOptions.KEY_OPTIONS && v is String && !NumpadOptions.isCanonical(v)) { ed().putString(k, NumpadOptions.sanitize(v)); n++; continue }
            if (k == NumpadOptions.KEY_SCOPE && v is String && v !in NumpadOptions.SCOPES) { ed().remove(k); n++; continue }
            if (k == UserCorrections.KEY && v is String && !UserCorrections.isCanonical(v)) {
                val clean = UserCorrections.parse(v)
                if (clean.isEmpty()) ed().remove(k) else ed().putString(k, UserCorrections.toJson(clean))
                n++; continue
            }
            // The layers keymap: a text that does not validate is dropped (the board then keeps its live layout), a valid one is
            // rewritten to its canonical form (cells repaired). See [KeymapModel].
            if (k == KeymapModel.PREF_KEY && v is String) {
                val r = KeymapModel.parse(v)
                if (!r.ok) { ed().remove(k); n++ } else if (r.canonical != v) { ed().putString(k, r.canonical); n++ }
                continue
            }
            val r = ranges[k] ?: continue
            when (v) {
                is Int -> if (v < r.first || v > r.second) { ed().putInt(k, v.coerceIn(r.first.toInt(), r.second.toInt())); n++ }
                is Float -> if (v < r.first || v > r.second) { ed().putFloat(k, v.coerceIn(r.first.toFloat(), r.second.toFloat())); n++ }
            }
        }
        edit?.apply()
        n
    }.getOrDefault(0)

    private fun matches(allowed: String, v: Any): Boolean = allowed.any {
        when (it) {
            'S' -> v is String
            'I' -> v is Int
            'B' -> v is Boolean
            'T' -> v is Set<*>
            'F' -> v is Float && v.isFinite()   // NaN or infinity reaches round()/toInt() in the painters
            'L' -> v is Long
            else -> false
        }
    }
}
