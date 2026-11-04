package xyz.mdhv.clackpad

import android.app.Application
import android.content.Context
import java.io.File

/**
 * ROUND 30 (crash recovery) — a crash that came from an extension or a theme switches THAT one off.
 *
 * The registry already disables an extension after [ExtensionStore.FAILURE_LIMIT] soft failures in a row, but a
 * THROWN exception never reaches that counter: it kills the process first. So an extension whose action throws
 * on the keyboard's main thread crashed the keyboard every time it was tapped, forever, and the registry never
 * heard about it. This closes that gap in two steps that never do heavy work on the crash path:
 *
 *  1. AT THE CRASH ([install], a handler chained in FRONT of the module's): decide from the stack and from the
 *     [inExtension] breadcrumb whether extension or theme code was involved, and write one tiny marker file. No
 *     registry load, no lock, nothing that could itself hang a dying process; then the module's handler runs.
 *  2. AT THE NEXT START ([applyPending], from [ClackpadApp.onCreate]): read and delete the marker, then switch the
 *     extension off ([ExtensionStore.disableForCrash]) or put the theme back to Default (and switch off the
 *     extension that contributed it). One `File.exists()` on an ordinary start.
 *
 * The keyboard runs in the app's process, so this is one mechanism for both; there is no cross-process hand-off.
 */
object CrashAttribution {
    private const val FILE = "crash_suspect.txt"

    @Volatile private var current: String? = null

    /** Mark [id]'s code as running for the length of [block]. A field write, no IO; nests. Best effort across threads. */
    fun <T> inExtension(id: String, block: () -> T): T {
        val prev = current
        current = id
        try {
            return block()
        } catch (t: Throwable) {
            // The breadcrumb is gone by the time an UNCAUGHT throw reaches the default handler (the finally below has
            // run as the stack unwound), so the first extension frame it passed through is remembered with it.
            if (thrownId == null || thrown?.get() !== t) { thrown = java.lang.ref.WeakReference(t); thrownId = id }
            throw t
        } finally {
            current = prev
        }
    }

    @Volatile private var thrown: java.lang.ref.WeakReference<Throwable>? = null
    @Volatile private var thrownId: String? = null

    /** The extension [t] (or one of its causes) escaped from, if it went through [inExtension]; else the live breadcrumb. */
    private fun runningFor(t: Throwable): String? {
        val w = thrown?.get()
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth++ < 8) { if (c === w) return thrownId; c = c.cause?.takeIf { it !== c } }
        return current
    }

    /** Classes whose frames in a stack mean "an extension's code was running". */
    private val EXTENSION_CODE = listOf(
        "ActionRunner", "ExtensionToolsTab", "ExtensionPageBridge", "ExtensionPageActivity", "ExtensionHttp",
        "AndroidExtensionActionEnv", "ExtensionFolderWriter", "ExtensionActions",
    )
    /** The frets surface is an extension's contribution; its owner is looked up, not breadcrumbed (it draws on the typing path). */
    private val FRETS_CODE = listOf("FretSurface")
    private val THEME_CODE = listOf(
        "ThemeApply", "ThemedPrefs", "ThemeParser", "ThemeRegistry", "ThemeStore", "ThemePack", "ThemeDtcg",
        "ExtensionThemes", "RegistryThemeSink",
    )

    class Suspect(val kind: Kind, val id: String) {
        enum class Kind { EXTENSION, THEME }
    }

    private fun frames(t: Throwable): List<String> {
        val out = ArrayList<String>()
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth++ < 8) {
            for (e in c.stackTrace) out += e.className.substringAfterLast('.')
            c = c.cause?.takeIf { it !== c }
        }
        return out
    }

    /**
     * Who, if anyone, [t] is attributable to. Pure given its inputs, so it is unit-tested without Android:
     * [running] is the breadcrumb, [fretsOwner] the extension currently supplying the frets surface (or null).
     */
    fun suspectFor(t: Throwable, running: String?, fretsOwner: String?): Suspect? {
        val names = frames(t).map { it.substringBefore('$') }
        if (running != null && names.any { n -> EXTENSION_CODE.any { n.startsWith(it) } })
            return Suspect(Suspect.Kind.EXTENSION, running)
        if (fretsOwner != null && names.any { n -> FRETS_CODE.any { n.startsWith(it) } })
            return Suspect(Suspect.Kind.EXTENSION, fretsOwner)
        if (names.any { n -> THEME_CODE.any { n.startsWith(it) } })
            return Suspect(Suspect.Kind.THEME, "")
        return null
    }

    @Volatile private var installed: Thread.UncaughtExceptionHandler? = null

    /**
     * Chain in front of whatever default handler exists NOW, so call it AFTER CrashRecovery.install: the marker is
     * written first, then the module captures the report. Idempotent.
     */
    fun install(app: Application) {
        val current = Thread.getDefaultUncaughtExceptionHandler()
        if (installed != null && current === installed) return
        val previous = current
        val h = Thread.UncaughtExceptionHandler { thread, throwable ->
            runCatching { record(app, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
        installed = h
        Thread.setDefaultUncaughtExceptionHandler(h)
    }

    private fun record(app: Application, t: Throwable) {
        val s = suspectFor(t, runningFor(t), runCatching { ExtensionRegistry.surfaceFor("frets")?.extId }.getOrNull()) ?: return
        File(app.filesDir, FILE).writeText("${s.kind.name}\t${s.id}")
    }

    /** What [applyPending] changed, for tests and the notice. */
    class Applied(val extensionId: String?, val themeReset: Boolean)

    /** The start-up half; see the class doc. Returns null (after a single `exists()`) when nothing is pending. */
    fun applyPending(context: Context): Applied? {
        val app = context.applicationContext ?: context
        val f = File(app.filesDir, FILE)
        if (!f.exists()) return null
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        val parts = text.trim().split('\t')
        val kind = runCatching { Suspect.Kind.valueOf(parts.getOrNull(0).orEmpty()) }.getOrNull() ?: return null
        val id = parts.getOrNull(1).orEmpty()
        return runCatching {
            when (kind) {
                Suspect.Kind.EXTENSION -> {
                    if (id.isBlank()) return null
                    ExtensionStore.forContext(app).disableForCrash(id)
                    Applied(id, false)
                }
                Suspect.Kind.THEME -> {
                    val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                    val active = prefs.getString(ThemeStore.ACTIVE_KEY, "").orEmpty()
                    if (active.isBlank() || active == ThemeRegistry.DEFAULT_ID) return null
                    prefs.edit().putString(ThemeStore.ACTIVE_KEY, "").commit()
                    val store = ExtensionStore.forContext(app)
                    val owner = store.list().firstOrNull { inst ->
                        inst.record.enabled && inst.manifest.themes.any { t ->
                            val json = t.inlineJson ?: t.file?.let { rel -> runCatching { File(inst.dir, rel).readText() }.getOrNull() }
                            json?.let { ThemeParser.parseJson(it).pack?.id } == active
                        }
                    }
                    owner?.let { store.disableForCrash(it.record.id) }
                    Applied(owner?.record?.id, true)
                }
            }
        }.getOrNull()
    }
}
