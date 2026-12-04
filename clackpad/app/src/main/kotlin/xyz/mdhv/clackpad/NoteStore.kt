package xyz.mdhv.clackpad

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * Jotpad's storage: one UTF-8 Markdown file per note in [dir] (the app's private
 * `filesDir/notes/`), nothing else. Export is "copy the folder".
 *
 * GUARANTEES
 *  - ATOMIC WRITES: every save goes to `<id>.md.tmp` in the same directory, is fsynced,
 *    then renamed over `<id>.md`. A crash mid-save leaves the previous version intact.
 *    On open, [recover] cleans up after a crash: a `.tmp` next to a real note is a
 *    discarded half-write (deleted); a `.tmp` with NO note (a brand-new note that died
 *    before its rename) is promoted, because a possibly-truncated new note beats none.
 *  - UNDO: [delete] moves the file to `.trash/` instead of unlinking it; [restore] moves
 *    it back. [purgeTrash] empties entries older than [TRASH_KEEP_MS] on the next open,
 *    so an undo can survive even the process dying right after the delete.
 *  - THREAD-SAFE: every operation takes one monitor; the editor's debounced autosave
 *    (a background thread) and the keyboard's capture (the IME's main thread) can race.
 *  - SIZE: a note over [MAX_BYTES] is refused rather than written.
 *
 * Pure `java.io`/`java.nio` apart from the [forContext] accessor, so unit tests use a temp dir.
 */
class NoteStore(val dir: File, private val clock: () -> Long = System::currentTimeMillis) {

    /** TEST SEAM: how a scratch file is opened for writing (a disk-full fake throws from its stream). */
    internal var openOutput: (File) -> java.io.OutputStream = { FileOutputStream(it) }

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
        const val TRASH_KEEP_MS = 7L * 24 * 60 * 60 * 1000
        private const val TMP = ".tmp"
        private const val TRASH = ".trash"
        private const val CANVAS_FILE = ".canvas.json"
        private const val CANVAS_MAX_BYTES = 8L * 1024 * 1024

        @Volatile private var shared: NoteStore? = null

        /** The app-wide store over `filesDir/notes` (the same instance everywhere, so the lock is shared). */
        fun forContext(context: Context): NoteStore {
            val dir = File(context.applicationContext.filesDir, "notes")
            return shared?.takeIf { it.dir == dir } ?: synchronized(this) {
                shared?.takeIf { it.dir == dir } ?: NoteStore(dir).also { it.recover(); it.purgeTrash(); shared = it }
            }
        }

        /** Drops the cached [forContext] instance — tests that swap the app's files dir. */
        internal fun resetShared() { shared = null }

        /** Test seam: make [forContext] hand out [store] (its [dir] must be the app's notes dir). */
        internal fun installShared(store: NoteStore) { shared = store }
    }

    private val lock = Any()

    /** Bumped by every mutation of the notes (create/update/delete/restore). Screens compare it to skip
     *  rebuilding when nothing changed. */
    @Volatile var changeStamp: Long = 0L
        private set
    private fun touched() { changeStamp = changeStamp + 1 }
    private val trashDir get() = File(dir, TRASH)

    init { dir.mkdirs() }

    private fun file(id: String) = File(dir, id + NoteFormat.EXT)
    private fun validId(id: String) = id.isNotEmpty() && id.none { it == '/' || it == '\\' || it == '\u0000' } && !id.startsWith(".")

    /** Crash cleanup, see the class doc. Returns how many files it touched. */
    fun recover(): Int = synchronized(lock) {
        var n = 0
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name == CANVAS_FILE + TMP) { f.delete(); n++ }   // a canvas save that died before its rename: the old sidecar is intact
            else if (f.isFile && f.name.endsWith(NoteFormat.EXT + TMP)) {
                val real = File(dir, f.name.removeSuffix(TMP))
                if (real.exists()) f.delete() else f.renameTo(real)
                n++
            }
        }
        n
    }

    /** Write [text] to [target] atomically (temp file in the same dir, fsync, rename). */
    private fun atomicWrite(target: File, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "note too large" }
        val tmp = File(target.parentFile, target.name + TMP)
        try {
            openOutput(tmp).use { out ->
                out.write(bytes)
                out.flush()
                (out as? FileOutputStream)?.fd?.sync()
            }
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            // A failed write (disk full) must not leave its half-file behind: recover() would later promote a lone
            // scratch file to a real, truncated note.
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun read(f: File): Note? = runCatching {
        if (f.length() > MAX_BYTES) return null
        val id = f.name.removeSuffix(NoteFormat.EXT)
        val (meta, body) = NoteFormat.parse(String(f.readBytes(), StandardCharsets.UTF_8))
        val modified = f.lastModified()
        Note(id, body, NoteFormat.createdFromId(id) ?: modified, modified, meta)
    }.getOrNull()

    /** Create a note. [meta] is the optional front matter (title/source/from). [createdAt]/[modifiedAt] let an
     *  import keep a file's own dates. Null if too large. */
    fun create(body: String, meta: Map<String, String> = emptyMap(), createdAt: Long? = null, modifiedAt: Long? = null): Note? = synchronized(lock) {
        val now = createdAt ?: clock()
        val base = NoteFormat.idFor(now, body, meta[NoteFormat.KEY_TITLE])
        var id = base
        var n = 2
        while (file(id).exists() || File(trashDir, id + NoteFormat.EXT).exists()) id = base + "-" + n++
        val text = NoteFormat.serialize(body, meta)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES) return null
        dir.mkdirs()
        atomicWrite(file(id), text)
        modifiedAt?.let { file(id).setLastModified(it) }
        touched()
        read(file(id))
    }

    /** Replace a note's body, keeping its meta. Null if the note is gone or the text is too large. */
    fun update(id: String, body: String, meta: Map<String, String>? = null): Note? = synchronized(lock) {
        if (!validId(id)) return null
        val f = file(id)
        val current = read(f) ?: return null
        val text = NoteFormat.serialize(body, meta ?: current.meta)
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_BYTES) return null
        atomicWrite(f, text)
        touched()
        read(f)
    }

    fun get(id: String): Note? = synchronized(lock) { if (validId(id)) read(file(id)) else null }

    /** Every note, newest first (by creation time, then id). Unreadable or oversized files are skipped. */
    fun list(): List<Note> = synchronized(lock) {
        (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(NoteFormat.EXT) && !it.name.startsWith(".") }
            .mapNotNull { read(it) }
            .sortedWith(compareByDescending<Note> { it.created }.thenByDescending { it.id })
    }

    /** Move a note to the trash. Returns it (for [restore]) or null if there was no such note. */
    fun delete(id: String): Note? = synchronized(lock) {
        if (!validId(id)) return null
        val f = file(id)
        val note = read(f) ?: return null
        trashDir.mkdirs()
        val dest = File(trashDir, f.name)
        Files.move(f.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        dest.setLastModified(clock())   // trash age is "time since deleted"
        touched()
        note
    }

    /** Undo [delete]. Falls back to rewriting from [note] when the trash entry is gone. */
    fun restore(note: Note): Note? = synchronized(lock) {
        if (!validId(note.id)) return null
        val dest = file(note.id)
        val trashed = File(trashDir, dest.name)
        if (dest.exists()) return read(dest)
        if (trashed.exists()) {
            val mtime = note.modified
            Files.move(trashed.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            dest.setLastModified(mtime)
        } else {
            atomicWrite(dest, NoteFormat.serialize(note.body, note.meta))
            dest.setLastModified(note.modified)
        }
        touched()
        read(dest)
    }

    /** The trashed note [id], left in the trash (so the list can label an Undo for a delete made elsewhere). */
    fun peekTrash(id: String): Note? = synchronized(lock) {
        if (!validId(id)) return null
        read(File(trashDir, id + NoteFormat.EXT))
    }

    /** Undo a [delete] by id (the editor deletes, finishes, and the list offers the undo). */
    fun restoreFromTrash(id: String): Note? = synchronized(lock) {
        if (!validId(id)) return null
        val dest = file(id)
        val trashed = File(trashDir, dest.name)
        if (dest.exists()) return read(dest)
        if (!trashed.exists()) return null
        Files.move(trashed.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
        touched()
        read(dest)
    }

    /** Permanently drop trash entries older than [maxAgeMs]. Returns how many. */
    fun purgeTrash(maxAgeMs: Long = TRASH_KEEP_MS): Int = synchronized(lock) {
        val cutoff = clock() - maxAgeMs
        var n = 0
        trashDir.listFiles()?.forEach { if (it.isFile && it.lastModified() < cutoff && it.delete()) n++ }
        n
    }

    // ── canvas sidecar ──

    private val canvasFile get() = File(dir, CANVAS_FILE)

    /**
     * The Canvas view's board: where each note's card sits, plus the board settings. One hidden JSON sidecar
     * (`.canvas.json`, schema in [CanvasJson]) beside the notes, so the notes stay bare Markdown and "export is
     * copy the folder" still holds. No file = an empty board (every note is then auto-placed by [CanvasReconcile]);
     * an unreadable file is parked as `.canvas.json.bad` and also reads as empty, so damage never blocks Notes.
     */
    fun loadCanvas(): CanvasState = synchronized(lock) {
        val f = canvasFile
        if (!f.isFile) return CanvasState()
        // A board is a few KB per hundred cards; anything past the cap is damage, parked without being read into memory.
        val text = if (f.length() > CANVAS_MAX_BYTES) null else runCatching { String(f.readBytes(), StandardCharsets.UTF_8) }.getOrNull()
        val parsed = try { CanvasJson.parse(text.orEmpty()) } catch (e: StackOverflowError) { null }   // pathologically nested JSON
        parsed ?: run {
            runCatching { Files.move(f.toPath(), File(dir, "$CANVAS_FILE.bad").toPath(), StandardCopyOption.REPLACE_EXISTING) }
            CanvasState()
        }
    }

    /** Persist [state] atomically. */
    fun saveCanvas(state: CanvasState) = synchronized(lock) {
        runCatching { atomicWrite(canvasFile, CanvasJson.write(state)) }
        Unit
    }

    /**
     * Substring + tag search over [notes] (default: every note). Whitespace-separated terms must ALL
     * match, case-insensitively, in the title, body or a tag; a term starting with `#` matches tags
     * only (exact tag, or a prefix of one). A blank query returns [notes] unchanged. Deliberately
     * not a search engine: a personal notebook is small, and a scan is instant.
     */
    fun search(query: String, notes: List<Note> = list()): List<Note> {
        val terms = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return notes
        return notes.filter { n ->
            val hay = (n.title + "\n" + n.body).lowercase(Locale.ROOT)
            terms.all { t ->
                if (t.startsWith("#") && t.length > 1) {
                    val tag = t.substring(1).lowercase(Locale.ROOT)
                    n.tags.any { it == tag || it.startsWith(tag) }
                } else {
                    val q = t.lowercase(Locale.ROOT)
                    hay.contains(q) || n.tags.any { it.contains(q) }
                }
            }
        }
    }
}
