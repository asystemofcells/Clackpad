package xyz.mdhv.clackpad

import java.io.File
import java.util.Locale
import org.json.JSONObject

/** Where the live registry reads its snapshot from: a file in production, a counting fake in tests. */
interface SnapshotSource {
    /** A cheap change stamp (0 = no snapshot). Called at most once per Tools Panel open, never per keystroke. */
    fun stamp(): Long
    fun read(): String?
}

class FileSnapshotSource(private val file: File) : SnapshotSource {
    override fun stamp(): Long = if (file.isFile) file.lastModified() * 31 + file.length() + 1 else 0L
    override fun read(): String? = runCatching { file.readText() }.getOrNull()
}

/**
 * CLACKPAD EXTENSIONS: the LIVE set of enabled contributions that the keyboard and the Tools Panel query.
 *
 * PROCESS BOUNDARY / TYPING PATH. The app (Settings) writes `extensions/snapshot.json` on every change
 * ([ExtensionStore]); the keyboard only ever READS it, through [refreshIfChanged], which the Tools Panel calls when it
 * OPENS (one `stat` of one file, and nothing more when the stamp is unchanged). The query methods below read a single
 * volatile reference to immutable data: no IO, no locking, and with no extension installed they return one shared empty
 * list, so the typing path allocates nothing for extensions (ExtensionRegistryTest pins both). No cross-process call
 * exists anywhere; a change made in Settings reaches an already-open Tools Panel the next time it opens.
 *
 * Extension code never runs here: every entry is parsed, validated manifest data ([ExtensionManifestParser] re-checks
 * the snapshot, so a hand-edited snapshot cannot smuggle in anything a manifest could not).
 */
object ExtensionRegistry {
    class TabEntry(val extId: String, val extName: String, val tab: ToolsTabSpec) {
        /** The id the Tools Panel uses: `ext:<extension id>:<tab id>`. */
        val navId: String = "$NAV_PREFIX$extId:${tab.id}"
    }
    class ActionEntry(val extId: String, val spec: ActionSpec)
    class SurfaceEntry(val extId: String, val spec: SuggestionSurfaceSpec)
    class ThemeEntry(val extId: String, val packJson: String)
    class Live(val extId: String, val status: String, val manifest: ExtensionManifest, val config: Map<String, String>, val themes: List<String>) {
        val name: String get() = manifest.displayName(Locale.getDefault().toLanguageTag())
    }

    private class State(
        val live: List<Live>, val tabs: List<TabEntry>, val actions: List<ActionEntry>,
        val surfaces: List<SurfaceEntry>, val themes: List<ThemeEntry>, val safe: Boolean,
    )

    const val NAV_PREFIX = "ext:"
    private val EMPTY = State(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false)

    @Volatile private var state: State = EMPTY
    @Volatile private var source: SnapshotSource? = null
    @Volatile private var lastStamp = -1L
    @Volatile var generation = 0
        private set

    /** Point the registry at the app's snapshot file (idempotent). */
    fun attach(filesDir: File) {
        val f = File(File(filesDir, "extensions"), ExtensionStore.SNAPSHOT)
        if (source != null) return          // attached already (or a test's own source): never replaced behind its back
        setSource(FileSnapshotSource(f))
    }

    fun setSource(s: SnapshotSource?) { source = s; lastStamp = -1L }

    @Synchronized fun refreshIfChanged() {
        val s = source ?: return
        val stamp = s.stamp()
        if (stamp == lastStamp) return
        lastStamp = stamp
        load(if (stamp == 0L) null else s.read())
    }

    fun resetForTest() { source = null; lastStamp = -1L; state = EMPTY; generation++ }

    internal fun load(json: String?) {
        val next = if (json == null) EMPTY else parse(json)
        if (next !== state) { state = next; generation++ }
    }

    private fun parse(json: String): State {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return EMPTY
        if (root.optBoolean("safe", false)) return State(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), true)
        val arr = root.optJSONArray("ext") ?: return EMPTY
        val live = ArrayList<Live>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val m = ExtensionManifestParser.parse(e.optJSONObject("manifest")?.toString() ?: continue).manifest ?: continue
            if (m.id != e.optString("id")) continue
            val cfg = LinkedHashMap<String, String>()
            e.optJSONObject("config")?.let { c -> c.keys().forEach { k -> cfg[k] = c.optString(k) } }
            val th = e.optJSONArray("themes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
            live += Live(m.id, e.optString("status", "sideloaded"), m, cfg, th)
        }
        if (live.isEmpty()) return EMPTY
        val tabs = ArrayList<TabEntry>(); val actions = ArrayList<ActionEntry>()
        val surfaces = ArrayList<SurfaceEntry>(); val themes = ArrayList<ThemeEntry>()
        for (l in live) {
            val m = l.manifest
            m.toolsTabs.forEach { tabs += TabEntry(l.extId, l.name, it) }
            val quick = m.actions.filter { it.quick }
            if (m.toolsTabs.isEmpty() && quick.isNotEmpty()) {
                val ui = quick.map { UiNode.Button(it.label.ifEmpty { it.id }, it.id, emptyMap(), false) }
                tabs += TabEntry(l.extId, l.name, ToolsTabSpec("quick", l.name.take(14), l.name.take(1).uppercase(), ui))
            }
            m.actions.forEach { actions += ActionEntry(l.extId, it) }
            m.suggestionSurfaces.forEach { surfaces += SurfaceEntry(l.extId, it) }
            l.themes.forEach { themes += ThemeEntry(l.extId, it) }
        }
        return State(live, tabs, actions, surfaces, themes, false)
    }

    // ── queries: lock-free reads of immutable data
    fun toolsTabs(): List<TabEntry> = state.tabs
    fun actions(): List<ActionEntry> = state.actions
    fun suggestionSurfaces(): List<SurfaceEntry> = state.surfaces
    fun themes(): List<ThemeEntry> = state.themes
    fun enabled(): List<Live> = state.live
    val safeMode: Boolean get() = state.safe
    fun isEmpty(): Boolean = state === EMPTY

    fun tab(navId: String): TabEntry? = state.tabs.firstOrNull { it.navId == navId }
    fun live(extId: String): Live? = state.live.firstOrNull { it.extId == extId }
    fun action(extId: String, id: String): ActionSpec? = live(extId)?.manifest?.action(id)

    /** Which surfaces (e.g. `frets`) have a contribution; the keyboard's suggestion renderer asks this. */
    fun surfaceFor(surface: String): SurfaceEntry? = state.surfaces.firstOrNull { it.spec.surface == surface }
}
