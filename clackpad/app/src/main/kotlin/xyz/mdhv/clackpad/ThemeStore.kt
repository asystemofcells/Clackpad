package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** What [ThemeStore.install] did. [pack] is set on success; [errors] explain a rejection; [warnings] are non-fatal. */
data class InstallResult(val pack: ThemePack?, val errors: List<String>, val warnings: List<String>) {
    val ok: Boolean get() = pack != null
}

/**
 * Installed theme packs, one `<id>.cptheme` file each under `filesDir/themes/` (the validated bytes as imported:
 * a `.cptheme` zip or a bare JSON). Only File I/O, no Android types, so it unit-tests on a temp dir.
 *
 * [install] is the entry point the Extensions subsystem uses for a theme an extension ships as a `.cptheme`
 * (pass `ThemeSource.EXTENSION` + the extension id as `owner`; those are kept in memory only and re-installed by
 * the extension manager at start-up, so uninstalling the extension cannot leave a stray file). The user's own
 * imports are `ThemeSource.IMPORTED`, persisted here and re-registered by [loadAll].
 */
class ThemeStore(private val dir: File) {

    /** Validates [bytes] (a `.cptheme` zip or a single theme JSON) and, if good, registers it and (IMPORTED) saves it. */
    fun install(bytes: ByteArray, source: ThemeSource = ThemeSource.IMPORTED, owner: String = ""): InstallResult {
        if (source == ThemeSource.BUILTIN) return InstallResult(null, listOf("built-in themes cannot be installed"), emptyList())
        val r = ThemeParser.parseBundle(bytes)
        val pack = r.pack ?: return InstallResult(null, r.errors, r.warnings)
        if (source == ThemeSource.IMPORTED && count() >= MAX_INSTALLED && !File(dir, pack.id + EXT).exists()) {
            return InstallResult(null, listOf("too many installed themes (max $MAX_INSTALLED); delete one first"), r.warnings)
        }
        if (!ThemeRegistry.register(pack, source, owner)) {
            return InstallResult(null, listOf("id '${pack.id}' is taken by a built-in or another theme"), r.warnings)
        }
        if (source == ThemeSource.IMPORTED) {
            dir.mkdirs()
            val tmp = File(dir, pack.id + EXT + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(File(dir, pack.id + EXT))) { tmp.delete(); ThemeRegistry.unregister(pack.id); return InstallResult(null, listOf("could not save the theme"), r.warnings) }
        }
        return InstallResult(pack, emptyList(), r.warnings)
    }

    fun uninstall(id: String): Boolean {
        val removed = ThemeRegistry.unregister(id)
        File(dir, id + EXT).delete()
        return removed
    }

    /** Re-registers every saved pack (a file that no longer validates is skipped). Returns how many loaded. */
    fun loadAll(): Int {
        var n = 0
        dir.listFiles { f -> f.name.endsWith(EXT) }?.sortedBy { it.name }?.take(MAX_INSTALLED)?.forEach { f ->
            if (f.length() > ThemeLimits.MAX_BUNDLE_BYTES) return@forEach   // never read a planted multi-GB file into memory
            val r = runCatching { ThemeParser.parseBundle(f.readBytes()) }.getOrNull()
            val p = r?.pack
            if (p != null && ThemeRegistry.register(p, ThemeSource.IMPORTED)) n++
        }
        return n
    }

    private fun count() = dir.listFiles { f -> f.name.endsWith(EXT) }?.size ?: 0

    companion object {
        const val EXT = ".cptheme"
        const val MAX_INSTALLED = 32
        /** Pref key (clackpad_prefs) holding the active theme id; blank or "default" = no theme. */
        const val ACTIVE_KEY = "theme_active"

        fun of(context: Context) = ThemeStore(File(context.filesDir, "themes"))

        @Volatile private var loadedStamp = -1L
        /** Loads saved packs once per process (and again if the folder changed on disk). Cheap: one stat when nothing changed. */
        fun ensureLoaded(context: Context) {
            val dir = File(context.filesDir, "themes")
            val stamp = dir.lastModified()
            if (stamp == loadedStamp) return
            synchronized(this) {
                if (stamp == loadedStamp) return
                ThemeStore(dir).loadAll()
                loadedStamp = stamp
            }
        }
    }
}

/**
 * The application path: overlays the active pack on the real prefs. `NativeKeyboardView.applyPrefs` and
 * `NativeLandscapeKeyboardView.applyPrefs` (hence the Settings live preview, which drives the same view) call
 * [overlay] first thing and use the result as `p`. With no pack active (blank/"default"/unknown id/empty
 * pack) it returns [p] itself, so the default render is the exact old code path.
 */
object ThemeApply {
    fun overlay(context: Context, p: SharedPreferences): SharedPreferences =
        Containment.guard(Containment.Feature.THEME_OVERLAY, p) { overlayUnguarded(context, p) }

    private fun overlayUnguarded(context: Context, p: SharedPreferences): SharedPreferences {
        val id = p.getString(ThemeStore.ACTIVE_KEY, "") ?: ""
        if (id.isBlank() || id == ThemeRegistry.DEFAULT_ID) return p
        ThemeStore.ensureLoaded(context)
        var entry = ThemeRegistry.get(id)
        // An id nobody here knows, or one an extension supplied, is checked against the extension snapshot (one stat):
        // a keyboard process that started after the install learns the theme; a disabled extension's theme goes away.
        if (entry == null || entry.source == ThemeSource.EXTENSION) {
            ExtensionThemes.sync(context)
            entry = ThemeRegistry.get(id)
        }
        val ov = entry?.overrides ?: return p
        return if (ov.isEmpty()) p else ThemedPrefs(p, ov)
    }
}

/** Read-only view of [base] with [overrides] winning for the keys they name. Writes go to [base]. */
internal class ThemedPrefs(private val base: SharedPreferences, private val overrides: Map<String, Any>) : SharedPreferences by base {
    override fun getAll(): MutableMap<String, *> = HashMap(base.all).also { it.putAll(overrides) }
    override fun contains(key: String): Boolean = overrides.containsKey(key) || base.contains(key)
    override fun getString(key: String, defValue: String?): String? = (overrides[key] as? String) ?: base.getString(key, defValue)
    override fun getBoolean(key: String, defValue: Boolean): Boolean = (overrides[key] as? Boolean) ?: base.getBoolean(key, defValue)
}
