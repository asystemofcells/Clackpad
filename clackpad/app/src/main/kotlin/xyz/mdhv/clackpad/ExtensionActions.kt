package xyz.mdhv.clackpad

import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What the host hands an action when the USER makes an explicit gesture (a tap on an extension button): the text the
 * user just typed and the selection, read by the host under the privacy gate. [blocked] is true in a password,
 * incognito or never-learn field: then NOTHING was read and no extension receives typed text (the same
 * [JotCapture.blocked] rule Jot and Analytics use). Extensions never poll; this exists only for the length of one tap.
 */
class ExtGestureContext(val blocked: Boolean, val typed: String?, val selection: String?) {
    companion object {
        val NONE = ExtGestureContext(blocked = false, typed = null, selection = null)
        val BLOCKED = ExtGestureContext(blocked = true, typed = null, selection = null)
    }
}

/** Every side effect an action can have, behind a seam: real Android in [AndroidExtensionActionEnv], fakes in tests. */
interface ExtActionEnv {
    fun clipboardText(): String?
    fun insertText(text: String): Boolean
    fun openUri(uri: String): Boolean
    fun saveToFolder(folderUri: String, fileName: String, content: String, append: Boolean): Boolean
    fun share(text: String, subject: String): Boolean
    fun copy(text: String): Boolean
    fun launchPage(extId: String, page: String): Boolean
    fun nowMillis(): Long = System.currentTimeMillis()
}

enum class ExtRefusal { PRIVATE_FIELD, NO_PERMISSION, UNKNOWN_ACTION, NOTHING_TYPED, NO_FOLDER, BAD_URI, TOO_LONG }

sealed class ActionResult {
    object Done : ActionResult()
    class Refused(val why: ExtRefusal) : ActionResult()
    /** The side effect itself failed (no app handles the link, the folder is gone). Counts toward auto-disable. */
    object Failed : ActionResult()
}

enum class ExtEscape { TEXT, URI, FILENAME }

/**
 * Template expansion for `{{variables}}`. Rules (docs/EXTENSIONS.md states them to developers):
 *  - ONE PASS, NO RECURSION: a value is inserted verbatim and never scanned again, so a clipboard that contains
 *    `{{typed}}` stays that literal text.
 *  - ESCAPING BY CONTEXT: [ExtEscape.URI] percent-encodes every value as UTF-8 (so a typed `&` or `#` cannot add a
 *    query parameter); [ExtEscape.FILENAME] drops path separators and reserved characters; [ExtEscape.TEXT] is verbatim.
 *    Literal template text is the author's own and is never altered.
 *  - A variable the host does not define is rejected at validation; at run time an unresolved name expands to "".
 */
object ExtTemplateEngine {
    private val TOKEN = Regex("""\{\{\s*([^{}]*?)\s*\}\}""")
    const val MAX_TEXT = 100_000
    const val MAX_URI = 8_000

    fun expand(template: String, escape: ExtEscape, resolve: (String) -> String?): String =
        TOKEN.replace(template) { m -> escape(resolve(m.groupValues[1]).orEmpty(), escape) }

    fun escape(v: String, e: ExtEscape): String = when (e) {
        ExtEscape.TEXT -> v
        ExtEscape.URI -> uriEncode(v)
        ExtEscape.FILENAME -> fileName(v)
    }

    fun uriEncode(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (b in s.toByteArray(StandardCharsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            if ((c in 'A'.code..'Z'.code) || (c in 'a'.code..'z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code) sb.append(c.toChar())
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }

    fun fileName(s: String): String {
        val cleaned = s.map { if (it < ' ' || it in "/\\:*?\"<>|") ' ' else it }.joinToString("")
            .replace(Regex("\\s+"), " ").trim().trimStart('.').take(80).trim()
        return cleaned
    }
}

/**
 * Executes the declared action types. Each one is implemented by the host; the extension only chooses WHICH and
 * supplies templates. Every refusal is decided here, in this order: permission, privacy gate, content, destination.
 *
 * The permission checks repeat what [ExtensionManifestParser] already proved at install: the parser is the gate the
 * user relies on, this is the belt to its braces, so a registry entry that somehow bypassed validation still cannot act.
 */
class ActionRunner(private val env: ExtActionEnv) {

    fun run(ext: ExtensionRegistry.Live, actionId: String, params: Map<String, String>, gesture: ExtGestureContext): ActionResult {
        val spec = ext.manifest.action(actionId) ?: return ActionResult.Refused(ExtRefusal.UNKNOWN_ACTION)
        val perms = ext.manifest.permissions.toSet()
        val templates = templatesOf(spec)
        val used = templates.flatMap { ExtTemplate.tokens(it) }.toSet()
        val usesPrivate = used.any { it == "typed" || it == "selection" || it == "clipboard" }

        // Permission: every template variable and the action type itself.
        for (t in templates) if (!perms.containsAll(ExtTemplate.requiredPermissions(t))) return ActionResult.Refused(ExtRefusal.NO_PERMISSION)
        if (spec is ActionSpec.Copy && ExtPerm.CLIPBOARD !in perms) return ActionResult.Refused(ExtRefusal.NO_PERMISSION)
        if (spec is ActionSpec.SaveToFolder && ExtPerm.FOLDER_WRITE !in perms) return ActionResult.Refused(ExtRefusal.NO_PERMISSION)

        // Privacy gate: no typed text, selection or clipboard reaches an extension from a private field.
        if (usesPrivate && gesture.blocked) return ActionResult.Refused(ExtRefusal.PRIVATE_FIELD)

        // Defence in depth: a blocked gesture carries no text, and whatever a buggy host put there is ignored.
        val canRead = ExtPerm.TYPED_READ in perms && !gesture.blocked
        val typed = if (canRead) gesture.typed.orEmpty() else ""
        val selection = if (canRead) gesture.selection.orEmpty() else ""
        val clip = if ("clipboard" in used && ExtPerm.CLIPBOARD in perms) env.clipboardText().orEmpty() else ""
        if (("typed" in used || "selection" in used) && typed.isBlank() && selection.isBlank()) return ActionResult.Refused(ExtRefusal.NOTHING_TYPED)

        val now = Date(env.nowMillis())
        fun resolve(name: String): String? = when {
            name == "typed" -> typed.take(ExtTemplateEngine.MAX_TEXT)
            name == "selection" -> selection.take(ExtTemplateEngine.MAX_TEXT)
            name == "clipboard" -> clip.take(ExtTemplateEngine.MAX_TEXT)
            name == "title" -> params["title"] ?: titleOf(typed.ifBlank { selection }, now)
            name == "date" -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
            name == "time" -> SimpleDateFormat("HH:mm", Locale.US).format(now)
            name == "datetime" -> SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(now)
            name.startsWith("config.") -> name.removePrefix("config.").let { k ->
                if (ext.manifest.field(k)?.type == ConfigType.FOLDER) "" else ext.config[k]
            }
            name.startsWith("param.") -> params[name.removePrefix("param.")]
            else -> null
        }

        return when (spec) {
            is ActionSpec.InsertText -> text(spec.template, ::resolve)?.let { done(env.insertText(it)) } ?: ActionResult.Refused(ExtRefusal.TOO_LONG)
            is ActionSpec.Copy -> text(spec.template, ::resolve)?.let { done(env.copy(it)) } ?: ActionResult.Refused(ExtRefusal.TOO_LONG)
            is ActionSpec.Share -> {
                val body = text(spec.template, ::resolve) ?: return ActionResult.Refused(ExtRefusal.TOO_LONG)
                done(env.share(body, ExtTemplateEngine.expand(spec.subject, ExtEscape.TEXT, ::resolve).take(100)))
            }
            is ActionSpec.OpenUri -> {
                val uri = ExtTemplateEngine.expand(spec.uriTemplate, ExtEscape.URI, ::resolve)
                if (uri.length > ExtTemplateEngine.MAX_URI) return ActionResult.Refused(ExtRefusal.TOO_LONG)
                val scheme = uri.substringBefore(':', "").lowercase()
                if (scheme !in ExtensionLimits.URI_SCHEMES || ExtPerm.uri(scheme) !in perms || uri.any { it <= ' ' || it == '\u007f' })
                    return ActionResult.Refused(ExtRefusal.BAD_URI)
                done(env.openUri(uri))
            }
            is ActionSpec.SaveToFolder -> {
                val folder = ext.config[spec.folderKey]
                if (folder.isNullOrEmpty()) return ActionResult.Refused(ExtRefusal.NO_FOLDER)
                val name = ExtTemplateEngine.expand(spec.fileName, ExtEscape.FILENAME, ::resolve).let { ExtTemplateEngine.fileName(it) }
                    .ifEmpty { "note.md" }
                val body = text(spec.template, ::resolve) ?: return ActionResult.Refused(ExtRefusal.TOO_LONG)
                done(env.saveToFolder(folder, name, body, spec.append))
            }
            is ActionSpec.LaunchPage -> done(env.launchPage(ext.extId, spec.page))
        }
    }

    private fun done(ok: Boolean): ActionResult = if (ok) ActionResult.Done else ActionResult.Failed

    private fun text(template: String, resolve: (String) -> String?): String? =
        ExtTemplateEngine.expand(template, ExtEscape.TEXT, resolve).takeIf { it.length <= ExtTemplateEngine.MAX_TEXT }

    private fun templatesOf(spec: ActionSpec): List<String> = when (spec) {
        is ActionSpec.InsertText -> listOf(spec.template)
        is ActionSpec.Copy -> listOf(spec.template)
        is ActionSpec.Share -> listOf(spec.template, spec.subject)
        is ActionSpec.OpenUri -> listOf(spec.uriTemplate)
        is ActionSpec.SaveToFolder -> listOf(spec.template, spec.fileName)
        is ActionSpec.LaunchPage -> emptyList()
    }

    /** First non-blank line, shortened: the default {{title}}. With no text at all, a dated placeholder. */
    fun titleOf(text: String, now: Date): String {
        val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
            ?.replace(Regex("^#+\\s*"), "").orEmpty()
        return if (first.isEmpty()) "Note " + SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(now)
        else if (first.length <= 60) first else first.take(60).trimEnd()
    }
}
