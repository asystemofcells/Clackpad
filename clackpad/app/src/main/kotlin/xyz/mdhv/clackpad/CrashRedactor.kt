package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * ROUND 30 (crash recovery) — what may NOT appear in a crash report.
 *
 * The recovery screen promises "No identifiers of any kind" and "you can read every word of it", and
 * the report is built from the throwable. The module cannot know that an exception message quoted an
 * input string, a JSON body, a vault folder, a note's file name or a BYO-AI key — this app can. So
 * [CrashRecovery.install][com.asystemofcells.crashrecovery.CrashRecovery.install] is given [sanitizer], which the
 * module applies to every piece of free text BEFORE it is written: what is on disk, on the screen, in the
 * clipboard and in the mail is already clean, and there is no raw copy to leak.
 *
 * Three layers, cheapest first:
 *  1. EXACT values the user typed into a secret field (BYO key / endpoint, Tenor key, every extension
 *     option) are removed wherever they appear, whatever shape they have. [secretsFrom] reads them at
 *     capture time, so a key changed a second ago is still covered.
 *  2. SHAPES that are secret or personal in any text: key-looking tokens, `Bearer ...`, `key=...`
 *     parameters, URL query strings, `content://` / `file://` addresses (a vault folder), app-private and
 *     shared-storage paths (note titles are file names).
 *  3. FREE TEXT in an exception's own message line: quoted strings, `For input string: ...`, `Value ... of
 *     type`, a JSON fragment, are masked and the line is length-capped. Stack FRAME lines carry only code
 *     locations, so they get layers 1 and 2 only.
 *
 * What this cannot do, said plainly: an exception whose message is an unquoted sentence of typed text
 * passes layer 3 (up to [MAX_LINE] characters). No code in this app builds such a message from typed text;
 * [CrashRedactorTest] pins that for the paths it can reach.
 */
object CrashRedactor {
    const val MASK = "[redacted]"
    /** An exception message line is cut to this many characters (header lines only; frames are untouched). */
    const val MAX_LINE = 200
    private const val MIN_SECRET_LEN = 4

    /** Prefs whose VALUE is a credential or an address that may embed one. */
    private val SECRET_PREF_KEYS = listOf("byo_key", "byo_endpoint", "tenor_key")

    private val URL_QUERY = Regex("""(https?://[^\s?"'<>]+)\?[^\s"'<>]*""")
    private val OPAQUE_URI = Regex("""\b(content|file)://[^\s"'<>]+""", RegexOption.IGNORE_CASE)
    // A note's title is its file name and titles contain spaces, so a path runs to the first ": " or " (" (how the
    // platform words "<path>: open failed" / "<path> (No such file)"), or the end of the line, not to the first space.
    private val APP_PATH = Regex("""(/data/(?:user/\d+|data)/[\w.]+/(?:files|cache|code_cache|shared_prefs|databases|no_backup))/[^\n"'<>]*?(?=:\s|\s\(|[\n"'<>]|$)""")
    private val SHARED_STORAGE = Regex("""(/storage/(?:emulated/\d+|[0-9A-Fa-f-]+)|/sdcard|/mnt/sdcard)/[^\n"'<>]*?(?=:\s|\s\(|[\n"'<>]|$)""")
    private val KEY_VALUE = Regex("""(?i)\b(api[_-]?key|access[_-]?token|auth[_-]?token|token|secret|password|passwd|authorization)(["']?\s*[:=]\s*)([^\s,;&"']+)""")
    private val BEARER = Regex("""(?i)\bbearer\s+[^\s,;"']+""")
    private val TOKEN_SHAPES = listOf(
        Regex("""\b(?:sk|pk|rk)-[A-Za-z0-9_\-]{8,}"""),
        Regex("""\bAIza[0-9A-Za-z_\-]{20,}"""),
        Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.?[A-Za-z0-9_\-]*"""),
        Regex("""[A-Za-z0-9_\-+/=]{32,}"""),
    )
    private val QUOTED = Regex(""""[^"\n]*"""")
    private val INPUT_STRING = Regex("""(?i)(for input string:?|input string:?|unparseable date:?|invalid (?:color|uri|url):?)\s*.*""")
    private val VALUE_OF_TYPE = Regex("""\bValue\s+.+?\s+of type\b""")
    private val JSON_FRAGMENT = Regex("""[{\[].*""")

    /** Every secret string currently stored by the user, to be removed verbatim from report text. */
    fun secretsFrom(prefs: SharedPreferences, secretStore: SharedPreferences? = null): List<String> = runCatching {
        val out = LinkedHashSet<String>()
        for (k in SECRET_PREF_KEYS) {
            // The keys live in their own file since round 30 (SecretPrefs); read it directly so this also works when the crash
            // happens before SecretPrefs.init, and still read the legacy copy in clackpad_prefs.
            runCatching { prefs.getString(k, null) }.getOrNull()?.trim()?.let { out += it }
            runCatching { secretStore?.getString(k, null) }.getOrNull()?.trim()?.let { out += it }
        }
        // Extension options: a text field, a folder grant (content://), a template. All user data.
        for ((k, v) in prefs.all) if (k.startsWith("ext.") && v is String) out += v.trim()
        out.filter { it.length >= MIN_SECRET_LEN }.sortedByDescending { it.length }
    }.getOrDefault(emptyList())

    /** The function handed to CrashRecovery.install: reads the secrets at call time, then [redact]s. */
    fun sanitizer(context: Context): (String) -> String {
        val app = context.applicationContext ?: context
        return { text ->
            val secrets = runCatching {
                secretsFrom(
                    app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE),
                    app.getSharedPreferences(SecretPrefs.FILE, Context.MODE_PRIVATE),
                )
            }.getOrDefault(emptyList())
            redact(text, secrets)
        }
    }

    /** [text] with secrets, personal addresses and quoted free text masked; see the class doc for the layers. */
    fun redact(text: String, secrets: Collection<String> = emptyList()): String {
        if (text.isEmpty()) return text
        val sb = StringBuilder(text.length)
        var first = true
        for (line in text.split('\n')) {
            if (!first) sb.append('\n')
            first = false
            sb.append(redactLine(line, secrets))
        }
        return sb.toString()
    }

    private fun isFrame(line: String): Boolean {
        val t = line.trimStart()
        return t.startsWith("at ") || (t.startsWith("... ") && t.endsWith(" more"))
    }

    private fun redactLine(line: String, secrets: Collection<String>): String {
        var s = line
        for (secret in secrets) if (secret.isNotEmpty() && s.contains(secret)) s = s.replace(secret, MASK)
        s = OPAQUE_URI.replace(s) { "${it.groupValues[1]}://$MASK" }
        s = URL_QUERY.replace(s) { "${it.groupValues[1]}?$MASK" }
        s = APP_PATH.replace(s) { "${it.groupValues[1]}/$MASK" }
        s = SHARED_STORAGE.replace(s) { "${it.groupValues[1]}/$MASK" }
        if (isFrame(line)) return s
        s = KEY_VALUE.replace(s) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        s = BEARER.replace(s, "Bearer $MASK")
        for (shape in TOKEN_SHAPES) s = shape.replace(s, MASK)
        s = INPUT_STRING.replace(s) { "${it.groupValues[1]} $MASK" }
        s = VALUE_OF_TYPE.replace(s, "Value $MASK of type")
        s = QUOTED.replace(s, "\"$MASK\"")
        // A JSON body quoted into a message ("... of {"a":...") — but not the bracket of a frame or an "[I" array type.
        val brace = s.indexOfFirst { it == '{' }
        if (brace >= 0) s = s.substring(0, brace) + JSON_FRAGMENT.replace(s.substring(brace), "{$MASK}")
        return if (s.length > MAX_LINE) s.take(MAX_LINE) + "…" else s
    }
}
