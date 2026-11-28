package xyz.mdhv.clackpad

/** Where a registered pack came from. Only [BUILTIN] may own a built-in id; [EXTENSION] packs are in-memory and owned by [ThemeEntry.owner]. */
enum class ThemeSource { BUILTIN, IMPORTED, EXTENSION }

class ThemeEntry(val pack: ThemePack, val source: ThemeSource, val owner: String = "") {
    /** The pref overrides the pack resolves to; computed once (a pack is immutable). */
    val overrides: Map<String, Any> by lazy { pack.toPrefOverrides() }
}

/**
 * Every theme the keyboard can wear, keyed by pack id. Android-free and process-wide.
 *
 * THE EXTENSION POINT: anything that contributes a theme (the user's imports via [ThemeStore], or an
 * installed extension via the Extensions manager) calls [register] with an already-parsed pack
 * ([ThemePack.parse] / [ThemeParser.parseBundle]) and a [ThemeSource]. [unregister] / [unregisterOwner]
 * remove it again. [version] bumps on any change so UI can refresh.
 *
 * The built-ins are NOT special-cased code: each is a pack in the same JSON format, parsed by the same
 * [ThemeParser] and resolved by the same [ThemePack.toPrefOverrides] as anything imported. `default` is the
 * empty pack, which resolves to no overrides at all - choosing it leaves the user's own settings untouched.
 */
object ThemeRegistry {
    const val DEFAULT_ID = "default"

    private val lock = Any()
    private val entries = LinkedHashMap<String, ThemeEntry>()
    @Volatile var version: Int = 0
        private set

    private const val FMT = "\"format\":\"${ThemeLimits.FORMAT}\""
    private val BUILTIN_JSON = listOf(
        "{$FMT,\"id\":\"default\",\"name\":\"Default\"}",
        "{$FMT,\"id\":\"stone\",\"name\":\"Stone\",\"keys\":{\"style\":\"stone\",\"colorway\":\"black\"}}",
        "{$FMT,\"id\":\"candy\",\"name\":\"Candy\",\"keys\":{\"style\":\"candy\",\"colorway\":\"silver\"}}",
        "{$FMT,\"id\":\"chalk\",\"name\":\"Chalk\",\"keys\":{\"style\":\"chalk\"}}",
    )

    init {
        for (j in BUILTIN_JSON) {
            val r = ThemeParser.parseJson(j)
            // A broken built-in is a programming error caught by ThemeRegistryTest, never a runtime state.
            r.pack?.let { entries[it.id] = ThemeEntry(it, ThemeSource.BUILTIN) }
        }
    }

    /**
     * Adds or replaces [pack]. Returns false (and changes nothing) if its id belongs to a built-in, or if the id is
     * held by a different [owner] (one extension cannot overwrite another's, or a user's, theme).
     */
    fun register(pack: ThemePack, source: ThemeSource, owner: String = ""): Boolean = synchronized(lock) {
        if (!ThemeLimits.ID_REGEX.matches(pack.id)) return false
        val old = entries[pack.id]
        if (old != null && (old.source == ThemeSource.BUILTIN || old.owner != owner || (old.source != source))) return false
        entries[pack.id] = ThemeEntry(pack, source, owner)
        version++
        true
    }

    fun unregister(id: String): Boolean = synchronized(lock) {
        val e = entries[id] ?: return false
        if (e.source == ThemeSource.BUILTIN) return false
        entries.remove(id); version++; true
    }

    /** Removes every pack an extension contributed (call when the extension is disabled or uninstalled). */
    fun unregisterOwner(owner: String): Int = synchronized(lock) {
        val ids = entries.values.filter { it.source == ThemeSource.EXTENSION && it.owner == owner }.map { it.pack.id }
        ids.forEach { entries.remove(it) }
        if (ids.isNotEmpty()) version++
        ids.size
    }

    fun get(id: String): ThemeEntry? = synchronized(lock) { entries[id] }

    /** Built-ins first (registration order), then the rest. */
    fun all(): List<ThemeEntry> = synchronized(lock) { entries.values.toList() }
}
