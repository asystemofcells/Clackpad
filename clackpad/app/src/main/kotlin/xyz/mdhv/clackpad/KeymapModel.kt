package xyz.mdhv.clackpad

/**
 * KEYMAP MODEL — schema `clackpad-keymap/1`: an ordered list of layers, each a grid of key actions (see
 * docs/KEYMAP.md for the format and `clackpad/keymap-spec/` for the shared fixtures).
 *
 * ANDROID-FREE on purpose (no Context, no SharedPreferences, no org.json — it carries its own tiny strict JSON
 * reader/writer) so it runs in a plain JUnit test, exactly like [KeyLayouts] and [PortraitKeyPlan]. The web editor's
 * twin is `web-config/shared/keymap.js`; BOTH read the same `clackpad/keymap-spec/fixtures/cases.json`, and a case
 * lists the exact canonical output, so the two cannot drift (compare `field-map.js`'s hand-kept copy of
 * `validateCustomGrid`, the thing this avoids).
 *
 * Rules, in the order they are checked (the first failing one is the [Result.error] code):
 *  too_large, not_json, schema, name, layers_count, layer_shape, layer_id, layer_dup, layer_name, rows_required,
 *  rows_shape, base_letters_dup, base_letters_missing, no_exit.
 * A bad CELL is never an error: it is repaired to a blank and counted in [Result.repairs] (same posture as
 * [KbConfig.customGridRows]: never let one bad value take the whole board down; an older app also blanks the actions a
 * newer editor adds).
 */
object KeymapModel {
    const val SCHEMA = "clackpad-keymap/1"
    const val PREF_KEY = "keymap_v1"
    const val PREF_ON = "keymap_on"

    const val MAX_LAYERS = 8
    const val MAX_ROWS = 8
    const val MAX_COLS = 12
    /** Raw text cap in UTF-16 units (not bytes, so Kotlin and JS agree on a lone surrogate). */
    const val MAX_CHARS = 32768
    const val MAX_NAME = 40
    /** Forward compatibility: a well-formed cell or key this build does not understand is KEPT, not repaired. */
    const val MAX_UNKNOWN_CELL = 64
    const val MAX_EXTRAS = 16
    const val MAX_EXTRA_CHARS = 4096
    private const val MAX_EXTRA_DEPTH = 6
    const val MAX_LAYER_NAME = 24
    private const val MAX_DEPTH = 64

    /** Non-character keys a cell may name. Each maps to an existing board action (see NativeKeyboardView.fireKey). */
    val TOKENS: List<String> = listOf("space", "bksp", "enter", "shift", "tools", "sym", "ctrl", "alt")

    /** Same ten words as [KbConfig.CUSTOM_GRID_PUNC_TOKENS] (a unit test pins the two together). */
    val PUNC_TOKENS: Map<String, String> = linkedMapOf(
        "comma" to ",", "period" to ".", "question" to "?", "exclaim" to "!", "apostrophe" to "'",
        "colon" to ":", "semicolon" to ";", "hyphen" to "-", "at" to "@", "hash" to "#",
    )

    val LAYER_OPS: List<String> = listOf("mo", "tg", "to", "osl")

    private val LAYER_ID = Regex("^[a-z][a-z0-9_-]{0,15}$")
    private val LAYER_CELL = Regex("^(mo|tg|to|osl):([a-z][a-z0-9_-]{0,15})$")
    /** The reserved shape of a future cell kind: `lt:fn:A`, `txt:greeting`, `ext:id/action`. */
    private val RESERVED_CELL = Regex("^([a-z]{2,6}):(.+)$")
    private val EXTRA_KEY = Regex("^[A-Za-z_][A-Za-z0-9_-]{0,31}$")
    private val INTEGER_LIKE = Regex("^[0-9]+$")

    /** What one cell does. */
    sealed class Action {
        /** No key is drawn in this slot. */
        object Blank : Action()
        /** A key is drawn and does nothing. */
        object None : Action()
        /** Falls through to the home layer's cell at the same row/column (blank on the home layer itself). */
        object Trans : Action()
        /** An A-Z key: follows Shift and the caps state like a letter of the base board. */
        data class Letter(val ch: Char) : Action()
        /** One other code point, typed literally (digits, symbols, an emoji). */
        data class Literal(val text: String) : Action()
        /** A name from [TOKENS] or [PUNC_TOKENS]. */
        data class Token(val name: String) : Action()
        /** mo: layer while held. tg: toggle on/off. to: switch and stay. osl: next key only. */
        data class Switch(val op: String, val id: String) : Action()
        /**
         * A well-formed cell of a kind this build does not know (a later `/1` addition such as `lt:fn:A`). It is kept
         * verbatim in the canonical text so an older app that imports and re-exports a newer file loses nothing, and
         * it is drawn as an inert key.
         */
        data class Unknown(val text: String) : Action()
    }

    /** [rows] is null only on the first (home) layer: "use today's layout + geometry + custom grid". */
    data class LayerDef(
        val id: String, val name: String, val rows: List<List<Action>>?,
        /** Unknown per-layer keys, kept verbatim (see [MAX_EXTRAS]). */
        val extras: Map<String, Any?> = emptyMap(),
    )

    data class Keymap(val name: String, val layers: List<LayerDef>, val extras: Map<String, Any?> = emptyMap())

    data class Result(
        val ok: Boolean,
        val error: String?,
        val keymap: Keymap?,
        /** Cells that were not valid and became blanks. */
        val repairs: Int,
        /** Well-formed cells of an unknown kind that were kept (not repairs). */
        val unknown: Int,
        /** Unknown keys or values that were too large, too many or not safely representable and were dropped. */
        val dropped: Int,
        /** The canonical, compact JSON text of [keymap] (what gets stored); null when not [ok]. */
        val canonical: String?,
    )

    private fun fail(code: String) = Result(false, code, null, 0, 0, 0, null)

    /** Code points a single-character cell may not be: controls, any space, zero-width and format characters, lone surrogates. */
    fun isBadCodePoint(cp: Int): Boolean =
        cp <= 0x20 || cp in 0x7F..0xA0 || cp == 0xAD || cp in 0x2000..0x200F || cp == 0x2028 || cp == 0x2029 ||
            cp == 0x202F || cp == 0x205F || cp == 0x3000 || cp == 0xFEFF || cp in 0xD800..0xDFFF

    /** One cell string to its action, or null when it is not a valid cell. The empty string is [Action.Blank]. */
    fun parseCell(s: String): Action? {
        if (s.isEmpty()) return Action.Blank
        if (s == "none") return Action.None
        if (s == "trans") return Action.Trans
        if (s in TOKENS || s in PUNC_TOKENS) return Action.Token(s)
        LAYER_CELL.matchEntire(s)?.let { return Action.Switch(it.groupValues[1], it.groupValues[2]) }
        RESERVED_CELL.matchEntire(s)?.let { m ->
            // A malformed mo:/tg:/to:/osl: is still a bad cell; any OTHER well-formed prefix is a future kind: keep it.
            if (m.groupValues[1] in LAYER_OPS) return null
            if (s.length > MAX_UNKNOWN_CELL || s.codePoints().anyMatch { isBadCodePoint(it) }) return null
            return Action.Unknown(s)
        }
        if (s.codePointCount(0, s.length) == 1) {
            val cp = s.codePointAt(0)
            if (isBadCodePoint(cp)) return null
            return if (cp in 'A'.code..'Z'.code) Action.Letter(cp.toChar()) else Action.Literal(s)
        }
        return null
    }

    /** The canonical string for one action (the inverse of [parseCell]). */
    fun cellString(a: Action): String = when (a) {
        Action.Blank -> ""
        Action.None -> "none"
        Action.Trans -> "trans"
        is Action.Letter -> a.ch.toString()
        is Action.Literal -> a.text
        is Action.Token -> a.name
        is Action.Switch -> "${a.op}:${a.id}"
        is Action.Unknown -> a.text
    }

    /** Parses and validates [raw], repairing cells; see the class doc for the error codes. Never throws. */
    fun parse(raw: String): Result = try {
        if (raw.length > MAX_CHARS) fail("too_large")
        else {
            val v = MiniJson.parse(raw)
            if (v !is Map<*, *>) fail("not_json") else check(v)
        }
    } catch (e: MiniJson.Bad) {
        fail("not_json")
    }

    private fun check(root: Map<*, *>): Result {
        if (root["schema"] != SCHEMA) return fail("schema")
        val nameV = root["name"]
        val name = if (nameV == null) "" else (nameV as? String ?: return fail("name"))
        if (name.length > MAX_NAME) return fail("name")
        val layersV = root["layers"] as? List<*> ?: return fail("layers_count")
        if (layersV.size < 1 || layersV.size > MAX_LAYERS) return fail("layers_count")

        var dropped = 0
        val topExtras = collectExtras(root, setOf("schema", "name", "layers")) { dropped++ }
        class Draft(val id: String, val name: String, val rows: List<List<Any?>>?, val extras: Map<String, Any?>)
        val drafts = ArrayList<Draft>()
        val ids = HashSet<String>()
        for ((i, lv) in layersV.withIndex()) {
            val l = lv as? Map<*, *> ?: return fail("layer_shape")
            val id = l["id"] as? String
            if (id == null || !LAYER_ID.matches(id)) return fail("layer_id")
            if (!ids.add(id)) return fail("layer_dup")
            val ln = l["name"]
            val lname = if (ln == null) "" else (ln as? String ?: return fail("layer_name"))
            if (lname.length > MAX_LAYER_NAME) return fail("layer_name")
            val rowsV = l["rows"]
            if (rowsV == null) {
                if (i != 0) return fail("rows_required")
                drafts += Draft(id, lname, null, collectExtras(l, setOf("id", "name", "rows")) { dropped++ })
            } else {
                val rl = rowsV as? List<*> ?: return fail("rows_shape")
                if (rl.size < 1 || rl.size > MAX_ROWS) return fail("rows_shape")
                val rows = ArrayList<List<Any?>>()
                for (r in rl) {
                    val rr = r as? List<*> ?: return fail("rows_shape")
                    if (rr.size < 1 || rr.size > MAX_COLS) return fail("rows_shape")
                    rows += rr
                }
                drafts += Draft(id, lname, rows, collectExtras(l, setOf("id", "name", "rows")) { dropped++ })
            }
        }

        var repairs = 0
        var unknown = 0
        val layers = ArrayList<LayerDef>()
        for (d in drafts) {
            val rows = d.rows?.map { row ->
                row.map { cell ->
                    val a = (cell as? String)?.let { parseCell(it) }
                    // A layer switch must name an existing OTHER layer (tg to itself is the exit cell, so it stays).
                    val bad = a == null ||
                        (a is Action.Switch && (a.id !in ids || (a.id == d.id && a.op != "tg")))
                    if (bad) { repairs++; Action.Blank } else { if (a is Action.Unknown) unknown++; a!! }
                }
            }
            layers += LayerDef(d.id, d.name, rows, d.extras)
        }

        val home = layers[0]
        if (home.rows != null) {
            val seen = HashSet<Char>()
            for (row in home.rows) for (a in row) if (a is Action.Letter && !seen.add(a.ch)) return fail("base_letters_dup")
            if (seen.size != 26) return fail("base_letters_missing")
        }

        // A layer reached by to: or tg: stays until left, so it must contain a way out.
        val sticky = HashSet<String>()
        for (l in layers) l.rows?.forEach { row -> row.forEach { a -> if (a is Action.Switch && (a.op == "to" || a.op == "tg")) sticky += a.id } }
        for ((i, l) in layers.withIndex()) {
            if (i == 0 || l.id !in sticky) continue
            val exit = l.rows!!.any { row -> row.any { a -> a is Action.Switch && ((a.op == "to") || (a.op == "tg" && a.id == l.id)) } }
            if (!exit) return fail("no_exit")
        }

        val km = Keymap(name, layers, topExtras)
        return Result(true, null, km, repairs, unknown, dropped, toJson(km))
    }

    /**
     * The keys of [obj] that this build does not know, in encounter order, as long as each is safe to keep: a plain key
     * name, at most [MAX_EXTRAS] of them, and a value that is JSON, at most [MAX_EXTRA_DEPTH] deep and [MAX_EXTRA_CHARS]
     * long when written, built only from null, booleans, strings, whole numbers and arrays/objects whose keys are not
     * integer-like (JavaScript would reorder those, and the two twins must write the same text). Anything else is dropped
     * and reported through [onDrop].
     */
    private fun collectExtras(obj: Map<*, *>, known: Set<String>, onDrop: () -> Unit): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        for ((k, v) in obj) {
            val key = k as String
            if (key in known) continue
            if (!EXTRA_KEY.matches(key) || key == "__proto__" || out.size >= MAX_EXTRAS || !extraOk(v, 0) ||
                MiniJson.write(v).length > MAX_EXTRA_CHARS) { onDrop(); continue }
            out[key] = v
        }
        return out
    }

    private fun extraOk(v: Any?, depth: Int): Boolean {
        if (depth > MAX_EXTRA_DEPTH) return false
        return when (v) {
            null, is Boolean, is String -> true
            is Double -> v == Math.rint(v) && Math.abs(v) < 1e15
            is List<*> -> v.all { extraOk(it, depth + 1) }
            is Map<*, *> -> v.all { (k, x) -> k is String && !INTEGER_LIKE.matches(k) && k != "__proto__" && extraOk(x, depth + 1) }
            else -> false
        }
    }

    /** The canonical compact JSON of [km]: fixed key order, empty names omitted, every cell a string. */
    fun toJson(km: Keymap): String {
        val layers = km.layers.map { l ->
            val m = LinkedHashMap<String, Any?>()
            m["id"] = l.id
            if (l.name.isNotEmpty()) m["name"] = l.name
            m["rows"] = l.rows?.map { row -> row.map { cellString(it) } }
            for ((k, v) in l.extras) m[k] = v
            m
        }
        val root = LinkedHashMap<String, Any?>()
        root["schema"] = SCHEMA
        if (km.name.isNotEmpty()) root["name"] = km.name
        root["layers"] = layers
        for ((k, v) in km.extras) root[k] = v
        return MiniJson.write(root)
    }

    /** Layer index by id, or -1. */
    fun indexOf(km: Keymap, id: String): Int = km.layers.indexOfFirst { it.id == id }

    /**
     * What a cell does on the layer at [layerIndex] after resolving [Action.Trans] to the home layer (index 0) at the
     * same row/column; a cell outside the home grid, or a home layer that is the live board (rows == null), is a blank.
     */
    fun resolve(km: Keymap, layerIndex: Int, row: Int, col: Int): Action {
        val l = km.layers.getOrNull(layerIndex) ?: return Action.Blank
        val a = l.rows?.getOrNull(row)?.getOrNull(col) ?: return Action.Blank
        if (a != Action.Trans) return a
        if (layerIndex == 0) return Action.Blank
        return km.layers[0].rows?.getOrNull(row)?.getOrNull(col)?.takeIf { it != Action.Trans } ?: Action.Blank
    }

    /** A strict RFC 8259 reader and a compact writer, so the model needs no org.json (which is a stub in a plain unit test). */
    object MiniJson {
        class Bad : Exception()

        fun parse(s: String): Any? {
            val p = Reader(s)
            p.ws()
            val v = p.value(0)
            p.ws()
            if (p.i != s.length) throw Bad()
            return v
        }

        private class Reader(val s: String) {
            var i = 0
            fun ws() { while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++ }
            fun peek(): Char = if (i < s.length) s[i] else throw Bad()
            fun expect(c: Char) { if (peek() != c) throw Bad(); i++ }

            fun value(depth: Int): Any? {
                if (depth > MAX_DEPTH) throw Bad()
                return when (peek()) {
                    '{' -> obj(depth)
                    '[' -> arr(depth)
                    '"' -> str()
                    't' -> lit("true", true)
                    'f' -> lit("false", false)
                    'n' -> lit("null", null)
                    else -> num()
                }
            }

            fun lit(word: String, v: Any?): Any? {
                if (!s.startsWith(word, i)) throw Bad()
                i += word.length
                return v
            }

            fun num(): Any? {
                val st = i
                if (i < s.length && s[i] == '-') i++
                if (i >= s.length) throw Bad()
                if (s[i] == '0') i++
                else if (s[i] in '1'..'9') while (i < s.length && s[i] in '0'..'9') i++
                else throw Bad()
                if (i < s.length && s[i] == '.') {
                    i++
                    val d = i
                    while (i < s.length && s[i] in '0'..'9') i++
                    if (i == d) throw Bad()
                }
                if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                    i++
                    if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                    val d = i
                    while (i < s.length && s[i] in '0'..'9') i++
                    if (i == d) throw Bad()
                }
                return s.substring(st, i).toDoubleOrNull() ?: throw Bad()
            }

            fun str(): String {
                expect('"')
                val sb = StringBuilder()
                while (true) {
                    if (i >= s.length) throw Bad()
                    val c = s[i++]
                    when {
                        c == '"' -> return sb.toString()
                        c < ' ' -> throw Bad()
                        c == '\\' -> {
                            if (i >= s.length) throw Bad()
                            when (s[i++]) {
                                '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                                'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                                'r' -> sb.append('\r'); 't' -> sb.append('\t')
                                'u' -> {
                                    if (i + 4 > s.length) throw Bad()
                                    val h = s.substring(i, i + 4)
                                    if (!h.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw Bad()
                                    sb.append(h.toInt(16).toChar()); i += 4
                                }
                                else -> throw Bad()
                            }
                        }
                        else -> sb.append(c)
                    }
                }
            }

            fun arr(depth: Int): List<Any?> {
                expect('[')
                val out = ArrayList<Any?>()
                ws()
                if (peek() == ']') { i++; return out }
                while (true) {
                    ws(); out += value(depth + 1); ws()
                    if (peek() == ',') { i++; continue }
                    expect(']'); return out
                }
            }

            fun obj(depth: Int): Map<String, Any?> {
                expect('{')
                val out = LinkedHashMap<String, Any?>()
                ws()
                if (peek() == '}') { i++; return out }
                while (true) {
                    ws(); val k = str(); ws(); expect(':'); ws()
                    out[k] = value(depth + 1); ws()
                    if (peek() == ',') { i++; continue }
                    expect('}'); return out
                }
            }
        }

        fun write(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

        private fun w(sb: StringBuilder, v: Any?) {
            when (v) {
                null -> sb.append("null")
                is String -> quote(sb, v)
                is Boolean -> sb.append(v.toString())
                is Number -> sb.append(if (v is Double && v == Math.rint(v) && Math.abs(v) < 1e15) v.toLong().toString() else v.toString())
                is Map<*, *> -> {
                    sb.append('{'); var first = true
                    for ((k, x) in v) { if (!first) sb.append(','); first = false; quote(sb, k as String); sb.append(':'); w(sb, x) }
                    sb.append('}')
                }
                is List<*> -> {
                    sb.append('['); var first = true
                    for (x in v) { if (!first) sb.append(','); first = false; w(sb, x) }
                    sb.append(']')
                }
                else -> throw IllegalArgumentException("not JSON: ${v::class}")
            }
        }

        private fun quote(sb: StringBuilder, s: String) {
            sb.append('"')
            for ((idx, c) in s.withIndex()) {
                when {
                    c == '"' -> sb.append("\\\"")
                    c == '\\' -> sb.append("\\\\")
                    c == '\b' -> sb.append("\\b")
                    c == '\u000C' -> sb.append("\\f")
                    c == '\n' -> sb.append("\\n")
                    c == '\r' -> sb.append("\\r")
                    c == '\t' -> sb.append("\\t")
                    c < ' ' -> sb.append("\\u").append(String.format("%04x", c.code))
                    // A lone surrogate is written as an escape (what JSON.stringify does), a valid pair as itself.
                    Character.isHighSurrogate(c) && idx + 1 < s.length && Character.isLowSurrogate(s[idx + 1]) -> sb.append(c)
                    Character.isLowSurrogate(c) && idx > 0 && Character.isHighSurrogate(s[idx - 1]) -> sb.append(c)
                    Character.isSurrogate(c) -> sb.append("\\u").append(String.format("%04x", c.code))
                    else -> sb.append(c)
                }
            }
            sb.append('"')
        }
    }
}
