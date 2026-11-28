package xyz.mdhv.clackpad

import java.io.File
import java.io.InputStream

/**
 * Pure input guards for the places where text or a Uri crosses the app boundary: the exported activities' intents
 * (NoteOpenActivity, SettingsActivity's file-manager VIEW), the keyboard WebView's `openUri` bridge and the smart-action
 * chips. Android-free on purpose so a plain JUnit test covers them. docs/SECURITY.md lists every entry point.
 */
object IntentGuards {
    /** Schemes the keyboard may hand to another app. Everything else (intent:, javascript:, file:, content: ...) is refused. */
    private val VIEW_SCHEMES = setOf("http", "https", "tel", "mailto", "geo", "sms", "smsto", "market")

    /** The one `content:` target the smart-action "date" chip uses (open the calendar at a time). */
    private const val CALENDAR_PREFIX = "content://com.android.calendar/"

    const val MAX_VIEW_URI = 2048

    /** A config file is a few hundred KB at most when fully loaded; anything past this is not one. */
    const val MAX_CONFIG_BYTES = 2 * 1024 * 1024

    fun isSafeViewUri(uri: String?): Boolean {
        if (uri.isNullOrEmpty() || uri.length > MAX_VIEW_URI) return false
        if (uri.any { it < ' ' || it == '\u007f' }) return false
        val scheme = uri.substringBefore(':', "").lowercase()
        if (scheme.isEmpty() || scheme.length == uri.length) return false
        if (scheme == "content") return uri.lowercase().startsWith(CALENDAR_PREFIX)
        return scheme in VIEW_SCHEMES
    }

    /** True when [child] resolves to a place strictly inside [dir] (canonical, so `..` and symlinks do not escape;
     *  the trailing separator stops `/files/gifs-evil` passing as inside `/files/gifs`). */
    fun isInside(dir: File, child: File): Boolean = runCatching {
        val root = dir.canonicalPath.trimEnd(File.separatorChar) + File.separator
        child.canonicalPath.startsWith(root)
    }.getOrDefault(false)

    /** Reads [input] fully as UTF-8, or returns null once it passes [max] bytes (never holds more than [max] + one buffer). */
    fun readTextBounded(input: InputStream, max: Int = MAX_CONFIG_BYTES): String? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    /** A `file:` Uri naming something under the app's own data directory: a hostile VIEW intent could use one to make the
     *  app read (and later "Save back" over) its own private files. External paths (`/sdcard/...`) are unaffected. */
    fun isOwnPrivateFile(dataDir: File, scheme: String?, path: String?): Boolean =
        scheme.equals("file", ignoreCase = true) && path != null && isInside(dataDir, File(path))
}
