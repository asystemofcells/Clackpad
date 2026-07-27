package com.clackpad.ime

import android.content.Context

/**
 * On-device store for Haptics + Audio Workbench patterns imported into
 * Clackpad, keyed by Clackpad's own `HorizKeebService.vibrate(type)` role
 * vocabulary ("key" / "del" / "action" / "suggest" / "swipe").
 *
 * Per the Clackpad ⟷ Haptics + Audio Workbench integration contract §2/§3:
 * the raw, already-validated `clackpad-haptic` JSON is written into the same
 * `clackpad_prefs` SharedPreferences file the rest of Clackpad's settings
 * already use (namespaced under its own key prefix, distinct from
 * `haptics_intensity_int` and friends) so it rides along for free with the
 * existing whole-config backup/restore, which walks every SharedPreferences
 * entry. [get] parses lazily and caches in memory so the hot per-keystroke
 * `vibrate()` path never re-parses JSON.
 *
 * Values held here are haptic waveform parameters only — timings and
 * amplitudes baked from a Workbench pattern — never typed text or any other
 * user content. Nothing here performs or triggers network I/O.
 */
object ClackpadHapticStore {
    private const val PREFS = "clackpad_prefs"
    private const val KEY_PREFIX = "custom_haptic_json_"

    // Per-role in-memory cache. `null` value = "parsed once, no usable pattern"
    // (as opposed to a missing map entry, which means "not parsed yet").
    private val cache = mutableMapOf<String, Pair<LongArray, IntArray>?>()

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Persist the raw (already-validated) clackpad-haptic JSON for [role]
     *  and invalidate any cached parse so the next [get] picks it up. */
    fun put(context: Context, role: String, json: String) {
        prefs(context).edit().putString(KEY_PREFIX + role, json).apply()
        cache.remove(role)
    }

    /** Remove any imported pattern for [role], reverting `vibrate()` to the
     *  built-in formula for that role. Not currently wired to any UI action;
     *  provided so a future "reset to default" affordance doesn't need a
     *  matching addition here. */
    fun clear(context: Context, role: String) {
        prefs(context).edit().remove(KEY_PREFIX + role).apply()
        cache.remove(role)
    }

    /** The imported (timings, amplitudes) pair for [role] — index-matched,
     *  straight off `render.timings`/`render.amplitudes` in the stored file,
     *  0..255 native `VibrationEffect` amplitude scale — or null if nothing
     *  has been imported for that role (or what's stored no longer parses).
     *  [role] is one of WorkbenchHandoff.VALID_ROLES. */
    fun get(context: Context, role: String): Pair<LongArray, IntArray>? {
        cache[role]?.let { return it }
        if (cache.containsKey(role)) return null // cached "no pattern" result
        val json = prefs(context).getString(KEY_PREFIX + role, null)
        val parsed = json?.let { parse(it) }
        cache[role] = parsed
        return parsed
    }

    private fun parse(json: String): Pair<LongArray, IntArray>? = try {
        val render = org.json.JSONObject(json).getJSONObject("render")
        val timingsArr = render.getJSONArray("timings")
        val ampsArr = render.getJSONArray("amplitudes")
        if (timingsArr.length() == 0 || timingsArr.length() != ampsArr.length()) {
            null
        } else {
            val timings = LongArray(timingsArr.length()) { timingsArr.getLong(it) }
            val amps = IntArray(ampsArr.length()) { ampsArr.getInt(it) }
            timings to amps
        }
    } catch (e: Exception) { null }
}
