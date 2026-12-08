package xyz.mdhv.clackpad

import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where a theme pack contributed by an extension goes. The default is [RegistryThemeSink], the adapter onto the theme
 * engine ([ThemeRegistry]); tests swap in a recorder or [NoOp], so the store needs no Android and no engine to test.
 */
interface ThemeSink {
    fun register(extId: String, packJson: String)
    fun unregister(extId: String)

    object NoOp : ThemeSink {
        override fun register(extId: String, packJson: String) {}
        override fun unregister(extId: String) {}
    }

    companion object {
        @Volatile var current: ThemeSink = RegistryThemeSink
    }
}

/** Per-extension option values (`ext.<id>.<key>`) plus the few global extension prefs, behind a seam so tests need no Android. */
interface ExtPrefs {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    fun keys(prefix: String): List<String>
}

class SharedExtPrefs(private val p: SharedPreferences) : ExtPrefs {
    override fun get(key: String): String? = p.getString(key, null)
    override fun put(key: String, value: String?) { p.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
    override fun keys(prefix: String): List<String> = p.all.keys.filter { it.startsWith(prefix) }
}

class MemoryExtPrefs : ExtPrefs {
    val map = LinkedHashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    override fun keys(prefix: String) = map.keys.filter { it.startsWith(prefix) }
}

/** Releases the persistable SAF grant behind a `folder` option when an extension is removed. */
fun interface ExtUriGrants { fun release(uri: String) }

/** Where an installed package came from; decides the status chip and how loud the install warning is. */
enum class ExtSource(val wire: String) {
    SIDELOAD("sideload"), URL("url"), CATALOG("catalog");
    companion object { fun of(s: String?) = values().firstOrNull { it.wire == s } ?: SIDELOAD }
}

data class ExtRecord(
    val id: String,
    val version: String,
    val enabled: Boolean,
    val source: ExtSource,
    /** official | community | fan-made (from the catalog entry) or sideloaded. Never read from the package itself. */
    val status: String,
    val sha256: String,
    val installedAt: Long,
    val failures: Int,
    val disabledReason: String?,
    val permissions: List<String>,
)

class InstalledExtension(val record: ExtRecord, val manifest: ExtensionManifest, val dir: File) {
    val id get() = record.id
    val iconFile: File? get() = manifest.icon?.let { File(dir, it) }?.takeIf { it.isFile }
}

sealed class InstallOutcome {
    class Installed(val id: String, val replacedVersion: String?, val keptEnabled: Boolean) : InstallOutcome()
    class Failed(val reason: String) : InstallOutcome()
}

/**
 * CLACKPAD EXTENSIONS: install/enable/disable/uninstall and the registry JSON, under `<filesDir>/extensions/`.
 *
 * LAYOUT: `extensions/<id>/` the unpacked package (read-only data, never executed); `extensions/registry.json` what is
 * installed/enabled and why something was turned off; `extensions/snapshot.json` the enabled contributions the KEYBOARD
 * reads (see [ExtensionRegistry]). Every file is written atomically (temp file, fsync, rename), so a crash mid-write
 * leaves the old file, never a torn one.
 *
 * SAFETY RULES enforced here, not in the UI: a package installs DISABLED; an update keeps "enabled" only if it asks for
 * no permission the old version did not; [setSafeMode] empties the snapshot without touching anything installed; an
 * extension that throws [FAILURE_LIMIT] times in a row is disabled with a reason; uninstall removes the files, every
 * `ext.<id>.*` pref and releases every folder grant the extension held.
 */
class ExtensionStore(
    val root: File,
    private val prefs: ExtPrefs,
    private val grants: ExtUriGrants = ExtUriGrants {},
    private val hostVersion: Int = Int.MAX_VALUE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val FAILURE_LIMIT = 5
        const val PREF_CATALOG_URL = "ext_catalog_url"
        const val DEFAULT_CATALOG_URL = "https://raw.githubusercontent.com/mbaliga/asystemofcells/main/extensions/clackpad/index.json"
        private val ID_OK = Regex("[a-z][a-z0-9-]*(\\.[a-z][a-z0-9-]*)+")
        const val SNAPSHOT = "snapshot.json"
        const val REGISTRY = "registry.json"

        fun forContext(context: android.content.Context): ExtensionStore {
            val app = context.applicationContext ?: context
            val dir = File(app.filesDir, "extensions")
            val store = ExtensionStore(
                dir, SharedExtPrefs(app.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)),
                ExtUriGrants { u -> runCatching { app.contentResolver.releasePersistableUriPermission(android.net.Uri.parse(u), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } },
                hostVersion = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else @Suppress("DEPRECATION") it.versionCode } }.getOrDefault(Int.MAX_VALUE),
            )
            // Once per process: undo whatever a killed install/update/uninstall left half done.
            if (recovered.add(dir.path)) runCatching { store.recover() }
            return store
        }

        private val recovered = java.util.Collections.synchronizedSet(HashSet<String>())
    }

    private val lock = Any()
    private val listeners = ArrayList<() -> Unit>()
    fun addListener(l: () -> Unit) { synchronized(lock) { listeners += l } }

    private val snapshotFile get() = File(root, SNAPSHOT)
    private val registryFile get() = File(root, REGISTRY)

    // ── registry.json
    private class Reg(var safe: Boolean, val rec: LinkedHashMap<String, ExtRecord>)

    private fun loadReg(): Reg {
        val out = Reg(false, LinkedHashMap())
        val t = runCatching { registryFile.takeIf { it.isFile }?.readText() }.getOrNull() ?: return out
        runCatching {
            val o = JSONObject(t)
            out.safe = o.optBoolean("safe", false)
            val a = o.optJSONArray("ext") ?: JSONArray()
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val id = e.getString("id")
                if (!ID_OK.matches(id)) continue
                val perms = e.optJSONArray("permissions")?.let { pa -> (0 until pa.length()).map { pa.getString(it) } } ?: emptyList()
                out.rec[id] = ExtRecord(
                    id, e.optString("version"), e.optBoolean("enabled"), ExtSource.of(e.optString("source")),
                    e.optString("status", "sideloaded"), e.optString("sha256"), e.optLong("installedAt"), e.optInt("failures"),
                    e.optString("disabledReason").ifEmpty { null }, perms,
                )
            }
        }
        return out
    }

    private fun saveReg(r: Reg) {
        val a = JSONArray()
        for (e in r.rec.values) a.put(JSONObject().put("id", e.id).put("version", e.version).put("enabled", e.enabled)
            .put("source", e.source.wire).put("status", e.status).put("sha256", e.sha256).put("installedAt", e.installedAt)
            .put("failures", e.failures).put("disabledReason", e.disabledReason ?: "").put("permissions", JSONArray(e.permissions)))
        atomicWrite(registryFile, JSONObject().put("v", 1).put("safe", r.safe).put("ext", a).toString())
    }

    private fun atomicWrite(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
        try { Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        catch (e: java.io.IOException) { Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }

    /**
     * Cleans up after a process that died mid-install, mid-update or mid-uninstall; call once when the store is opened.
     *  - `.stage-<id>` (a half-unpacked package) is deleted; `.old-<id>` is put back when its extension has no folder
     *    (the swap died between its two renames) and deleted otherwise; stray `*.tmp` files are deleted.
     *  - A registry record with no readable package is dropped (the uninstall that died had already removed the files).
     *  - A package whose manifest asks for a permission its record never approved (an update whose files landed but whose
     *    registry write did not) is switched OFF and its record brought up to date: no new power without a new decision.
     * Returns how many things it changed.
     */
    fun recover(): Int = synchronized(lock) {
        var n = 0
        root.listFiles()?.forEach { f ->
            val name = f.name
            when {
                f.isDirectory && name.startsWith(".stage-") -> { f.deleteRecursively(); n++ }
                f.isDirectory && name.startsWith(".old-") -> {
                    val id = name.removePrefix(".old-")
                    if (ID_OK.matches(id) && !File(root, id).exists()) f.renameTo(File(root, id)) else f.deleteRecursively()
                    n++
                }
                f.isFile && name.endsWith(".tmp") -> { f.delete(); n++ }
            }
        }
        if (!registryFile.isFile) return n
        val reg = loadReg()
        var changed = false
        for (r in reg.rec.values.toList()) {
            val inst = load(r)
            if (inst == null) { File(root, r.id).deleteRecursively(); reg.rec.remove(r.id); changed = true; continue }
            val perms = inst.manifest.permissions
            if (!perms.all { it in r.permissions } || inst.manifest.version != r.version) {
                val askedMore = !perms.all { it in r.permissions }
                reg.rec[r.id] = r.copy(
                    version = inst.manifest.version, permissions = perms,
                    enabled = r.enabled && !askedMore, disabledReason = if (r.enabled && askedMore) "update was interrupted and asks for new permissions" else r.disabledReason,
                )
                changed = true
            }
        }
        if (changed) { persist(reg); n++ }
        n
    }

    // ── queries
    val safeMode: Boolean get() = synchronized(lock) { loadReg().safe }

    fun list(): List<InstalledExtension> = synchronized(lock) {
        val reg = loadReg()
        reg.rec.values.mapNotNull { r -> load(r) }
    }

    fun get(id: String): InstalledExtension? = synchronized(lock) { loadReg().rec[id]?.let { load(it) } }

    private fun load(r: ExtRecord): InstalledExtension? {
        val dir = File(root, r.id)
        val text = runCatching { File(dir, "extension.json").readText() }.getOrNull() ?: return null
        val m = ExtensionManifestParser.parse(text).manifest ?: return null
        return InstalledExtension(r, m, dir)
    }

    // ── install
    fun install(pkg: ExtensionPackage, source: ExtSource, status: String): InstallOutcome = synchronized(lock) {
        val m = pkg.manifest
        if (!ID_OK.matches(m.id)) return InstallOutcome.Failed("bad id")
        val reg = loadReg()
        val old = reg.rec[m.id]
        val stage = File(root, ".stage-${m.id}")
        val finalDir = File(root, m.id)
        try {
            stage.deleteRecursively()
            stage.mkdirs()
            val canon = stage.canonicalPath + File.separator
            for ((name, data) in pkg.files) {
                val f = File(stage, name)
                if (!f.canonicalPath.startsWith(canon)) return InstallOutcome.Failed("unsafe path")
                f.parentFile?.mkdirs()
                f.writeBytes(data)
            }
            val oldDir = File(root, ".old-${m.id}")
            oldDir.deleteRecursively()
            if (finalDir.exists() && !finalDir.renameTo(oldDir)) return InstallOutcome.Failed("could not replace the old version")
            if (!stage.renameTo(finalDir)) {
                if (oldDir.exists()) oldDir.renameTo(finalDir)
                return InstallOutcome.Failed("could not write the package")
            }
            oldDir.deleteRecursively()
        } catch (e: java.io.IOException) {
            stage.deleteRecursively()
            return InstallOutcome.Failed("could not write the package")
        }
        // No new power without a new decision: an update stays enabled only when it asks for nothing more.
        val keep = old != null && old.enabled && m.permissions.toSet().all { it in old.permissions }
        reg.rec[m.id] = ExtRecord(
            m.id, m.version, keep, source, status, pkg.sha256, clock(), 0,
            if (old != null && old.enabled && !keep) "update asks for new permissions" else null, m.permissions,
        )
        try {
            persist(reg)
        } catch (e: java.io.IOException) {   // e.g. a full disk: fail the install instead of crashing the caller
            if (old == null) finalDir.deleteRecursively()
            return InstallOutcome.Failed("could not save the extension registry")
        }
        InstallOutcome.Installed(m.id, old?.version, keep)
    }

    fun setEnabled(id: String, on: Boolean) = synchronized(lock) {
        val reg = loadReg()
        val r = reg.rec[id] ?: return
        reg.rec[id] = if (on) r.copy(enabled = true, failures = 0, disabledReason = null) else r.copy(enabled = false)
        persist(reg)
    }

    fun setSafeMode(on: Boolean) = synchronized(lock) {
        val reg = loadReg(); reg.safe = on; persist(reg)
    }

    fun uninstall(id: String) = synchronized(lock) {
        val reg = loadReg()
        val inst = reg.rec[id]?.let { load(it) }
        // Release every folder this extension was granted, before the pref that names it is forgotten.
        inst?.manifest?.config?.filter { it.type == ConfigType.FOLDER }?.forEach { f ->
            prefs.get(prefKey(id, f.key))?.takeIf { it.isNotEmpty() }?.let { grants.release(it) }
        }
        for (k in prefs.keys("ext.$id.")) prefs.put(k, null)
        File(root, id).deleteRecursively()
        reg.rec.remove(id)
        val themesBefore = extensionThemeIds()
        ThemeSink.current.unregister(id)
        persist(reg)
        fallBackIfActiveGone(themesBefore)
    }

    /** A page, action or tab of [id] threw. After [FAILURE_LIMIT] in a row it is switched off, with a reason line. */
    fun recordFailure(id: String, reason: String) = synchronized(lock) {
        val reg = loadReg()
        val r = reg.rec[id] ?: return
        val n = r.failures + 1
        reg.rec[id] = if (n >= FAILURE_LIMIT && r.enabled) r.copy(failures = n, enabled = false, disabledReason = "stopped after repeated errors: ${reason.take(80)}")
        else r.copy(failures = n)
        persist(reg)
    }

    /**
     * A CRASH was attributed to [id]'s code (see [CrashAttribution]). One crash is worse than a soft failure, so it
     * does not wait for [FAILURE_LIMIT]: the extension is switched off at once, with the same kind of reason line, and
     * the user can switch it back on. Idempotent; an unknown or already-off id changes nothing.
     */
    fun disableForCrash(id: String) = synchronized(lock) {
        val reg = loadReg()
        val r = reg.rec[id] ?: return
        if (!r.enabled) return
        reg.rec[id] = r.copy(enabled = false, disabledReason = "stopped after a crash")
        persist(reg)
    }

    fun recordSuccess(id: String) = synchronized(lock) {
        val reg = loadReg()
        val r = reg.rec[id] ?: return
        if (r.failures != 0) { reg.rec[id] = r.copy(failures = 0); saveReg(reg) }
    }

    // ── per-extension options
    private fun prefKey(id: String, key: String) = "ext.$id.$key"

    /** The option values with defaults filled in. */
    fun config(id: String): Map<String, String> = synchronized(lock) {
        val m = loadReg().rec[id]?.let { load(it) }?.manifest ?: return emptyMap()
        configOf(id, m)
    }

    private fun configOf(id: String, m: ExtensionManifest): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (f in m.config) (prefs.get(prefKey(id, f.key)) ?: f.default)?.let { out[f.key] = it }
        return out
    }

    /** Validate [value] against the field's declaration and store it. False (and nothing stored) if it does not fit. */
    fun setConfig(id: String, key: String, value: String?): Boolean = synchronized(lock) {
        val m = loadReg().rec[id]?.let { load(it) }?.manifest ?: return false
        val f = m.field(key) ?: return false
        val v = value
        if (v != null && !fits(f, v)) return false
        val old = prefs.get(prefKey(id, key))
        if (f.type == ConfigType.FOLDER && !old.isNullOrEmpty() && old != v) grants.release(old)
        prefs.put(prefKey(id, key), v)
        persistSnapshotOnly()
        true
    }

    fun fits(f: ConfigField, v: String): Boolean = when (f.type) {
        ConfigType.TOGGLE -> v == "true" || v == "false"
        ConfigType.CHOICE -> f.choices.any { it.value == v }
        ConfigType.TEXT -> v.length <= f.maxLength && v.none { it < ' ' && it != '\n' } && (!f.template || ExtTemplate.restrictedProblems(v).isEmpty())
        ConfigType.NUMBER -> v.toDoubleOrNull()?.let { n -> n.isFinite() && (f.min == null || n >= f.min) && (f.max == null || n <= f.max) } == true
        ConfigType.COLOR -> Regex("#[0-9A-Fa-f]{6}").matches(v)
        ConfigType.FOLDER -> v.startsWith("content://") && v.length < 1000
    }

    // ── catalog source
    fun catalogUrl(): String = prefs.get(PREF_CATALOG_URL)?.takeIf { it.isNotBlank() } ?: DEFAULT_CATALOG_URL
    fun setCatalogUrl(url: String?) = prefs.put(PREF_CATALOG_URL, url?.trim()?.ifEmpty { null })

    // ── snapshot for the keyboard
    private fun persist(reg: Reg) {
        saveReg(reg)
        persistSnapshotOnly(reg)
    }

    private fun persistSnapshotOnly(regIn: Reg? = null) {
        val reg = regIn ?: loadReg()
        val ext = JSONArray()
        if (!reg.safe) for (r in reg.rec.values) {
            if (!r.enabled) continue
            val inst = load(r) ?: continue
            val themes = JSONArray()
            for (t in inst.manifest.themes) {
                val json = t.inlineJson ?: t.file?.let { f -> runCatching { File(inst.dir, f).readText() }.getOrNull() }
                if (json != null) themes.put(json)
            }
            ext.put(JSONObject().put("id", r.id).put("status", r.status)
                .put("manifest", JSONObject(File(inst.dir, "extension.json").readText()))
                .put("config", JSONObject(configOf(r.id, inst.manifest) as Map<*, *>))
                .put("themes", themes))
        }
        atomicWrite(snapshotFile, JSONObject().put("v", 1).put("safe", reg.safe).put("ext", ext).toString())
        val themesBefore = extensionThemeIds()
        syncThemes(reg)
        fallBackIfActiveGone(themesBefore)
        val ls = synchronized(lock) { ArrayList(listeners) }
        ls.forEach { runCatching { it() } }
    }

    private fun extensionThemeIds(): Set<String> =
        ThemeRegistry.all().filter { it.source == ThemeSource.EXTENSION }.map { it.pack.id }.toSet()

    /**
     * If the active theme (`theme_active`) was contributed by an extension that is now disabled, removed or in safe
     * mode, reset the pref to Default instead of leaving a dangling id. [ThemeApply.overlay] would ignore the unknown
     * id anyway; resetting makes the picker show Default as selected and keeps the pref honest.
     */
    private fun fallBackIfActiveGone(before: Set<String>) {
        val active = prefs.get(ThemeStore.ACTIVE_KEY)?.takeIf { it.isNotBlank() } ?: return
        if (active in before && ThemeRegistry.get(active) == null) prefs.put(ThemeStore.ACTIVE_KEY, null)
    }

    private fun syncThemes(reg: Reg) {
        val sink = ThemeSink.current
        for (r in reg.rec.values) {
            val inst = load(r)
            if (inst == null || !r.enabled || reg.safe) { sink.unregister(r.id); continue }
            sink.unregister(r.id)
            for (t in inst.manifest.themes) {
                val json = t.inlineJson ?: t.file?.let { f -> runCatching { File(inst.dir, f).readText() }.getOrNull() }
                if (json != null) sink.register(r.id, json)
            }
        }
    }

    fun snapshotPath(): File = snapshotFile
}
