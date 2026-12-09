package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * The Numpad section's settings (docs/ARCHITECTURE_NOTES.md, "Payment keypad"), kept in `clackpad_prefs` beside every
 * other setting: [KEY_SCOPE] (where the payment keypad is used) and [KEY_OPTIONS], ONE small JSON object the keypad
 * page reads through `Clackpad.getOptions()`, e.g.
 * {"style":"holo","digits":"inter","period":"middot","del":"arrow","haptic":"thock","glow":"cyan"}.
 *
 * The JSON is only ever written in the canonical form [sanitize] returns: exactly the known keys, each with one of its
 * known values (anything else falls back to the default; "glow" also takes a custom #RRGGBB, stored upper-case), so a
 * restored backup, a hand-edited import or the page itself can never put an unknown key or value in front of the page.
 * [PrefSanitizer] runs the same repair at process start.
 */
object NumpadOptions {
    const val KEY_SCOPE = "numpad_scope"
    const val KEY_OPTIONS = "numpad_options"

    const val SCOPE_PAYMENT = "payment"
    const val SCOPE_ALL = "all"
    const val SCOPE_OFF = "off"
    val SCOPES = listOf(SCOPE_PAYMENT, SCOPE_ALL, SCOPE_OFF)

    /** Key -> allowed values; the first value of each list is its default. Order is the order the Numpad screen shows. */
    val SCHEMA: Map<String, List<String>> = linkedMapOf(
        "style" to listOf("classic", "holo"),
        "digits" to listOf("arimo", "inter", "dmsans", "figtree", "geist", "sora"),
        "period" to listOf("period", "middot", "bullet", "comma"),
        "del" to listOf("outline", "solid", "arrow", "text"),
        "haptic" to listOf("click", "off", "tick", "thock"),
        // Holo legend glow: a named preset, "accent" (follow the keyboard's glow / accent colour) or a custom #RRGGBB
        "glow" to listOf("cyan", "accent", "violet", "magenta", "amber", "green", "white"),
    )

    /** Keys that also accept a custom colour (#RRGGBB) besides their presets. */
    private val COLOUR_KEYS = setOf("glow")
    private val HEX = Regex("^#[0-9A-Fa-f]{6}$")

    /** RGB of each named "glow" preset ("accent" resolves at runtime from the keyboard's `glow_color`). */
    val GLOW_PRESETS: Map<String, Int> = linkedMapOf(
        "cyan" to 0x37E6FF, "violet" to 0x9C86FF, "magenta" to 0xFF4FD8,
        "amber" to 0xFFB23D, "green" to 0x3DFF9A, "white" to 0xF4F7FF,
    )
    const val ACCENT_FALLBACK = "#8E7BFF"

    /** More than this is not a keypad setting; refused before parsing. */
    const val MAX_JSON = 2048

    fun default(key: String): String = SCHEMA.getValue(key).first()

    /** [value] in its canonical form when [key] allows it, else null. */
    fun canonicalValue(key: String, value: String?): String? {
        val allowed = SCHEMA[key] ?: return null
        if (value == null) return null
        if (value in allowed) return value
        if (key in COLOUR_KEYS && HEX.matches(value)) return value.uppercase()
        return null
    }

    /** True when [value] is a custom #RRGGBB rather than a named preset. */
    fun isCustomColour(value: String): Boolean = HEX.matches(value)

    /**
     * The opaque glow colour for a stored "glow" [value]: a preset, a custom #RRGGBB, or for "accent" the keyboard's
     * [accentHex]. Anything unparseable falls back to the default accent violet.
     */
    fun glowColor(value: String, accentHex: String?): Int {
        GLOW_PRESETS[value]?.let { return (0xFF shl 24) or it }
        val hex = if (value == "accent") accentHex?.trim() else value
        val rgb = hex?.takeIf { HEX.matches(it) }?.substring(1)?.toIntOrNull(16) ?: ACCENT_FALLBACK.substring(1).toInt(16)
        return (0xFF shl 24) or rgb
    }

    /** The scope to use for a stored value: anything unknown means the default, payment apps only. */
    fun scopeOf(raw: String?): String = if (raw != null && raw in SCOPES) raw else SCOPE_PAYMENT

    fun scope(p: SharedPreferences): String = scopeOf(p.getString(KEY_SCOPE, SCOPE_PAYMENT))

    /** Canonical JSON for [json]: every known key present, unknown keys dropped, unknown values replaced by the default. */
    fun sanitize(json: String?): String {
        val src = if (json == null || json.length > MAX_JSON) null
        else try { JSONObject(json) } catch (e: Exception) { null }
        val out = JSONObject()
        for ((k, allowed) in SCHEMA) {
            val v = src?.opt(k) as? String
            out.put(k, canonicalValue(k, v) ?: allowed.first())
        }
        return out.toString()
    }

    /** True when [json] is already exactly what [sanitize] would return. */
    fun isCanonical(json: String?): Boolean = json != null && sanitize(json) == json

    /** The value of [key] in [json] after validation. */
    fun valueOf(json: String?, key: String): String = JSONObject(sanitize(json)).optString(key)

    /** [json] with [key] set to [value] (ignored when [key] does not allow [value]). */
    fun with(json: String?, key: String, value: String): String {
        val o = JSONObject(sanitize(json))
        canonicalValue(key, value)?.let { o.put(key, it) }
        return o.toString()
    }

    fun load(p: SharedPreferences): String = sanitize(p.getString(KEY_OPTIONS, null))
}
