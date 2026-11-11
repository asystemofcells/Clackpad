package xyz.mdhv.clackpad

import org.json.JSONException
import org.json.JSONObject

/**
 * W3C DTCG importer for [ThemePack.fromDtcg]. Android-free.
 *
 * `tokensJson` is a DTCG document (Hyle's token files merged into one object; the files have
 * disjoint top-level groups). `mapping` is a small JSON file saying which token feeds which pack field:
 *
 *     { "meta": { "id": "...", "name": "..." },
 *       "map":  { "palette.ink": "color.palette.ink.pure", "keys.style.radius": "radius.md", ... },
 *       "set":  { "keys.colorway": "black", "motion.finish": "radiant", ... } }
 *
 * `map` values are dotted DTCG paths; aliases (`{color.palette.ink.pure}`) are followed. `set` values are
 * literals copied into the pack. The assembled pack then goes through [ThemeParser], so every bound and
 * contrast rule applies to imported themes exactly as to hand-written ones. Type conversions: colour ->
 * string; dimension/duration/number -> number; shadow -> `depth` (blur radius / 32, clamped); fontFamily
 * -> `family` (mono/serif/sans by name). A path missing from the tokens is a warning, not an error.
 */
object ThemeDtcg {

    fun convert(tokensJson: String, mapping: String): ThemeResult {
        val warnings = ArrayList<String>()
        val tokens = try { JSONObject(tokensJson) } catch (e: JSONException) {
            return ThemeResult(null, listOf("tokens: not valid JSON"), warnings)
        } catch (e: StackOverflowError) {
            return ThemeResult(null, listOf("tokens: nested too deeply"), warnings)
        }
        val map = try { JSONObject(mapping) } catch (e: JSONException) {
            return ThemeResult(null, listOf("mapping: not valid JSON"), warnings)
        } catch (e: StackOverflowError) {
            return ThemeResult(null, listOf("mapping: nested too deeply"), warnings)
        }
        val pack = JSONObject().put("format", ThemeLimits.FORMAT)
        map.optJSONObject("meta")?.let { m ->
            for (k in listOf("id", "name", "author", "version", "description")) if (m.has(k)) pack.put(k, m.get(k))
        }
        map.optJSONObject("map")?.let { m ->
            val keys = m.keys()
            while (keys.hasNext()) {
                val target = keys.next()
                val src = m.optString(target)
                val token = lookup(tokens, src)
                if (token == null) { warnings += "map: token '$src' not found (for $target)"; continue }
                val v = value(tokens, token, target, warnings)
                if (v == null) { warnings += "map: token '$src' could not be converted for $target"; continue }
                setPath(pack, target, v)
            }
        }
        map.optJSONObject("set")?.let { s ->
            val keys = s.keys()
            while (keys.hasNext()) { val k = keys.next(); setPath(pack, k, s.get(k)) }
        }
        // A radius/depth/bevel mapping builds a parametric style; it needs its type tag.
        pack.optJSONObject("keys")?.optJSONObject("style")?.let { st ->
            if (!st.has("type")) st.put("type", "parametric")
            if (!st.has("form")) st.put("form", "flat")
        }
        val r = ThemeParser.parseJson(pack.toString())
        return ThemeResult(r.pack, r.errors, warnings + r.warnings)
    }

    private fun lookup(root: JSONObject, path: String): JSONObject? {
        var cur: JSONObject = root
        for (seg in path.split('.')) cur = cur.optJSONObject(seg) ?: return null
        return if (cur.has("\$value")) cur else null
    }

    /** The token's value after alias resolution and conversion for [target]; null if it cannot be. */
    private fun value(root: JSONObject, token: JSONObject, target: String, warnings: MutableList<String>): Any? {
        var t = token
        var hops = 0
        while (true) {
            val raw = t.opt("\$value")
            if (raw is String && raw.startsWith("{") && raw.endsWith("}")) {
                if (++hops > 8) return null
                t = lookup(root, raw.substring(1, raw.length - 1)) ?: return null
            } else break
        }
        val raw = t.opt("\$value")
        return when (val type = t.optString("\$type", "")) {
            "color" -> raw as? String
            "dimension", "duration", "number", "fontWeight" ->
                (raw as? Number)?.toDouble() ?: (raw as? String)?.trim()?.removeSuffix("px")?.removeSuffix("ms")?.toDoubleOrNull()
            "shadow" -> {
                // "0 12px 24px -6px rgba(...)": the 3rd length is the blur radius.
                val lengths = (raw as? String ?: "").substringBefore("rgba").substringBefore("#")
                val nums = Regex("-?\\d+(?:\\.\\d+)?").findAll(lengths).map { it.value.toDouble() }.toList()
                if (nums.size < 3) null else (nums[2] / 32.0).coerceIn(0.0, 1.0)
            }
            "fontFamily" -> {
                val first = (raw as? String ?: "").lowercase().substringBefore(',')
                when {
                    "mono" in first -> "mono"
                    "serif" in first && "sans" !in first -> "serif"
                    else -> "sans"
                }
            }
            else -> { warnings += "map: unsupported \$type '$type' for $target"; null }
        }
    }

    private fun setPath(root: JSONObject, path: String, v: Any) {
        val segs = path.split('.')
        var cur = root
        for (s in segs.dropLast(1)) {
            cur = cur.optJSONObject(s) ?: JSONObject().also { cur.put(s, it) }
        }
        cur.put(segs.last(), v)
    }
}
