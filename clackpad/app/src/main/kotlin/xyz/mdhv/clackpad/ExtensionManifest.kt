package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * CLACKPAD EXTENSIONS: the manifest (`extension.json`, schema `clackpad-extension/1`) as plain data, and the strict
 * parser/validator that produces it. Android-free (org.json only) so it is unit-tested on the JVM with many malformed
 * fixtures, and mirrored by `clackpad/extensions-sdk/validate.mjs` for developers. docs/EXTENSIONS.md is the reference.
 *
 * DECLARATIVE ONLY. Nothing in a manifest is code: every contribution is data the HOST renders or executes through its
 * own implementation of a fixed set of extension points. The parser is deliberately strict: an unknown key, an unknown
 * permission, an unknown action type, a template variable the host does not define, or a template that needs a
 * permission the manifest does not declare is an ERROR, never a warning, so what installs is exactly what was reviewed.
 */
object ExtensionLimits {
    const val SCHEMA = "clackpad-extension/1"
    const val PACKAGE_MAX_BYTES = 5 * 1024 * 1024
    const val MAX_ENTRIES = 200
    const val MAX_ENTRY_BYTES = 5 * 1024 * 1024
    /** Sum of every entry once inflated: the zip-bomb ceiling (a 5 MB package may not unpack to more). */
    const val MAX_UNPACKED_BYTES = 16 * 1024 * 1024
    const val MAX_PATH_CHARS = 160
    const val MANIFEST_MAX_BYTES = 256 * 1024
    const val ICON_MAX_BYTES = 64 * 1024
    const val MAX_PERMISSIONS = 16
    const val MAX_NET_HOSTS = 8
    const val MAX_CONFIG_FIELDS = 24
    const val MAX_TOOLS_TABS = 4
    const val MAX_ACTIONS = 32
    const val MAX_UI_NODES = 60
    const val MAX_UI_DEPTH = 3
    const val MAX_LIST_ITEMS = 24
    const val MAX_THEMES = 4
    const val MAX_TEMPLATE_CHARS = 4000
    const val MAX_PARAMS = 8
    /** Forbidden by extension, whatever the entry is called: no native or Dalvik code ever rides in a package. */
    val FORBIDDEN_EXTENSIONS = setOf("dex", "so", "apk", "jar", "class", "odex", "vdex", "aar", "oat", "art")
    val URI_SCHEMES = setOf("obsidian", "logseq", "https", "mailto", "geo")
}

data class ExtIssue(val path: String, val message: String) {
    override fun toString() = if (path.isEmpty()) message else "$path: $message"
}

data class ExtLocalized(val name: String?, val description: String?)

enum class ConfigType(val wire: String) {
    TOGGLE("toggle"), CHOICE("choice"), TEXT("text"), NUMBER("number"), COLOR("color"), FOLDER("folder");
    companion object { fun of(s: String) = values().firstOrNull { it.wire == s } }
}

data class ConfigChoice(val value: String, val label: String)

/** One option field of an extension (toggle, choice, text, number, color, folder). The stored value is always a string. */
data class ConfigField(
    val key: String,
    val type: ConfigType,
    val label: String,
    val default: String?,
    val choices: List<ConfigChoice> = emptyList(),
    val min: Double? = null,
    val max: Double? = null,
    val maxLength: Int = 200,
    /** A text option whose value is itself a small template (`{{date}} {{title}}`), expanded when `{{config.key}}` uses it. */
    val template: Boolean = false,
)

sealed class UiNode {
    data class Text(val text: String, val style: String) : UiNode()
    data class Button(val label: String, val action: String, val params: Map<String, String>, val primary: Boolean) : UiNode()
    data class Row(val children: List<Button>) : UiNode()
    data class ListNode(val items: List<ListItem>) : UiNode()
    /** A text option bound to config [key]: shown read-only on the panel; edited in the extension's page in Settings. */
    data class Field(val key: String, val label: String, val empty: String = "") : UiNode()
    object Divider : UiNode()
}

data class ListItem(val label: String, val action: String, val params: Map<String, String>)

data class ToolsTabSpec(val id: String, val title: String, val icon: String, val ui: List<UiNode>)

sealed class ActionSpec {
    abstract val id: String
    abstract val label: String
    abstract val quick: Boolean
    data class InsertText(override val id: String, override val label: String, override val quick: Boolean, val template: String) : ActionSpec()
    data class OpenUri(override val id: String, override val label: String, override val quick: Boolean, val uriTemplate: String) : ActionSpec()
    data class SaveToFolder(
        override val id: String, override val label: String, override val quick: Boolean,
        val folderKey: String, val fileName: String, val template: String, val append: Boolean,
        /** Append only when the choice option [appendKey] currently holds one of [appendIn] (else a new file is created). */
        val appendKey: String? = null, val appendIn: List<String> = emptyList(),
    ) : ActionSpec()
    /** Opens this extension's own page in Clackpad Settings (its options and permissions). No data leaves; needs no permission. */
    data class OpenSettings(override val id: String, override val label: String, override val quick: Boolean) : ActionSpec()
    data class Share(override val id: String, override val label: String, override val quick: Boolean, val template: String, val subject: String) : ActionSpec()
    data class Copy(override val id: String, override val label: String, override val quick: Boolean, val template: String) : ActionSpec()
    data class LaunchPage(override val id: String, override val label: String, override val quick: Boolean, val page: String) : ActionSpec()
    val typeName: String get() = when (this) {
        is InsertText -> "insertText"; is OpenUri -> "openUri"; is SaveToFolder -> "saveToFolder"
        is Share -> "share"; is Copy -> "copyToClipboard"; is LaunchPage -> "launchExtensionPage"
        is OpenSettings -> "openSettings"
    }
}

data class SuggestionSurfaceSpec(
    val surface: String,
    val fontSizeSp: Int,
    val colorRole: String,
    val maxCandidates: Int,
    val placement: List<Int>,
    val gesture: String,
    val showOnLandscape: Boolean,
    val acceptSource: String,
    /** `above-next-letter` (each word over the key it would type next, the default) or `even` (spread across the chosen frets). */
    val layout: String = "above-next-letter",
    /** True keeps the built-in strip beside the frets; false lets the extension's frets replace it. The manifest may also
     *  say it as `replaceStrip` (its inverse); both names read the same field, see [replaceStrip]. */
    val keepStrip: Boolean = true,
    /** `plate` (a raised plate on the bar, the default) or `text` (the classic plain-text look: no plate, the word hangs on the fret). */
    val look: String = "plate",
    /** Surface field -> config key: the user's option overrides the declared value (see [resolved]). */
    val fromConfig: Map<String, String> = emptyMap(),
) {
    /** Alias of `!keepStrip`: the strip's candidate chips give way while the frets show the same words. */
    val replaceStrip: Boolean get() = !keepStrip
    /** The effective values once the user's options are applied; a value that does not fit its field falls back to the declared one. */
    fun resolved(config: Map<String, String>): SuggestionSurfaceSpec {
        fun v(field: String) = fromConfig[field]?.let { config[it] }
        return copy(
            fontSizeSp = v("fontSize")?.toDoubleOrNull()?.toInt()?.takeIf { it in 8..18 } ?: fontSizeSp,
            colorRole = v("colorRole")?.takeIf { it in COLOR_ROLES } ?: colorRole,
            maxCandidates = v("maxCandidates")?.toDoubleOrNull()?.toInt()?.takeIf { it in 1..5 } ?: maxCandidates,
            gesture = v("gesture")?.takeIf { it in GESTURES } ?: gesture,
            layout = v("layout")?.takeIf { it in LAYOUTS } ?: layout,
            keepStrip = v("keepStrip")?.let { it == "true" } ?: keepStrip,
            look = v("look")?.takeIf { it in LOOKS } ?: look,
            showOnLandscape = v("showOnLandscape")?.let { it == "true" } ?: showOnLandscape,
        )
    }
    companion object {
        val COLOR_ROLES = setOf("text", "accent", "dim")
        val GESTURES = setOf("tap", "flick-up", "both")
        val LAYOUTS = setOf("even", "above-next-letter")
        val LOOKS = setOf("plate", "text")
        /** The surface fields a config option may drive, and the config type each one needs. */
        val BINDABLE = mapOf(
            "fontSize" to ConfigType.NUMBER, "maxCandidates" to ConfigType.NUMBER, "colorRole" to ConfigType.CHOICE,
            "gesture" to ConfigType.CHOICE, "layout" to ConfigType.CHOICE, "look" to ConfigType.CHOICE, "keepStrip" to ConfigType.TOGGLE, "showOnLandscape" to ConfigType.TOGGLE,
        )
    }
}

data class ThemeContribution(val file: String?, val inlineJson: String?)

data class ExtensionManifest(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val homepage: String?,
    val license: String?,
    val description: String,
    val minClackpad: Int,
    val icon: String?,
    val permissions: List<String>,
    val config: List<ConfigField>,
    val i18n: Map<String, ExtLocalized>,
    val themes: List<ThemeContribution>,
    val toolsTabs: List<ToolsTabSpec>,
    val actions: List<ActionSpec>,
    val suggestionSurfaces: List<SuggestionSurfaceSpec>,
) {
    /** Package paths this manifest points at (pages, theme files, icon); the package check requires each to exist. */
    val referencedFiles: List<String>
        get() = listOfNotNull(icon) + themes.mapNotNull { it.file } + actions.filterIsInstance<ActionSpec.LaunchPage>().map { it.page }

    fun displayName(locale: String): String = localized(locale)?.name ?: name
    fun displayDescription(locale: String): String = localized(locale)?.description ?: description
    private fun localized(locale: String): ExtLocalized? = i18n[locale] ?: i18n[locale.substringBefore('-')]

    fun action(id: String): ActionSpec? = actions.firstOrNull { it.id == id }
    fun field(key: String): ConfigField? = config.firstOrNull { it.key == key }
}

class ManifestResult(val manifest: ExtensionManifest?, val issues: List<ExtIssue>) {
    val ok: Boolean get() = manifest != null && issues.isEmpty()
}

/** `{{name}}` templates: the variable vocabulary, parsing, and the permission each variable implies. */
object ExtTemplate {
    val SIMPLE_VARS = setOf("clipboard", "selection", "typed", "title", "date", "time", "datetime")
    // Unambiguous on purpose: `\s*(..*?)\s*` is cubic on "{{" plus thousands of spaces; the name is trimmed in code instead.
    private val TOKEN = Regex("""\{\{([^{}]*)\}\}""")
    internal fun trimWs(s: String) = s.trim { it == ' ' || it in "\t\n\u000B\u000C\r" }
    private val CONFIG_VAR = Regex("""config\.([a-z][A-Za-z0-9_]{0,31})""")
    private val PARAM_VAR = Regex("""param\.([a-z][A-Za-z0-9_]{0,31})""")

    /** `{{#config.key}}..{{/config.key}}` shows its body when the option is on/non-empty; `{{^..}}` when it is not; `=value` tests a choice. */
    val SECTION_TOKEN = Regex("""([#^/])config\.([a-z][A-Za-z0-9_]{0,31})(?:=([A-Za-z0-9_-]{1,40}))?""")
    /** Variables a template-valued option (`"template": true`) may use: nothing that reads the user's text or other options. */
    val RESTRICTED_VARS = setOf("title", "date", "time", "datetime")

    fun tokens(template: String): List<String> = TOKEN.findAll(template).map { trimWs(it.groupValues[1]) }.toList()

    fun isSection(token: String) = token.isNotEmpty() && token[0] in "#^/"

    /** Problems of an option value that is itself a template: syntax plus the restricted vocabulary. */
    fun restrictedProblems(template: String): List<String> {
        val out = ArrayList(problems(template))
        for (t in tokens(template)) if (t !in RESTRICTED_VARS && !PARAM_VAR.matches(t)) out += "{{$t}} is not allowed in an option template (only title, date, time, datetime, param.*)"
        return out
    }

    /** Problems with the template's syntax and variable names alone (permissions are checked separately). */
    fun problems(template: String): List<String> {
        val out = ArrayList<String>()
        if (template.length > ExtensionLimits.MAX_TEMPLATE_CHARS) out += "template longer than ${ExtensionLimits.MAX_TEMPLATE_CHARS} characters"
        val stripped = TOKEN.replace(template, "")
        if (stripped.contains("{{") || stripped.contains("}}")) out += "unbalanced {{ }}"
        val open = ArrayList<String>()
        for (t in tokens(template)) {
            if (isSection(t)) {
                val m = SECTION_TOKEN.matchEntire(t)
                if (m == null) { out += "bad section {{$t}} (use {{#config.key}}, {{#config.key=value}}, {{^config.key}} and {{/config.key}})"; continue }
                val id = m.groupValues[2] + (m.groupValues[3].let { if (it.isEmpty()) "" else "=$it" })
                if (m.groupValues[1] == "/") { if (open.lastOrNull() == id) open.removeAt(open.size - 1) else out += "{{/config.$id}} closes a section that is not open" }
                else open += id
                continue
            }
            if (t in SIMPLE_VARS || CONFIG_VAR.matches(t) || PARAM_VAR.matches(t)) continue
            out += "unknown template variable {{$t}}"
        }
        if (open.isNotEmpty()) out += "section {{#config.${open.last()}}} is never closed"
        if (out.size > 8) return out.take(8)
        return out
    }

    fun configKeys(template: String): List<String> = tokens(template).mapNotNull {
        CONFIG_VAR.matchEntire(it)?.groupValues?.get(1) ?: SECTION_TOKEN.matchEntire(it)?.groupValues?.get(2)
    }

    /** Permissions a template needs: {{typed}} / {{selection}} need `typed:read`; {{clipboard}} needs `clipboard`. */
    fun requiredPermissions(template: String): Set<String> {
        val out = HashSet<String>()
        for (t in tokens(template)) when (t) {
            "typed", "selection" -> out += ExtPerm.TYPED_READ
            "clipboard" -> out += ExtPerm.CLIPBOARD
        }
        return out
    }
}

object ExtensionManifestParser {
    private val ID = Regex("""[a-z][a-z0-9-]*(\.[a-z][a-z0-9-]*)+""")
    private val SEMVER = Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[0-9A-Za-z]+(\.[0-9A-Za-z]+)*)?""")
    private val KEY = Regex("""[a-z][A-Za-z0-9_]{0,31}""")
    private val LOCALE = Regex("""[a-z]{2,3}(-[A-Z]{2})?""")
    private val COLOR = Regex("""#[0-9A-Fa-f]{6}""")
    private val ITEM_ID = Regex("""[a-z][A-Za-z0-9_-]{0,31}""")
    private val HOST = Regex("""[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+""")
    private val TOP_KEYS = setOf(
        "schema", "id", "name", "version", "author", "homepage", "license", "description", "minClackpad", "icon",
        "contributes", "permissions", "config", "i18n",
    )
    private val CONTRIB_KEYS = setOf("theme", "toolsTab", "action", "suggestionSurface", "settingsPage")

    fun parse(text: String, hostVersion: Int = Int.MAX_VALUE): ManifestResult {
        if (text.length > ExtensionLimits.MANIFEST_MAX_BYTES) return ManifestResult(null, listOf(ExtIssue("", "extension.json is larger than 256 KB")))
        val root = try { JSONObject(text) } catch (e: JSONException) {
            return ManifestResult(null, listOf(ExtIssue("", "extension.json is not valid JSON")))
        } catch (e: Exception) {
            return ManifestResult(null, listOf(ExtIssue("", "extension.json could not be read")))
        } catch (e: StackOverflowError) {   // thousands of nested brackets: the platform parser recurses
            return ManifestResult(null, listOf(ExtIssue("", "extension.json is nested too deeply")))
        }
        return V(hostVersion).run(root)
    }

    private class V(val hostVersion: Int) {
        val issues = ArrayList<ExtIssue>()
        fun err(path: String, msg: String) { issues += ExtIssue(path, msg) }

        fun str(o: JSONObject, k: String, path: String, max: Int, required: Boolean = true): String? {
            if (!o.has(k) || o.isNull(k)) { if (required) err("$path$k", "is required"); return null }
            val v = o.get(k)
            if (v !is String) { err("$path$k", "must be a string"); return null }
            if (v.isBlank() && required) { err("$path$k", "must not be empty"); return null }
            if (v.length > max) { err("$path$k", "longer than $max characters"); return null }
            if (v.any { it < ' ' && it != '\n' }) { err("$path$k", "contains control characters"); return null }
            return v
        }

        fun unknownKeys(o: JSONObject, allowed: Set<String>, path: String) {
            val it = o.keys()
            while (it.hasNext()) { val k = it.next(); if (k !in allowed) err(if (path.isEmpty()) k else "$path.$k", "unknown key") }
        }

        fun path(p: String, where: String): Boolean {
            val bad = p.isEmpty() || p.length > ExtensionLimits.MAX_PATH_CHARS || p.startsWith("/") || p.contains("\\") ||
                p.split('/').any { it == ".." || it == "." || it.isEmpty() } || p.any { it < ' ' || it == ':' }
            if (bad) err(where, "is not a safe relative path inside the package")
            return !bad
        }

        fun run(o: JSONObject): ManifestResult {
            unknownKeys(o, TOP_KEYS, "")
            val schema = str(o, "schema", "", 40)
            if (schema != null && schema != ExtensionLimits.SCHEMA) err("schema", "must be \"${ExtensionLimits.SCHEMA}\"")
            val id = str(o, "id", "", 64)
            if (id != null && !ID.matches(id)) err("id", "must be reverse-DNS in lower case, e.g. com.example.hello")
            val name = str(o, "name", "", 40)
            val version = str(o, "version", "", 32)
            if (version != null && !SEMVER.matches(version)) err("version", "must be semver, e.g. 1.2.0 (no build metadata)")
            val author = str(o, "author", "", 60)
            val homepage = str(o, "homepage", "", 200, required = false)
            if (homepage != null && !homepage.startsWith("https://")) err("homepage", "must be an https:// URL")
            val license = str(o, "license", "", 40, required = false)
            val description = str(o, "description", "", 140)
            var minVer = 1
            if (!o.has("minClackpad")) err("minClackpad", "is required")
            else {
                val m = o.opt("minClackpad")
                if (m !is Int || m < 1) err("minClackpad", "must be a positive integer (a Clackpad versionCode)")
                else { minVer = m; if (m > hostVersion) err("minClackpad", "needs Clackpad build $m or newer (this is $hostVersion)") }
            }
            val icon = str(o, "icon", "", ExtensionLimits.MAX_PATH_CHARS, required = false)
            if (icon != null && path(icon, "icon") && !icon.endsWith(".png")) err("icon", "must be a .png file")

            val perms = permissions(o)
            val config = ArrayList<ConfigField>()
            o.optJSONArray("config")?.let { configFields(it, "config", config) }
            if (o.has("config") && o.optJSONArray("config") == null) err("config", "must be an array")
            val i18n = i18n(o)

            val themes = ArrayList<ThemeContribution>()
            val tabs = ArrayList<ToolsTabSpec>()
            val actions = ArrayList<ActionSpec>()
            val surfaces = ArrayList<SuggestionSurfaceSpec>()
            val c = o.optJSONObject("contributes")
            if (!o.has("contributes") || c == null) err("contributes", "is required and must be an object")
            else {
                unknownKeys(c, CONTRIB_KEYS, "contributes")
                arr(c, "theme", "contributes.theme", ExtensionLimits.MAX_THEMES)?.let { a ->
                    for (i in 0 until a.length()) theme(a.optJSONObject(i), "contributes.theme[$i]", themes)
                }
                c.optJSONObject("settingsPage")?.let { sp ->
                    unknownKeys(sp, setOf("title", "fields"), "contributes.settingsPage")
                    sp.optJSONArray("fields")?.let { configFields(it, "contributes.settingsPage.fields", config) }
                        ?: err("contributes.settingsPage.fields", "is required and must be an array")
                } ?: if (c.has("settingsPage")) err("contributes.settingsPage", "must be an object") else Unit
                if (config.size > ExtensionLimits.MAX_CONFIG_FIELDS) err("config", "more than ${ExtensionLimits.MAX_CONFIG_FIELDS} fields")
                arr(c, "action", "contributes.action", ExtensionLimits.MAX_ACTIONS)?.let { a ->
                    for (i in 0 until a.length()) action(a.optJSONObject(i), "contributes.action[$i]", actions)
                }
                arr(c, "toolsTab", "contributes.toolsTab", ExtensionLimits.MAX_TOOLS_TABS)?.let { a ->
                    for (i in 0 until a.length()) tab(a.optJSONObject(i), "contributes.toolsTab[$i]", tabs)
                }
                arr(c, "suggestionSurface", "contributes.suggestionSurface", 4)?.let { a ->
                    for (i in 0 until a.length()) surface(a.optJSONObject(i), "contributes.suggestionSurface[$i]", surfaces)
                }
                if (themes.isEmpty() && tabs.isEmpty() && actions.isEmpty() && surfaces.isEmpty() && config.isEmpty() && issues.isEmpty())
                    err("contributes", "declares nothing: add at least one contribution")
            }
            crossCheck(perms, config, actions, tabs, surfaces)
            if (issues.isNotEmpty() || id == null || name == null || version == null || author == null || description == null)
                return ManifestResult(null, issues)
            return ManifestResult(
                ExtensionManifest(id, name, version, author, homepage, license, description, minVer, icon, perms, config, i18n, themes, tabs, actions, surfaces),
                issues,
            )
        }

        fun arr(o: JSONObject, k: String, path: String, max: Int): JSONArray? {
            if (!o.has(k)) return null
            val a = o.optJSONArray(k) ?: run { err(path, "must be an array"); return null }
            if (a.length() > max) { err(path, "more than $max entries"); return null }
            return a
        }

        fun permissions(o: JSONObject): List<String> {
            if (!o.has("permissions")) return emptyList()
            val a = o.optJSONArray("permissions") ?: run { err("permissions", "must be an array"); return emptyList() }
            if (a.length() > ExtensionLimits.MAX_PERMISSIONS) err("permissions", "more than ${ExtensionLimits.MAX_PERMISSIONS} entries")
            val out = LinkedHashSet<String>()
            var hosts = 0
            for (i in 0 until a.length()) {
                val p = a.opt(i) as? String
                if (p == null) { err("permissions[$i]", "must be a string"); continue }
                if (!ExtPerm.isKnown(p)) { err("permissions[$i]", "unknown permission \"$p\""); continue }
                if (p.startsWith("net:") && ++hosts > ExtensionLimits.MAX_NET_HOSTS) err("permissions[$i]", "more than ${ExtensionLimits.MAX_NET_HOSTS} net hosts")
                if (!out.add(p)) err("permissions[$i]", "duplicate permission \"$p\"")
            }
            return out.toList()
        }

        fun i18n(o: JSONObject): Map<String, ExtLocalized> {
            if (!o.has("i18n")) return emptyMap()
            val m = o.optJSONObject("i18n") ?: run { err("i18n", "must be an object"); return emptyMap() }
            val out = LinkedHashMap<String, ExtLocalized>()
            val it = m.keys()
            while (it.hasNext()) {
                val loc = it.next()
                if (!LOCALE.matches(loc)) { err("i18n.$loc", "is not a locale tag like es or pt-BR"); continue }
                val e = m.optJSONObject(loc)
                if (e == null) { err("i18n.$loc", "must be an object"); continue }
                unknownKeys(e, setOf("name", "description"), "i18n.$loc")
                out[loc] = ExtLocalized(str(e, "name", "i18n.$loc.", 40, false), str(e, "description", "i18n.$loc.", 140, false))
            }
            return out
        }

        fun configFields(a: JSONArray, path: String, out: MutableList<ConfigField>) {
            for (i in 0 until a.length()) {
                val p = "$path[$i]"
                val f = a.optJSONObject(i)
                if (f == null) { err(p, "must be an object"); continue }
                unknownKeys(f, setOf("key", "type", "label", "default", "options", "min", "max", "maxLength", "template"), p)
                val key = str(f, "key", "$p.", 32)
                if (key != null && !KEY.matches(key)) err("$p.key", "must match [a-z][A-Za-z0-9_]{0,31}")
                if (key != null && out.any { it.key == key }) err("$p.key", "duplicate config key \"$key\"")
                val typeS = str(f, "type", "$p.", 16)
                val type = typeS?.let { ConfigType.of(it) }
                if (typeS != null && type == null) err("$p.type", "unknown field type \"$typeS\"")
                val label = str(f, "label", "$p.", 40)
                if (key == null || type == null || label == null) continue
                var default: String? = null
                if (f.has("default")) {
                    val d = f.get("default")
                    when (type) {
                        ConfigType.TOGGLE -> if (d is Boolean) default = d.toString() else err("$p.default", "must be true or false")
                        ConfigType.NUMBER -> if (d is Number) default = d.toString() else err("$p.default", "must be a number")
                        ConfigType.COLOR -> if (d is String && COLOR.matches(d)) default = d else err("$p.default", "must be #RRGGBB")
                        ConfigType.FOLDER -> err("$p.default", "a folder has no default (the user picks it)")
                        else -> if (d is String && d.length <= 500) default = d else err("$p.default", "must be a string of at most 500 characters")
                    }
                }
                val choices = ArrayList<ConfigChoice>()
                if (type == ConfigType.CHOICE) {
                    val opts = f.optJSONArray("options")
                    if (opts == null || opts.length() == 0 || opts.length() > 24) err("$p.options", "a choice needs 1 to 24 options")
                    else for (j in 0 until opts.length()) {
                        val oo = opts.optJSONObject(j)
                        if (oo == null) { err("$p.options[$j]", "must be an object"); continue }
                        unknownKeys(oo, setOf("value", "label"), "$p.options[$j]")
                        val v = str(oo, "value", "$p.options[$j].", 40); val l = str(oo, "label", "$p.options[$j].", 40)
                        if (v != null && l != null) choices += ConfigChoice(v, l)
                    }
                    if (default != null && choices.none { it.value == default }) err("$p.default", "is not one of the options")
                } else if (f.has("options")) err("$p.options", "only a choice has options")
                var min: Double? = null; var max: Double? = null
                if (type == ConfigType.NUMBER) {
                    if (f.has("min")) (f.opt("min") as? Number)?.let { min = it.toDouble() } ?: err("$p.min", "must be a number")
                    if (f.has("max")) (f.opt("max") as? Number)?.let { max = it.toDouble() } ?: err("$p.max", "must be a number")
                    val lo = min; val hi = max
                    if (lo != null && hi != null && lo > hi) err("$p.min", "is greater than max")
                    val d = default?.toDoubleOrNull()
                    if (d != null && ((lo != null && d < lo) || (hi != null && d > hi))) err("$p.default", "is outside min..max")
                } else if (f.has("min") || f.has("max")) err("$p.min", "only a number has min/max")
                var maxLength = 200
                if (f.has("maxLength")) {
                    val ml = f.opt("maxLength")
                    if (type != ConfigType.TEXT) err("$p.maxLength", "only a text field has maxLength")
                    else if (ml !is Int || ml < 1 || ml > 500) err("$p.maxLength", "must be 1 to 500")
                    else maxLength = ml
                }
                if (default != null && type == ConfigType.TEXT && default.length > maxLength) err("$p.default", "longer than maxLength")
                var isTemplate = false
                if (f.has("template")) {
                    val tv = f.opt("template")
                    if (type != ConfigType.TEXT) err("$p.template", "only a text field can be a template")
                    else if (tv !is Boolean) err("$p.template", "must be true or false")
                    else {
                        isTemplate = tv
                        if (tv && default != null) for (pr in ExtTemplate.restrictedProblems(default)) err("$p.default", pr)
                    }
                }
                out += ConfigField(key, type, label, default, choices, min, max, maxLength, isTemplate)
            }
        }

        fun theme(t: JSONObject?, path: String, out: MutableList<ThemeContribution>) {
            if (t == null) { err(path, "must be an object"); return }
            unknownKeys(t, setOf("file", "pack"), path)
            val file = str(t, "file", "$path.", ExtensionLimits.MAX_PATH_CHARS, false)
            val pack = t.optJSONObject("pack")
            if ((file == null) == (pack == null)) { err(path, "give exactly one of file (a path to a clackpad-theme/1 JSON in the package) or pack (the theme inline)"); return }
            if (file != null) {
                if (path(file, "$path.file") && !file.endsWith(".json")) err("$path.file", "must be a .json file")
                out += ThemeContribution(file, null)
            } else {
                // The theme engine is the authority on its own format: the same parser that registers the pack checks it here.
                if (pack!!.optString("format") != ThemeLimits.FORMAT) err("$path.pack.format", "must be \"clackpad-theme/1\"")
                else ThemeParser.parseJson(pack.toString()).let { r -> if (r.pack == null) err("$path.pack", "not a valid clackpad-theme/1 pack: ${r.errors.firstOrNull() ?: "invalid"}") }
                out += ThemeContribution(null, pack.toString())
            }
        }

        fun params(o: JSONObject, path: String): Map<String, String> {
            val p = o.optJSONObject("params") ?: run { if (o.has("params")) err("$path.params", "must be an object"); return emptyMap() }
            if (p.length() > ExtensionLimits.MAX_PARAMS) err("$path.params", "more than ${ExtensionLimits.MAX_PARAMS} params")
            val out = LinkedHashMap<String, String>()
            val it = p.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!KEY.matches(k)) { err("$path.params.$k", "param names match [a-z][A-Za-z0-9_]{0,31}"); continue }
                val v = p.opt(k)
                if (v is String && v.length <= 200) out[k] = v else err("$path.params.$k", "must be a string of at most 200 characters")
            }
            return out
        }

        fun action(a: JSONObject?, path: String, out: MutableList<ActionSpec>) {
            if (a == null) { err(path, "must be an object"); return }
            val id = str(a, "id", "$path.", 32)
            if (id != null && !ITEM_ID.matches(id)) err("$path.id", "must match [a-z][A-Za-z0-9_-]{0,31}")
            if (id != null && out.any { it.id == id }) err("$path.id", "duplicate action id \"$id\"")
            val type = str(a, "type", "$path.", 24)
            val label = str(a, "label", "$path.", 40, required = false) ?: id.orEmpty()
            val quick = a.optBoolean("quick", false)
            fun tmpl(k: String, required: Boolean = true): String? {
                val t = str(a, k, "$path.", ExtensionLimits.MAX_TEMPLATE_CHARS, required) ?: return null
                for (pr in ExtTemplate.problems(t)) err("$path.$k", pr)
                return t
            }
            if (id == null || type == null) return
            val common = setOf("id", "type", "label", "quick")
            when (type) {
                "insertText" -> { unknownKeys(a, common + "template", path); tmpl("template")?.let { out += ActionSpec.InsertText(id, label, quick, it) } }
                "openUri" -> { unknownKeys(a, common + "uriTemplate", path); tmpl("uriTemplate")?.let { out += ActionSpec.OpenUri(id, label, quick, it) } }
                "copyToClipboard" -> { unknownKeys(a, common + "template", path); tmpl("template")?.let { out += ActionSpec.Copy(id, label, quick, it) } }
                "share" -> {
                    unknownKeys(a, common + setOf("template", "subject"), path)
                    val t = tmpl("template"); val s = str(a, "subject", "$path.", 100, false) ?: ""
                    if (s.isNotEmpty()) for (pr in ExtTemplate.problems(s)) err("$path.subject", pr)
                    if (t != null) out += ActionSpec.Share(id, label, quick, t, s)
                }
                "saveToFolder" -> {
                    unknownKeys(a, common + setOf("folder", "fileName", "template", "mode", "appendWhen"), path)
                    val folder = str(a, "folder", "$path.", 32)
                    val fn = tmpl("fileName", false) ?: "{{title}}.md"
                    val t = tmpl("template")
                    val mode = str(a, "mode", "$path.", 10, false) ?: "create"
                    if (mode != "append" && mode != "create") err("$path.mode", "must be append or create")
                    var aKey: String? = null; var aIn = emptyList<String>()
                    if (a.has("appendWhen")) {
                        val aw = a.optJSONObject("appendWhen")
                        if (aw == null) err("$path.appendWhen", "must be an object {\"config\": key, \"in\": [values]}")
                        else {
                            unknownKeys(aw, setOf("config", "in"), "$path.appendWhen")
                            if (a.has("mode")) err("$path.appendWhen", "use either mode or appendWhen, not both")
                            aKey = str(aw, "config", "$path.appendWhen.", 32)
                            val ia = aw.optJSONArray("in")
                            if (ia == null || ia.length() == 0 || ia.length() > 24) err("$path.appendWhen.in", "1 to 24 option values")
                            else aIn = (0 until ia.length()).mapNotNull { i -> (ia.opt(i) as? String)?.takeIf { it.length in 1..40 } ?: run { err("$path.appendWhen.in[$i]", "must be a short string"); null } }
                        }
                    }
                    if (folder != null && t != null) out += ActionSpec.SaveToFolder(id, label, quick, folder, fn, t, mode == "append", aKey, aIn)
                }
                "openSettings" -> { unknownKeys(a, common, path); out += ActionSpec.OpenSettings(id, label, quick) }
                "launchExtensionPage" -> {
                    unknownKeys(a, common + "page", path)
                    val pg = str(a, "page", "$path.", ExtensionLimits.MAX_PATH_CHARS)
                    if (pg != null && path(pg, "$path.page")) {
                        if (!pg.endsWith(".html")) err("$path.page", "must be an .html file in the package") else out += ActionSpec.LaunchPage(id, label, quick, pg)
                    }
                }
                else -> err("$path.type", "unknown action type \"$type\"")
            }
        }

        fun btn(b: JSONObject?, path: String): UiNode.Button? {
            if (b == null) { err(path, "must be an object"); return null }
            unknownKeys(b, setOf("type", "label", "action", "params", "primary"), path)
            val label = str(b, "label", "$path.", 40); val action = str(b, "action", "$path.", 32)
            if (label == null || action == null) return null
            return UiNode.Button(label, action, params(b, path), b.optBoolean("primary", false))
        }

        var nodes = 0
        fun node(n: JSONObject?, path: String, depth: Int): UiNode? {
            if (n == null) { err(path, "must be an object"); return null }
            if (++nodes > ExtensionLimits.MAX_UI_NODES) { if (nodes == ExtensionLimits.MAX_UI_NODES + 1) err(path, "more than ${ExtensionLimits.MAX_UI_NODES} UI elements"); return null }
            if (depth > ExtensionLimits.MAX_UI_DEPTH) { err(path, "nested deeper than ${ExtensionLimits.MAX_UI_DEPTH}"); return null }
            return when (val type = str(n, "type", "$path.", 12)) {
                "text" -> {
                    unknownKeys(n, setOf("type", "text", "style"), path)
                    val t = str(n, "text", "$path.", 400); val s = str(n, "style", "$path.", 8, false) ?: "body"
                    if (s !in setOf("title", "body", "caption")) err("$path.style", "must be title, body or caption")
                    if (t != null) UiNode.Text(t, s) else null
                }
                "button" -> btn(n, path)
                "row" -> {
                    unknownKeys(n, setOf("type", "children"), path)
                    val ch = n.optJSONArray("children")
                    if (ch == null || ch.length() == 0 || ch.length() > 3) { err("$path.children", "a row holds 1 to 3 buttons"); null }
                    else {
                        val bs = ArrayList<UiNode.Button>()
                        for (i in 0 until ch.length()) {
                            val cj = ch.optJSONObject(i)
                            if (cj?.optString("type") != "button") { err("$path.children[$i]", "a row holds only buttons"); continue }
                            btn(cj, "$path.children[$i]")?.let { bs += it }
                        }
                        UiNode.Row(bs)
                    }
                }
                "list" -> {
                    unknownKeys(n, setOf("type", "items"), path)
                    val its = n.optJSONArray("items")
                    if (its == null || its.length() == 0 || its.length() > ExtensionLimits.MAX_LIST_ITEMS) { err("$path.items", "a list holds 1 to ${ExtensionLimits.MAX_LIST_ITEMS} items"); null }
                    else {
                        val li = ArrayList<ListItem>()
                        for (i in 0 until its.length()) {
                            val ij = its.optJSONObject(i)
                            if (ij == null) { err("$path.items[$i]", "must be an object"); continue }
                            unknownKeys(ij, setOf("label", "action", "params"), "$path.items[$i]")
                            val l = str(ij, "label", "$path.items[$i].", 60); val a = str(ij, "action", "$path.items[$i].", 32)
                            if (l != null && a != null) li += ListItem(l, a, params(ij, "$path.items[$i]"))
                        }
                        UiNode.ListNode(li)
                    }
                }
                "field" -> {
                    unknownKeys(n, setOf("type", "config", "label", "empty"), path)
                    val k = str(n, "config", "$path.", 32); val l = str(n, "label", "$path.", 40)
                    val em = str(n, "empty", "$path.", 40, false).orEmpty()
                    if (k != null && l != null) UiNode.Field(k, l, em) else null
                }
                "divider" -> { unknownKeys(n, setOf("type"), path); UiNode.Divider }
                null -> null
                else -> { err("$path.type", "unknown UI element \"$type\""); null }
            }
        }

        fun tab(t: JSONObject?, path: String, out: MutableList<ToolsTabSpec>) {
            if (t == null) { err(path, "must be an object"); return }
            unknownKeys(t, setOf("id", "title", "icon", "ui"), path)
            val id = str(t, "id", "$path.", 32)
            if (id != null && !ITEM_ID.matches(id)) err("$path.id", "must match [a-z][A-Za-z0-9_-]{0,31}")
            if (id != null && out.any { it.id == id }) err("$path.id", "duplicate tab id \"$id\"")
            val title = str(t, "title", "$path.", 14)
            val icon = str(t, "icon", "$path.", 4)
            val ui = t.optJSONArray("ui")
            if (ui == null || ui.length() == 0) { err("$path.ui", "is required: a non-empty array of UI elements"); return }
            nodes = 0
            val list = ArrayList<UiNode>()
            for (i in 0 until ui.length()) node(ui.optJSONObject(i), "$path.ui[$i]", 1)?.let { list += it }
            if (id != null && title != null && icon != null) out += ToolsTabSpec(id, title, icon, list)
        }

        fun surface(s: JSONObject?, path: String, out: MutableList<SuggestionSurfaceSpec>) {
            if (s == null) { err(path, "must be an object"); return }
            unknownKeys(s, setOf("surface", "fontSize", "colorRole", "maxCandidates", "placement", "gesture", "showOnLandscape", "acceptSource", "layout", "keepStrip", "fromConfig", "replaceStrip", "look"), path)
            val surface = str(s, "surface", "$path.", 16)
            if (surface != null && surface != "frets") err("$path.surface", "the only surface is \"frets\"")
            val fs = s.opt("fontSize") ?: 12
            if (fs !is Int || fs < 8 || fs > 18) err("$path.fontSize", "must be an integer 8 to 18 (sp)")
            val role = str(s, "colorRole", "$path.", 10, false) ?: "text"
            if (role !in setOf("text", "accent", "dim")) err("$path.colorRole", "must be text, accent or dim")
            val mc = s.opt("maxCandidates") ?: 3
            if (mc !is Int || mc < 1 || mc > 5) err("$path.maxCandidates", "must be an integer 1 to 5")
            val placement = ArrayList<Int>()
            val pa = s.optJSONArray("placement")
            if (s.has("placement") && pa == null) err("$path.placement", "must be an array of fret numbers")
            if (pa != null) for (i in 0 until pa.length()) {
                val v = pa.opt(i)
                if (v !is Int || v < 0 || v > 2) err("$path.placement[$i]", "a fret number is 0, 1 or 2 (top to bottom)")
                else if (v in placement) err("$path.placement[$i]", "duplicate fret $v") else placement += v
            }
            if (pa == null) placement += listOf(0, 1, 2)
            val gesture = str(s, "gesture", "$path.", 10, false) ?: "tap"
            if (gesture !in setOf("tap", "flick-up", "both")) err("$path.gesture", "must be tap, flick-up or both")
            val land = s.opt("showOnLandscape") ?: true
            if (land !is Boolean) err("$path.showOnLandscape", "must be true or false")
            val src = str(s, "acceptSource", "$path.", 10, false) ?: "host"
            if (src != "host") err("$path.acceptSource", "must be \"host\": the keyboard supplies the candidates, extensions never do")
            val keep0 = s.opt("keepStrip"); val rep0 = s.opt("replaceStrip")
            if (keep0 != null && keep0 !is Boolean) err("$path.keepStrip", "must be true or false")
            if (rep0 != null && rep0 !is Boolean) err("$path.replaceStrip", "must be true or false")
            if (keep0 is Boolean && rep0 is Boolean && keep0 == rep0) err("$path.replaceStrip", "contradicts keepStrip (replaceStrip is the inverse of keepStrip: say one, or make them opposite)")
            val keep: Boolean = (keep0 as? Boolean) ?: (rep0 as? Boolean)?.not() ?: true
            val layout = str(s, "layout", "$path.", 20, false) ?: "above-next-letter"
            if (layout !in SuggestionSurfaceSpec.LAYOUTS) err("$path.layout", "must be even or above-next-letter")
            val look = str(s, "look", "$path.", 10, false) ?: "plate"
            if (look !in SuggestionSurfaceSpec.LOOKS) err("$path.look", "must be plate or text")
            val bind = LinkedHashMap<String, String>()
            if (s.has("fromConfig")) {
                val fc = s.optJSONObject("fromConfig")
                if (fc == null) err("$path.fromConfig", "must be an object {surface field: config key}")
                else {
                    val it = fc.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        if (k !in SuggestionSurfaceSpec.BINDABLE) { err("$path.fromConfig.$k", "cannot be driven by an option (one of: ${SuggestionSurfaceSpec.BINDABLE.keys.joinToString()})"); continue }
                        val v = fc.opt(k)
                        if (v is String && KEY.matches(v)) bind[k] = v else err("$path.fromConfig.$k", "must be a config key")
                    }
                }
            }
            if (surface == "frets" && fs is Int && mc is Int && land is Boolean)
                out += SuggestionSurfaceSpec(surface, fs, role, mc, placement.sorted(), gesture, land, src, layout, keep, look, bind)
        }

        fun crossCheck(perms: List<String>, config: List<ConfigField>, actions: List<ActionSpec>, tabs: List<ToolsTabSpec>, surfaces: List<SuggestionSurfaceSpec>) {
            val have = perms.toSet()
            fun need(p: String, path: String, why: String) { if (p !in have) err(path, "$why needs the \"$p\" permission") }
            fun checkTemplate(t: String, path: String) {
                for (p in ExtTemplate.requiredPermissions(t)) need(p, path, "this template")
                for (k in ExtTemplate.configKeys(t)) if (config.none { it.key == k }) err(path, "{{config.$k}} names a config field that does not exist")
            }
            for ((i, a) in actions.withIndex()) {
                val p = "contributes.action[$i]"
                when (a) {
                    is ActionSpec.InsertText -> checkTemplate(a.template, "$p.template")
                    is ActionSpec.Copy -> { need(ExtPerm.CLIPBOARD, p, "copyToClipboard"); checkTemplate(a.template, "$p.template") }
                    is ActionSpec.Share -> { checkTemplate(a.template, "$p.template"); checkTemplate(a.subject, "$p.subject") }
                    is ActionSpec.OpenUri -> {
                        checkTemplate(a.uriTemplate, "$p.uriTemplate")
                        val scheme = a.uriTemplate.substringBefore(':', "").lowercase()
                        if (a.uriTemplate.indexOf(':') <= 0 || scheme.contains("{{") || scheme !in ExtensionLimits.URI_SCHEMES)
                            err("$p.uriTemplate", "must start with a literal scheme from: ${ExtensionLimits.URI_SCHEMES.sorted().joinToString()}")
                        else need("uri:$scheme", "$p.uriTemplate", "a $scheme: link")
                    }
                    is ActionSpec.SaveToFolder -> {
                        need(ExtPerm.FOLDER_WRITE, p, "saveToFolder")
                        checkTemplate(a.template, "$p.template"); checkTemplate(a.fileName, "$p.fileName")
                        if (config.firstOrNull { it.key == a.folderKey }?.type != ConfigType.FOLDER)
                            err("$p.folder", "must name a config field of type folder (\"${a.folderKey}\" is not one)")
                    }
                    is ActionSpec.LaunchPage, is ActionSpec.OpenSettings -> {}
                }
                if (a is ActionSpec.SaveToFolder && a.appendKey != null) {
                    val f = config.firstOrNull { it.key == a.appendKey }
                    if (f?.type != ConfigType.CHOICE) err("$p.appendWhen.config", "must name a choice option (\"${a.appendKey}\" is not one)")
                    else for (v in a.appendIn) if (f.choices.none { it.value == v }) err("$p.appendWhen.in", "\"$v\" is not an option of ${a.appendKey}")
                }
            }
            val actionIds = actions.map { it.id }.toSet()
            fun checkAction(id: String, path: String) { if (id !in actionIds) err(path, "unknown action \"$id\"") }
            for ((ti, t) in tabs.withIndex()) {
                fun walk(n: UiNode, path: String) {
                    when (n) {
                        is UiNode.Button -> checkAction(n.action, "$path.action")
                        is UiNode.Row -> n.children.forEachIndexed { i, b -> checkAction(b.action, "$path.children[$i].action") }
                        is UiNode.ListNode -> n.items.forEachIndexed { i, b -> checkAction(b.action, "$path.items[$i].action") }
                        is UiNode.Field -> if (config.none { it.key == n.key }) err("$path.config", "names a config field that does not exist")
                        else -> {}
                    }
                }
                t.ui.forEachIndexed { i, n -> walk(n, "contributes.toolsTab[$ti].ui[$i]") }
            }
            if (surfaces.isNotEmpty()) need(ExtPerm.SUGGESTIONS_SURFACE, "contributes.suggestionSurface", "a suggestion surface")
            for ((si, sp) in surfaces.withIndex()) for ((field, key) in sp.fromConfig) {
                val cf = config.firstOrNull { it.key == key }
                val want = SuggestionSurfaceSpec.BINDABLE.getValue(field)
                if (cf == null) err("contributes.suggestionSurface[$si].fromConfig.$field", "names a config field that does not exist")
                else if (cf.type != want) err("contributes.suggestionSurface[$si].fromConfig.$field", "needs a ${want.wire} option (\"$key\" is ${cf.type.wire})")
                else if (cf.type == ConfigType.CHOICE) {
                    val ok = when (field) { "colorRole" -> SuggestionSurfaceSpec.COLOR_ROLES; "gesture" -> SuggestionSurfaceSpec.GESTURES; "look" -> SuggestionSurfaceSpec.LOOKS; else -> SuggestionSurfaceSpec.LAYOUTS }
                    for (c in cf.choices) if (c.value !in ok) err("contributes.suggestionSurface[$si].fromConfig.$field", "option value \"${c.value}\" is not valid for $field")
                }
            }
            for (p in perms) {
                if (p.startsWith("uri:")) {
                    val s = p.removePrefix("uri:")
                    if (s !in ExtensionLimits.URI_SCHEMES) err("permissions", "uri:$s is not an allowed scheme")
                }
                if (p.startsWith("net:") && !HOST.matches(p.removePrefix("net:"))) err("permissions", "$p is not a plain host name (no wildcards, ports or paths)")
            }
        }
    }
}
