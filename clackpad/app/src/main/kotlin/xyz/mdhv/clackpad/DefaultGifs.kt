package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.json.JSONArray

/**
 * Versioned, non-destructive seeding of the bundled default GIFs — the 4 clips
 * the project owner supplied (assets/default_gifs/, listed in its manifest.json,
 * see docs/DEFAULT_GIFS.md for what they are and the licensing caveat) — into
 * the app-private `filesDir/gifs` folder, where they are ordinary "My GIFs":
 * the keyboard's GIF tab (HorizKeebService.doGifList), the insert path
 * (doInsertGif -> FileProvider -> image/gif) and Settings > GIFs and Stickers
 * all see them exactly like a GIF the user imported.
 *
 * Mirrors [DefaultStickers]' shape — a pure planner ([plan]) plus a thin I/O
 * shell ([seedIfNeeded]) — but its policy is the strict, additive half of that
 * file's story (there is no v1 pack to migrate away from):
 *
 * - **Only ever adds.** A seeded file is written under a name this object
 *   alone produces ([destName]: `default_<slug>.gif`, no numeric prefix, so
 *   re-numbering the manifest never renames a file — GIF favourites are keyed
 *   by file name, see GifFavorites in ToolsTabGif.kt, so a default's name is
 *   stable forever). Nothing that is not one of those names is ever read,
 *   renamed or deleted (the only deletes are this object's own leftover
 *   `<default name>.seeding.tmp` scratch files), a user's own `gif_*.gif`
 *   imports and `online_*.gif` inserts are never touched, and an existing file
 *   with a default's name is never overwritten.
 * - **A default the user deleted stays deleted.** Seeding is versioned:
 *   [PREF_VERSION] records the [SEED_VERSION] whose entries have all been
 *   dealt with, and a manifest entry is only ever (re)added when its `since`
 *   is greater than that stored version. Once a seed completed, a deleted
 *   default is therefore never resurrected — not by a later start, and not by
 *   a stored version that is current while its file is missing. A future bump
 *   ships new GIFs as new entries with `since = SEED_VERSION + 1`; existing
 *   installs get exactly those, nothing else. For the one window where the
 *   version is NOT yet recorded (a partly-failed first seed), Settings notes
 *   each deleted default's name in [PREF_DELETED] ([noteDeleted]) and [plan]
 *   skips those too. (Settings > Restore Defaults clears every pref, these
 *   two included, so it deliberately brings missing default GIFs back — and
 *   only adds; see [seed].)
 * - **All or nothing per run, never half-written.** Each file is copied to
 *   `<default name>.seeding.tmp` in the same folder (which the GIF list
 *   ignores: it only lists `.gif`), fsynced, given its fixed modification
 *   time, then renamed into place; a failed copy (disk full, killed stream)
 *   deletes its temp file, so no truncated `.gif` can ever exist. The version
 *   is recorded only once every wanted file landed, so a failed run is simply
 *   retried on the next start; within one process a failed folder is not
 *   retried again (a full disk must not be hammered on every tab open).
 * - **Order.** The GIF list sorts by modification time, newest first, and the
 *   user's own GIFs must stay above the defaults while the defaults read in
 *   manifest order. Each seeded file's mtime is therefore not "now" but a
 *   fixed instant long before any real import ([SEED_BASE_MTIME_MS], 2015-01-01
 *   UTC) minus one second per manifest position — see [lastModifiedFor].
 *
 * Threading. Both entry points (HorizKeebService.onCreate and the Settings
 * screen) call this one idempotent function, and a single process-wide [lock]
 * serialises them. The service and Settings start seeding on a background
 * thread ([seedInBackground]: copying ~9 MB out of the APK must not sit on the
 * IME's start path), while every place that READS the list ([doGifList],
 * Settings' grid) first calls [seedIfNeeded] itself, which simply waits on the
 * same lock if that thread is mid-copy — so a first open never shows an empty
 * "No GIFs yet" bowl or a half-filled list. The worker deliberately runs at
 * normal thread priority: a reader may be blocked behind it, and a
 * background-priority thread holding a lock the UI thread waits on is a
 * priority inversion.
 */
object DefaultGifs {

    /** The highest manifest `since` the bundled manifest ships. Bump together with a new `since` entry. */
    const val SEED_VERSION = 2

    /** Int pref: the [SEED_VERSION] whose entries have all landed (or were deliberately skipped). 0/absent = never seeded. */
    const val PREF_VERSION = "default_gifs_seed_version"

    /** String-set pref: default file names the user deleted — only consulted while [PREF_VERSION] is still behind (a partly-failed seed). */
    const val PREF_DELETED = "default_gifs_deleted"

    /** Folder under assets/ holding the GIFs and their manifest. */
    const val ASSET_DIR = "default_gifs"
    const val MANIFEST_ASSET = "$ASSET_DIR/manifest.json"

    /** Every seeded file name starts with this; a user import is `gif_<nanoTime>.gif`, an online insert `online_<nanoTime>.gif`. */
    const val DEST_PREFIX = "default_"

    /** Scratch-file suffix; deliberately NOT `.gif`, so the GIF list (and Settings) never see a half-copied file. */
    const val TEMP_SUFFIX = ".seeding.tmp"

    /** 2015-01-01T00:00:00Z — before Android 9 and before any import this app could have made. */
    const val SEED_BASE_MTIME_MS = 1_420_070_400_000L

    /** One second per manifest position: safe on filesystems with 1 s mtime granularity. */
    const val SEED_MTIME_STEP_MS = 1_000L

    private const val COPY_BUFFER = 64 * 1024
    private const val TAG = "Clackpad"

    // `NN-slug.gif` (numeric prefix optional); the slug is lower-case alphanumerics and hyphens only,
    // so a manifest entry can never smuggle a path separator or a dot-dot into a destination name.
    private val FILE_RE = Regex("^(?:\\d+-)?([a-z0-9][a-z0-9-]*)\\.gif$")

    /** Serialises every seeding run (service background thread, Settings, doGifList's own check). */
    private val lock = Any()

    /** Folders whose seeding already failed in this process; guarded by [lock]. */
    private val failedDirs = HashSet<String>()

    /**
     * The first set (seed version 1): 16 clips of third-party memes, replaced in seed version 2 by the owner's own four.
     * The one exception to "only ever adds": an install that was seeded with them has them removed when it moves to
     * version 2 (see [retireLegacy]), by exactly these names and no others, so a user's own imports are never touched.
     */
    internal val RETIRED_V1: List<String> = listOf(
        "tom-and-cat-ring", "hamster-your-meme", "spongebob-toothbrush", "dark-room-red-glow",
        "simpsons-thats-the-joke", "ostrich-ahaha", "homer-brain-monkey", "this-is-fine-dog",
        "beaver-dam", "technically-correct", "nibbling-cage-bars", "anakin-padme-looks",
        "okay-this-is-crazy", "viva-la-resolution", "please-sir-some-less", "first-of-all-yikes",
    ).map { "$DEST_PREFIX$it.gif" }

    /** Deletes the retired version-1 defaults from [dir] (and their favourite marks stay harmlessly unmatched). Returns how many were removed. */
    internal fun retireLegacy(dir: File, storedVersion: Int): Int {
        if (storedVersion >= 2) return 0
        var n = 0
        for (name in RETIRED_V1) File(dir, name).let { if (it.isFile && it.delete()) n++ }
        return n
    }

    /** One manifest entry. [file] is the asset's name inside default_gifs/ (`01-this-is-fine-dog.gif`). */
    data class Entry(val file: String, val title: String, val keywords: List<String>, val since: Int) {
        /** The name this entry is seeded under — see [destName]. */
        val destName: String get() = destName(file)
    }

    /** One planned copy: the entry, its seeded name, its position in the manifest, and the mtime to stamp it with. */
    data class Copy(val entry: Entry, val destName: String, val index: Int, val lastModified: Long)

    /**
     * The seeded file name for an asset name, e.g. `01-this-is-fine-dog.gif` ->
     * `default_this-is-fine-dog.gif`. The numeric prefix only orders the
     * assets; dropping it keeps the on-device name (and every favourite keyed
     * on it) stable if the manifest is ever re-numbered. Throws
     * [IllegalArgumentException] for a name that is not `[NN-]slug.gif`.
     */
    fun destName(file: String): String {
        val slug = FILE_RE.matchEntire(file)?.groupValues?.get(1)
            ?: throw IllegalArgumentException("not a valid default GIF asset name: '$file'")
        return "$DEST_PREFIX$slug.gif"
    }

    /** The mtime for the manifest entry at [index]: [SEED_BASE_MTIME_MS] minus [index] seconds — earlier entries are NEWER, so they list first. */
    fun lastModifiedFor(index: Int): Long = SEED_BASE_MTIME_MS - index * SEED_MTIME_STEP_MS

    /**
     * Parses manifest.json: an ordered array of `{file, title, keywords, since}`.
     * Throws [IllegalArgumentException] (or the platform's JSON exception) for
     * a malformed manifest — a bundled manifest can only be wrong through a
     * build mistake, which DefaultGifsTest catches before it ships. [Entry.since]
     * defaults to 1, `keywords` to none.
     */
    fun parseManifest(json: String): List<Entry> {
        val arr = JSONArray(json)
        val entries = ArrayList<Entry>(arr.length())
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val file = o.getString("file")
            val dest = destName(file)
            val title = o.getString("title")
            require(title.isNotBlank()) { "manifest entry $i ($file) has a blank title" }
            val since = o.optInt("since", 1)
            require(since >= 1) { "manifest entry $i ($file) has since=$since" }
            require(seen.add(dest)) { "manifest entry $i ($file) maps to the already-used name $dest" }
            val kw = o.optJSONArray("keywords")
            val keywords = if (kw == null) emptyList() else List(kw.length()) { kw.getString(it) }
            entries += Entry(file, title, keywords, since)
        }
        return entries
    }

    /**
     * Pure planning: which manifest entries to copy.
     *
     * [entries] is the manifest in order; [existingNames] the file names
     * currently in the destination folder; [storedVersion] the pref the last
     * completed seed wrote (0 = never); [deletedNames] the default names the
     * user removed ([PREF_DELETED]); [targetVersion] the version being
     * seeded to (always [SEED_VERSION] outside tests).
     *
     * `storedVersion >= targetVersion` is a no-op. Otherwise an entry is
     * copied iff `since > storedVersion` (an entry the stored version already
     * covers is the user's to keep or delete — never re-added), its
     * [destName] is not already present (never overwrite — a user may have
     * re-imported under that name), and not in [deletedNames]. Nothing else
     * is ever planned, and the plan never contains a delete. Each copy's
     * `index` is the entry's position in [entries] — not among the copies —
     * so an already-present or deleted neighbour never shifts the order, and
     * [Copy.lastModified] is [lastModifiedFor] of that index.
     */
    fun plan(
        entries: List<Entry>,
        existingNames: Set<String>,
        storedVersion: Int,
        deletedNames: Set<String> = emptySet(),
        targetVersion: Int = SEED_VERSION,
    ): List<Copy> {
        if (storedVersion >= targetVersion) return emptyList()
        val copies = ArrayList<Copy>()
        val planned = HashSet<String>()
        entries.forEachIndexed { index, e ->
            if (e.since <= storedVersion) return@forEachIndexed
            val dest = e.destName
            if (dest in existingNames || dest in deletedNames || !planned.add(dest)) return@forEachIndexed
            copies += Copy(e, dest, index, lastModifiedFor(index))
        }
        return copies
    }

    // ── search + labels ──────────────────────────────────────────────────

    /**
     * Searchable text per default file: seeded name -> lower-cased "title
     * keywords…". The GIF tab's local filter consults this IN ADDITION to the
     * file name, and only for names present here — every other file's result
     * is unchanged.
     */
    fun buildSearchIndex(entries: List<Entry>): Map<String, String> =
        entries.associate { it.destName to (listOf(it.title) + it.keywords).joinToString(" ").lowercase() }

    /**
     * Whether [searchText] (a [buildSearchIndex] value, null for a non-default
     * file) matches [queryLower] (already lower-cased): the query as one
     * substring, or every whitespace-separated word of it somewhere in the
     * text ("tom cat" finds "Tom & the cat"). A blank query matches nothing,
     * like it does for an ordinary file name.
     */
    fun matches(searchText: String?, queryLower: String): Boolean {
        if (searchText == null) return false
        val q = queryLower.trim()
        if (q.isEmpty()) return false
        if (searchText.contains(q)) return true
        val words = q.split(Regex("\\s+"))
        return words.size > 1 && words.all { searchText.contains(it) }
    }

    /** Seeded name -> the manifest's human title ("This is fine"), for [displayTitle]. */
    fun buildTitleIndex(entries: List<Entry>): Map<String, String> = entries.associate { it.destName to it.title }

    /**
     * What to PAINT for a GIF search result whose identity string is [name]: the readable manifest
     * title if [name] is one of the bundled defaults, null for any other file (the user's own
     * `gif_*.gif` imports and `online_*.gif` inserts keep painting their file name, as ever).
     * Display only: a tap on a result is resolved by the identity string — the file name — and
     * never by this text, so a title can repeat or change without touching what gets inserted.
     */
    fun displayTitle(titles: Map<String, String>, name: String): String? = titles[name]

    @Volatile private var manifestCache: List<Entry>? = null
    @Volatile private var searchIndexCache: Map<String, String>? = null
    @Volatile private var titleIndexCache: Map<String, String>? = null

    /** The bundled manifest, parsed once per process; empty (and not cached) if it cannot be read. */
    fun entries(context: Context): List<Entry> {
        manifestCache?.let { return it }
        val parsed = runCatching { parseManifest(AssetsSource(appContext(context)).manifestJson()) }
            .onFailure { android.util.Log.e(TAG, "default GIF manifest unreadable", it) }
            .getOrNull() ?: return emptyList()
        manifestCache = parsed
        return parsed
    }

    /** [buildSearchIndex] of the bundled manifest, built once per process. */
    fun searchIndex(context: Context): Map<String, String> {
        searchIndexCache?.let { return it }
        val built = buildSearchIndex(entries(context))
        if (built.isNotEmpty()) searchIndexCache = built
        return built
    }

    /** The hook the GIF tab uses: the searchable text for [name], or "" for a file that is not a default. */
    fun searchText(context: Context, name: String): String = searchIndex(context)[name].orEmpty()

    /** [buildTitleIndex] of the bundled manifest, built once per process. */
    fun titleIndex(context: Context): Map<String, String> {
        titleIndexCache?.let { return it }
        val built = buildTitleIndex(entries(context))
        if (built.isNotEmpty()) titleIndexCache = built
        return built
    }

    // ── deletion bookkeeping ─────────────────────────────────────────────

    /**
     * Settings calls this when the user deletes a GIF: if [fileName] is one of
     * the default names, it is remembered in [PREF_DELETED] so a seed that had
     * not yet completed (a failed first run being retried) cannot bring it
     * back. A no-op for every other file, including the user's own.
     */
    fun noteDeleted(context: Context, prefs: SharedPreferences, fileName: String) {
        if (entries(context).none { it.destName == fileName }) return
        val now = HashSet(runCatching { prefs.getStringSet(PREF_DELETED, null) }.getOrNull().orEmpty())
        if (now.add(fileName)) prefs.edit().putStringSet(PREF_DELETED, now).apply()
    }

    // ── seeding ──────────────────────────────────────────────────────────

    /** Where the seeder reads from; the real one is [AssetsSource], tests pass a fake. */
    internal interface Source {
        fun manifestJson(): String
        fun open(file: String): InputStream
    }

    private class AssetsSource(private val context: Context) : Source {
        override fun manifestJson(): String =
            context.assets.open(MANIFEST_ASSET).use { String(it.readBytes(), Charsets.UTF_8) }
        override fun open(file: String): InputStream = context.assets.open("$ASSET_DIR/$file")
    }

    private fun appContext(context: Context): Context = context.applicationContext ?: context

    /**
     * Test seam: when non-null, [seedIfNeeded] and [seedInBackground] read from this instead of
     * the APK's assets — lets a test make the background worker stall mid-copy (while it holds
     * [lock]) so it can prove that a READER (HorizKeebService.doGifList, Settings' grid) really
     * waits for the seed instead of winning a race. Production never sets it.
     */
    @Volatile internal var sourceForTest: Source? = null

    private fun sourceFor(context: Context): Source = sourceForTest ?: AssetsSource(appContext(context))

    /** True while some default is still to be seeded — a cheap pref read, safe on the main thread. */
    fun isSeedPending(prefs: SharedPreferences): Boolean = (runCatching { prefs.getInt(PREF_VERSION, 0) }.getOrDefault(0)) < SEED_VERSION

    /**
     * Seeds the default GIFs into [dir] if the stored version is behind, and
     * returns whether the folder is fully seeded (true also when it already
     * was). Idempotent and safe from any thread: concurrent callers queue on
     * [lock], and the ones that arrive after the first run completed just
     * read one pref and return. Blocks for the duration of the copy if it has
     * to do the work itself — callers that must not block start it with
     * [seedInBackground] and let the reader that needs the list call this.
     * Never throws.
     */
    fun seedIfNeeded(context: Context, prefs: SharedPreferences, dir: File): Boolean =
        seed(sourceFor(context), prefs, dir)

    /**
     * Starts [seedIfNeeded] on a worker thread unless the stored version is
     * already current (then it costs one pref read and no thread). Used from
     * HorizKeebService.onCreate and the Settings screen's onCreate, so the
     * ~9 MB copy never runs on the IME's start path. Returns the thread (null
     * when nothing was needed) so a test can join it.
     */
    fun seedInBackground(context: Context, prefs: SharedPreferences, dir: File): Thread? =
        seedInBackground(sourceFor(context), prefs, dir)

    internal fun seedInBackground(
        source: Source,
        prefs: SharedPreferences,
        dir: File,
        openOutput: (File) -> OutputStream = { FileOutputStream(it) },
    ): Thread? {
        if (!isSeedPending(prefs)) return null
        return Thread({
            runCatching { seed(source, prefs, dir, openOutput) }
                .onFailure { android.util.Log.e(TAG, "default GIF seeding failed", it) }
        }, "default-gifs-seed").apply { isDaemon = true; start() }
    }

    /** Test seam: forget which folders failed in this process (production never needs this). */
    internal fun resetFailuresForTest() = synchronized(lock) { failedDirs.clear() }

    internal fun seed(
        source: Source,
        prefs: SharedPreferences,
        dir: File,
        openOutput: (File) -> OutputStream = { FileOutputStream(it) },
    ): Boolean = synchronized(lock) { seedLocked(source, prefs, dir, openOutput) }

    /** [seed]'s body; the caller holds [lock]. */
    private fun seedLocked(
        source: Source,
        prefs: SharedPreferences,
        dir: File,
        openOutput: (File) -> OutputStream,
    ): Boolean {
        val stored = runCatching { prefs.getInt(PREF_VERSION, 0) }.getOrDefault(0)
        if (stored >= SEED_VERSION) return true
        val key = dir.absolutePath
        if (key in failedDirs) return false
        try {
            val entries = parseManifest(source.manifestJson())
            if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create ${dir.path}")
            // Scratch files a killed earlier run left behind — our own names only.
            for (e in entries) File(dir, e.destName + TEMP_SUFFIX).let { if (it.exists()) it.delete() }
            retireLegacy(dir, stored)
            val existing = dir.list()?.toSet().orEmpty()
            val deleted = runCatching { prefs.getStringSet(PREF_DELETED, null)?.toSet() }.getOrNull().orEmpty()
            var allLanded = true
            for (c in plan(entries, existing, stored, deleted)) {
                if (!copyOne(source, dir, c, openOutput)) allLanded = false
            }
            // commit(), not apply(): the IME process can be SIGKILLed at any time. A lost write
            // just re-runs a no-op plan; a premature one would record "done" before the files landed.
            if (allLanded && prefs.edit().putInt(PREF_VERSION, SEED_VERSION).commit()) return true
        } catch (e: Exception) {
            android.util.Log.e(TAG, "default GIF seeding aborted", e)
        }
        failedDirs += key
        return false
    }

    /** Copies one asset to `<name>.seeding.tmp`, stamps its mtime, renames it into place; true iff it is now there. */
    private fun copyOne(source: Source, dir: File, c: Copy, openOutput: (File) -> OutputStream): Boolean {
        val dst = File(dir, c.destName)
        val tmp = File(dir, c.destName + TEMP_SUFFIX)
        try {
            source.open(c.entry.file).use { input ->
                openOutput(tmp).use { out ->
                    input.copyTo(out, COPY_BUFFER)
                    out.flush()
                    // Survive a power cut between the rename and the data reaching flash:
                    // without this a crash could leave a zero-length file under the final name,
                    // which the next run would then treat as "already seeded".
                    (out as? FileOutputStream)?.fd?.sync()
                }
            }
            if (tmp.length() == 0L) throw IOException("${c.entry.file} copied as 0 bytes")
            // A failed stamp leaves "now": still correct, but the default would then sort above older user GIFs.
            if (!tmp.setLastModified(c.lastModified)) android.util.Log.w(TAG, "could not set the mtime of ${c.destName}")
            if (dst.exists()) return true // never overwrite; whatever is there is the user's
            return tmp.renameTo(dst)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "failed to seed default GIF ${c.entry.file}", e)
            return false
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}
