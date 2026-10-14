package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * WAVE D TAB — TRANSFORM. Pure, deterministic (no AI/network) text
 * transforms, ported function-for-function from `assets/keyboard.html`'s
 * `TRANSFORMS`/`TRANSFORM_GROUPS` tables (~12393-12422) — see
 * [ToolsTabTransform] for the tab that hosts these.
 *
 * ANDROID-FREE: everything here is a pure `String -> String` function over
 * plain JVM types — no `android.*` import, no [ToolsHost] dependency — so
 * [TextTransformsTest] runs on a bare JVM, same discipline as
 * [SkinTokens]/[ToolsNavLayout]. `org.json` (used only by [jsonPrettyPrint])
 * is not an Android class: it ships as the platform's own JSON implementation
 * at runtime (main sourceSet compiles against it via `android.jar`, same as
 * every other `org.json` caller in this codebase — see `RecoveryHelpers.kt`
 * et al.) and as a real, plain-JVM library on the unit-test classpath via
 * `testImplementation("org.json:json:...")` (see `app/build.gradle.kts`) —
 * so it costs nothing to keep this file Android-free.
 */
object TextTransforms {

    /** One transform: a stable [id] (the key `doTransform(key)`/
     *  `TRANSFORMS[key]` use), its full [label] (the accessibility name of
     *  its option in [ToolsTabTransform.ROWS]), and the pure rewrite
     *  function itself. */
    data class Transform(val id: String, val label: String, val fn: (String) -> String)

    // ── xformWords/xformCamel/xformPascal/xformSnake/xformKebab/xformTitle
    //    (keyboard.html ~12393-12398) ─────────────────────────────────────

    private val CAMEL_BOUNDARY = Regex("([a-z0-9])([A-Z])")
    private val WORD_SPLIT = Regex("[\\s_-]+")

    /** `xformWords(t)`: split on camelCase boundaries, whitespace, `_`, `-`. */
    fun words(t: String): List<String> =
        t.replace(CAMEL_BOUNDARY, "$1 $2").split(WORD_SPLIT).filter { it.isNotEmpty() }

    /** `xformCamel(t)`. */
    fun camel(t: String): String {
        val w = words(t).map { it.lowercase() }
        return w.mapIndexed { i, x -> if (i == 0) x else x.replaceFirstChar { c -> c.uppercaseChar() } }.joinToString("")
    }

    /** `xformPascal(t)`. */
    fun pascal(t: String): String =
        words(t).joinToString("") { w -> w.lowercase().replaceFirstChar { c -> c.uppercaseChar() } }

    /** `xformSnake(t)`. */
    fun snake(t: String): String = words(t).joinToString("_") { it.lowercase() }

    /** `xformKebab(t)`. */
    fun kebab(t: String): String = words(t).joinToString("-") { it.lowercase() }

    private val TITLE_WORD = Regex("\\w\\S*")

    // xformTitle(t): t.replace(regex-word-then-non-space, w -> w[0].toUpperCase() + w.slice(1).toLowerCase())
    // (kept as a plain comment, not KDoc — the JS regex literal's trailing
    // "*/" would otherwise close this doc comment early).
    fun title(t: String): String = TITLE_WORD.replace(t) { m ->
        val w = m.value
        w[0].uppercaseChar() + w.substring(1).lowercase()
    }

    // ── Lines group (keyboard.html TRANSFORMS.trim/sortlines/dedupe/joinlines) ──

    private val TRAILING_HTAB = Regex("[ \\t]+$", RegexOption.MULTILINE)
    private val LEADING_HTAB = Regex("^[ \\t]+", RegexOption.MULTILINE)
    private val TRIPLE_NEWLINE = Regex("\\n{3,}")

    fun trim(t: String): String =
        t.replace(TRAILING_HTAB, "").replace(LEADING_HTAB, "").replace(TRIPLE_NEWLINE, "\n\n").trim()

    /** `t.split('\n').sort().join('\n')` — Kotlin's default [Comparable]
     *  order on [String] compares UTF-16 code units, same as JS's default
     *  `Array.sort()` (which stringifies then compares by UTF-16 code unit). */
    fun sortLines(t: String): String = t.split("\n").sorted().joinToString("\n")

    fun dedupeLines(t: String): String {
        val seen = HashSet<String>()
        return t.split("\n").filter { seen.add(it) }.joinToString("\n")
    }

    fun joinLines(t: String): String =
        t.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    // ── Encode / Decode group ────────────────────────────────────────────

    // encodeURIComponent's unreserved set: A-Z a-z 0-9 - _ . ! ~ * ' ( )
    private val URI_UNRESERVED = BooleanArray(128).also { arr ->
        for (c in 'A'..'Z') arr[c.code] = true
        for (c in 'a'..'z') arr[c.code] = true
        for (c in '0'..'9') arr[c.code] = true
        for (c in "-_.!~*'()") arr[c.code] = true
    }

    /** Byte-level port of `encodeURIComponent` — escapes every UTF-8 byte
     *  outside the unreserved set as `%XX` (uppercase hex), leaving the
     *  unreserved ASCII characters (all single-byte in UTF-8) untouched. */
    fun uriEncodeComponent(s: String): String {
        val bytes = s.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v < 128 && URI_UNRESERVED[v]) sb.append(v.toChar())
            else sb.append('%').append("%02X".format(v))
        }
        return sb.toString()
    }

    /** Byte-level port of `decodeURIComponent` — percent-decodes `%XX`
     *  sequences as raw bytes (assembled and interpreted as UTF-8 wherever
     *  they run together), leaves every other character (INCLUDING a
     *  literal `+`, unlike `java.net.URLDecoder`'s form-encoding rules)
     *  untouched, and throws on a malformed escape — same as the browser's
     *  `URIError`, caught by every `TRANSFORMS` entry that calls it. */
    fun uriDecodeComponent(s: String): String {
        val out = StringBuilder()
        val byteBuf = ByteArrayOutputStream()
        fun flush() {
            if (byteBuf.size() > 0) {
                out.append(String(byteBuf.toByteArray(), Charsets.UTF_8))
                byteBuf.reset()
            }
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) throw IllegalArgumentException("truncated escape")
                val hex = s.substring(i + 1, i + 3)
                val byte = hex.toInt(16) // throws NumberFormatException on non-hex
                byteBuf.write(byte)
                i += 3
            } else {
                flush()
                out.append(c)
                i += 1
            }
        }
        flush()
        return out.toString()
    }

    /** `btoa(unescape(encodeURIComponent(t)))` — net effect: base64 of the
     *  UTF-8 bytes of [t]. */
    fun base64Encode(t: String): String = Base64.getEncoder().encodeToString(t.toByteArray(Charsets.UTF_8))

    /** `decodeURIComponent(escape(atob(t)))` — net effect: base64-decode,
     *  then interpret the bytes as UTF-8 text. */
    fun base64Decode(t: String): String = String(Base64.getDecoder().decode(t), Charsets.UTF_8)

    /**
     * `JSON.stringify(JSON.parse(t),null,2)`. Ported via `org.json` — see
     * the class doc for why that's still "Android-free" here.
     *
     * DELIBERATELY OBJECT/ARRAY ONLY (unlike `JSON.parse`, which also
     * accepts a bare scalar like `"5"` or `"true"`): `org.json`'s
     * [JSONTokener.nextValue] is lenient about a top-level bare word — it
     * happily reads an entire non-JSON string like `"not json"` as a plain
     * JSON *string* value instead of throwing, which would silently turn
     * "malformed input" into "successfully quoted" and defeat the
     * `TRANSFORMS.jsonfmt` try/catch's whole point. Routing through the
     * [JSONObject]/[JSONArray] `String` constructors instead — which DO
     * throw [org.json.JSONException] for anything not shaped like `{...}`/
     * `[...]` — gives the strict "valid JSON or fall back unchanged"
     * behaviour this button is actually for (pretty-printing a pasted JSON
     * blob), at the cost of not reformatting a lone scalar — an edge case
     * `keyboard.html`'s own button is not really used for either.
     *
     * KEY ORDER CAVEAT: `org.json`'s [JSONObject] does not preserve
     * insertion order the way JS's `JSON.parse`/`JSON.stringify` do — its
     * `toString(2)` emits object keys in whatever order its internal map
     * iterates (this library version: alphabetical), not the original
     * source order. Accepted as-is: this is a formatting nicety
     * (indentation/line breaks), not a data transform, and a byte-exact
     * key-order match against a browser's V8 engine is not achievable
     * without shipping a whole second JSON parser.
     */
    fun jsonPrettyPrint(t: String): String {
        val trimmed = t.trim()
        return when {
            trimmed.startsWith("[") -> JSONArray(t).toString(2)
            trimmed.startsWith("{") -> JSONObject(t).toString(2)
            else -> throw IllegalArgumentException("not a JSON object/array")
        }
    }

    // ── TRANSFORMS / TRANSFORM_GROUPS (keyboard.html ~12399-12422) ────────
    // Every fn below swallows its own errors exactly like the JS
    // `try{ out=spec.fn(text); }catch(e){ out=text; }` wrapper in
    // doTransform() — see [TransformTabView.applyTransform] which is the
    // ACTUAL call site of that try/catch (kept there, not here, so a unit
    // test can tell "the pure function threw" from "the fallback kicked in"
    // if it ever needs to).

    val TRANSFORMS: LinkedHashMap<String, Transform> = linkedMapOf(
        "upper" to Transform("upper", "UPPERCASE") { it.uppercase() },
        "lower" to Transform("lower", "lowercase") { it.lowercase() },
        "title" to Transform("title", "Title Case", ::title),
        "camel" to Transform("camel", "camelCase", ::camel),
        "pascal" to Transform("pascal", "PascalCase", ::pascal),
        "snake" to Transform("snake", "snake_case", ::snake),
        "kebab" to Transform("kebab", "kebab-case", ::kebab),
        "constant" to Transform("constant", "CONSTANT_CASE") { snake(it).uppercase() },
        "trim" to Transform("trim", "Trim whitespace", ::trim),
        "sortlines" to Transform("sortlines", "Sort lines", ::sortLines),
        "dedupe" to Transform("dedupe", "Dedupe lines", ::dedupeLines),
        "joinlines" to Transform("joinlines", "Join lines", ::joinLines),
        "urlenc" to Transform("urlenc", "URL encode", ::uriEncodeComponent),
        "urldec" to Transform("urldec", "URL decode", ::uriDecodeComponent),
        "b64enc" to Transform("b64enc", "Base64 encode", ::base64Encode),
        "b64dec" to Transform("b64dec", "Base64 decode", ::base64Decode),
        "jsonfmt" to Transform("jsonfmt", "JSON pretty-print", ::jsonPrettyPrint),
    )

    /** `TRANSFORM_GROUPS` — category label to its ordered key list, in the
     *  exact order `renderTransformTab()`'s category tabs show them. */
    val GROUPS: List<Pair<String, List<String>>> = listOf(
        "Case" to listOf("upper", "lower", "title", "camel", "pascal", "snake", "kebab", "constant"),
        "Lines" to listOf("trim", "sortlines", "dedupe", "joinlines"),
        "Encode / Decode" to listOf("urlenc", "urldec", "b64enc", "b64dec", "jsonfmt"),
    )

    /** Runs [key]'s transform on [text], catching any exception and
     *  returning [text] unchanged — mirrors `doTransform`'s own
     *  `try{...}catch(e){ out=text; }`. Returns `null` (a genuine no-op,
     *  same as `doTransform`'s `if(!spec) return;`) for an unknown [key]. */
    fun apply(key: String, text: String): String? {
        val spec = TRANSFORMS[key] ?: return null
        return try { spec.fn(text) } catch (e: Exception) { text }
    }
}
