package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Jotpad's editor: one plain [EditText], no toolbar clutter.
 *
 *  - AUTOSAVE: debounced ([SAVE_DEBOUNCE_MS] after the last edit) and always on pause/stop/destroy, so
 *    leaving the screen can never lose text. A brand-new note is not written until it has text, so backing out of an
 *    empty editor leaves nothing behind.
 *  - TITLE: derived from the first line ([NoteText.title]) and shown in the bar; an imported file keeps its name.
 *  - GRAPH: `[[links]]` and `#tags` are recognised and tinted lightly; the links strip under the text shows the
 *    notes this one links to (`→`) and is linked from (`←`); tapping one opens it (a not-yet-written title creates it).
 *  - Actions: monospace toggle, share (ACTION_SEND text), delete (undo is offered back in the list), and a
 *    menu with "Split selection into a new note", "Export as .md" and — for an imported file — "Save back".
 *
 * Extras: [EXTRA_NOTE_ID] opens an existing note; [EXTRA_TEXT] seeds a new one. Everything is local.
 */
class NoteEditorActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    companion object {
        const val EXTRA_NOTE_ID = "note_id"
        const val EXTRA_TEXT = "text"
        /** Result extra: id of a note this screen deleted, so the list can offer Undo. */
        const val RESULT_DELETED_ID = "deleted_note_id"
        const val SAVE_DEBOUNCE_MS = 800L
        const val PREF_MONO = "notes_mono"
        private const val REQ_EXPORT = 7101

        fun intent(context: Context, noteId: String?, seedText: String? = null): Intent =
            Intent(context, NoteEditorActivity::class.java).apply {
                noteId?.let { putExtra(EXTRA_NOTE_ID, it) }
                seedText?.let { putExtra(EXTRA_TEXT, it) }
                // Intent equality ignores extras: a per-note data URI is what lets REORDER_TO_FRONT find the editor
                // that already holds THIS note (and never mistake another note's editor for it).
                noteId?.let { data = Uri.parse("clackpad-note://note/" + Uri.encode(it)) }
            }

        /** Open [noteId] from a link: bring the editor already showing it to the front rather than stack a second. */
        private fun linkIntent(context: Context, noteId: String): Intent =
            intent(context, noteId).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val LINK = Color.parseColor("#7FB4FF")

    private lateinit var store: NoteStore
    private lateinit var edit: EditText
    private lateinit var titleView: TextView
    private lateinit var linksStrip: LinearLayout
    private lateinit var linksScroll: HorizontalScrollView
    private lateinit var monoBtn: TextView

    private var noteId: String? = null
    private var lastSaved: String? = null
    private var density = 1f
    private val main = Handler(Looper.getMainLooper())
    private val saveRunnable = Runnable { flushSave() }
    private var loading = false
    private var metaTitle: String? = null
    private var lastChips: List<LinkChip>? = null
    private var linksRequest = 0
    private var resumedOnce = false
    private val linksExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    private class MarkSpan(color: Int) : ForegroundColorSpan(color)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        val d = density
        store = NoteStore.forContext(this)
        noteId = intent?.getStringExtra(EXTRA_NOTE_ID) ?: savedInstanceState?.getString(EXTRA_NOTE_ID)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // ── bar: back · title · Aa · share · menu ──
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        }
        bar.addView(iconButton("‹", "Back", 24f) { finish() })
        titleView = TextView(this).apply {
            textSize = 15f; setTextColor(SUB); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        bar.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        monoBtn = iconButton("Aa", "Monospace font", 15f) { toggleMono() }
        bar.addView(monoBtn)
        bar.addView(iconButton("↗", "Share note", 18f) { share() })
        bar.addView(iconButton("⋯", "More actions", 20f) { showMenu() })
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── the text ──
        edit = EditText(this).apply {
            background = null
            setTextColor(FG); setHintTextColor(SUB)
            hint = "Jot something…"
            textSize = 16.5f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setLineSpacing(0f, 1.25f)
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            contentDescription = "Note text"
            applyTypeface(getSharedPreferences("clackpad_prefs", MODE_PRIVATE).getBoolean(PREF_MONO, false), this)
        }
        root.addView(edit, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ── links strip (hidden when empty) ──
        linksStrip = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        linksScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.INVISIBLE      // height stays reserved, so typing never resizes the editor
            minimumHeight = (60 * d).toInt()
            setPadding((12 * d).toInt(), (6 * d).toInt(), (12 * d).toInt(), (6 * d).toInt())
            addView(linksStrip)
        }
        root.addView(linksScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }

        loadInitial(savedInstanceState)
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (loading) return
                highlight(s)
                refreshTitle()   // cheap: title cached, no file read
                main.removeCallbacks(saveRunnable)
                main.postDelayed(saveRunnable, SAVE_DEBOUNCE_MS)
            }
        })
        if (noteId == null) edit.requestFocus()
    }

    private fun loadInitial(saved: Bundle?) {
        loading = true
        val existing = noteId?.let { store.get(it) }
        val text = when {
            existing != null -> existing.body
            else -> {
                noteId = null
                intent?.getStringExtra(EXTRA_TEXT).orEmpty()
            }
        }
        edit.setText(text)
        edit.setSelection(if (existing != null) 0 else text.length)
        lastSaved = existing?.body
        metaTitle = existing?.title?.takeIf { existing.meta.containsKey(NoteFormat.KEY_TITLE) }
        loading = false
        highlight(edit.text)
        refreshTitle()
        refreshLinks()
    }

    // ── autosave ───────────────────────────────────────────────────────

    /** Write the text now if it changed. Safe to call any time (pause, stop, destroy, the debounce). */
    internal fun flushSave() {
        main.removeCallbacks(saveRunnable)
        val text = edit.text.toString()
        if (text == lastSaved) return
        try {
            writeNote(text)
        } catch (e: java.io.IOException) {
            // Disk full / read-only storage: the text is still in the editor and lastSaved is unchanged, so the next
            // flush tries again. One calm line, not one per keystroke.
            if (!saveFailureShown) { saveFailureShown = true; toast(getString(R.string.note_save_failed)) }
            return
        }
        saveFailureShown = false
        refreshLinks()
    }

    private var saveFailureShown = false

    private fun writeNote(text: String) {
        val id = noteId
        if (id == null) {
            if (text.isBlank()) return                      // never create an empty note
            val made = store.create(text)
            if (made == null) { toast("This note is too large to save."); return }
            noteId = made.id
            lastSaved = text
            // Now this editor holds a real note: give it the per-note data URI so a link to it reorders to front.
            setIntent(NoteEditorActivity.intent(this, made.id))
        } else {
            val updated = store.update(id, text)
            if (updated == null) {
                // The note vanished underneath us (deleted elsewhere): keep the user's text as a new note.
                if (text.isNotBlank()) store.create(text)?.let { noteId = it.id; lastSaved = text }
                return
            }
            lastSaved = text
        }
    }

    internal fun currentNoteId(): String? = noteId
    internal fun editTextForTest(): EditText = edit
    /** TEST SEAM: wait for the background links build queued so far (the caller then idles the main looper). */
    internal fun awaitLinksForTest() { runCatching { linksExecutor.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS) } }

    override fun onResume() {
        super.onResume()
        if (!resumedOnce) { resumedOnce = true; return }   // onCreate already loaded and refreshed
        // Back from a linked note (or any other editor): pick up edits made there, but never clobber unsaved typing.
        val id = noteId
        val stored = id?.let { store.get(it) }
        // parse() strips a leading BOM that the editor text may still carry: compare without it so it can't loop.
        val storedBare = stored?.body?.removePrefix("\uFEFF")
        val savedBare = lastSaved?.removePrefix("\uFEFF")
        if (stored != null && storedBare != savedBare && edit.text.toString() == lastSaved) {
            loading = true
            val sel = edit.selectionStart.coerceIn(0, stored.body.length)
            edit.setText(stored.body)
            edit.setSelection(sel)
            lastSaved = stored.body
            loading = false
            highlight(edit.text)
        }
        if (stored != null) metaTitle = stored.title.takeIf { stored.meta.containsKey(NoteFormat.KEY_TITLE) }
        refreshTitle()
        refreshLinks()
    }

    override fun onPause() { flushSave(); super.onPause() }
    override fun onStop() { flushSave(); super.onStop() }
    override fun onDestroy() {
        main.removeCallbacks(saveRunnable); flushSave()
        linksRequest++                       // drop any in-flight links result
        linksExecutor.shutdown()
        super.onDestroy()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        flushSave()
        noteId?.let { outState.putString(EXTRA_NOTE_ID, it) }
        super.onSaveInstanceState(outState)
    }

    // ── title, tinting, links strip ───────────────────────────────────

    private fun refreshTitle() {
        val t = metaTitle ?: NoteText.title(edit.text.toString())
        titleView.text = t.ifEmpty { "New note" }
    }

    private fun highlight(s: Editable) {
        s.getSpans(0, s.length, MarkSpan::class.java).forEach { s.removeSpan(it) }
        if (s.length > 50_000) return          // light highlighting only: never worth a stall on a huge file
        for (m in NoteText.marks(s)) {
            s.setSpan(MarkSpan(if (m.isLink) LINK else ACCENT), m.start, m.end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Rebuild the chip data off the main thread (it reads every note); only a changed list touches the views. */
    private fun refreshLinks() {
        val id = noteId
        val request = ++linksRequest
        if (id == null) { applyChips(emptyList()); return }
        try {
            linksExecutor.execute {
                val note = store.get(id)
                val chips = if (note == null) emptyList() else LinkChips.build(NoteIndex(store.list()), note)
                main.post { if (request == linksRequest) applyChips(chips) }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // Shutting down: nothing to refresh.
        }
    }

    private fun applyChips(chips: List<LinkChip>) {
        if (chips == lastChips) return
        lastChips = chips
        val scrollX = linksScroll.scrollX
        linksStrip.removeAllViews()
        for (c in chips) linksStrip.addView(linkChip(c.label, c.desc, stub = c.stub) {
            val target = c.noteId
            if (target != null) open(target) else c.stubTitle?.let { createStub(it) }
        })
        linksScroll.visibility = if (chips.isEmpty()) View.INVISIBLE else View.VISIBLE
        if (scrollX > 0) linksScroll.post { linksScroll.scrollTo(scrollX, 0) }
    }

    private fun open(id: String) {
        flushSave()
        startActivity(linkIntent(this, id))
    }

    private fun createStub(title: String) {
        flushSave()
        // The title may have been written since the strip was built (or from another editor): open it, don't duplicate.
        val existing = NoteIndex(store.list()).resolve(title)
        if (existing != null) { startActivity(linkIntent(this, existing.id)); return }
        val made = store.create("# $title\n\n") ?: return
        startActivity(linkIntent(this, made.id))
    }

    // ── actions ────────────────────────────────────────────────────────

    private fun applyTypeface(mono: Boolean, v: TextView) { v.typeface = if (mono) Typeface.MONOSPACE else Typeface.DEFAULT }

    private fun toggleMono() {
        val prefs = getSharedPreferences("clackpad_prefs", MODE_PRIVATE)
        val on = !prefs.getBoolean(PREF_MONO, false)
        prefs.edit().putBoolean(PREF_MONO, on).apply()
        applyTypeface(on, edit)
    }

    private fun share() {
        flushSave()
        val text = edit.text.toString()
        if (text.isBlank()) { toast("Nothing to share yet."); return }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            NoteText.title(text).takeIf { it.isNotEmpty() }?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        runCatching { startActivity(Intent.createChooser(send, "Share note")) }
    }

    private fun delete() {
        flushSave()
        val id = noteId
        if (id != null) {
            store.delete(id)
            setResult(RESULT_OK, Intent().putExtra(RESULT_DELETED_ID, id))
        }
        noteId = null
        lastSaved = edit.text.toString()    // nothing left to flush
        finish()
    }

    private fun showMenu() {
        flushSave()
        val note = noteId?.let { store.get(it) }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (edit.selectionStart != edit.selectionEnd) items += "Split selection into a new note" to { splitSelection() }
        items += "Export as .md" to { export() }
        if (note?.source != null) items += "Save back to the original file" to { saveBack(note) }
        items += "Delete note" to { confirmDelete() }
        AlertDialog.Builder(this)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .show()
    }

    private fun confirmDelete() { delete() }

    private fun splitSelection() {
        flushSave()
        val parent = noteId ?: run { toast("Write the note first."); return }
        val a = minOf(edit.selectionStart, edit.selectionEnd)
        val b = maxOf(edit.selectionStart, edit.selectionEnd)
        val piece = edit.text.substring(a, b).trim()
        if (piece.isEmpty()) return
        val made = store.create(piece, mapOf(NoteFormat.KEY_FROM to parent)) ?: run { toast("That selection is too large."); return }
        val title = made.displayTitle
        // Replace the selection with a link only when the title is link-safe; otherwise keep the text and just
        // record the split (the graph still draws the "split from" edge).
        if (title.none { it == '[' || it == ']' || it == '|' || it == '\n' }) {
            edit.text.replace(a, b, "[[$title]]")
            flushSave()
            toast("Moved to “$title”.")
        } else toast("Copied into a new note.")
    }

    private fun export() {
        val note = noteId?.let { store.get(it) } ?: run { toast("Nothing to export yet."); return }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/markdown"
            putExtra(Intent.EXTRA_TITLE, NoteImport.exportName(note))
        }
        runCatching { startActivityForResult(i, REQ_EXPORT) }.onFailure { toast("No file picker available.") }
    }

    private fun saveBack(note: Note) {
        val uri = note.source?.let { runCatching { Uri.parse(it) }.getOrNull() } ?: return
        val err = NoteImporter.writeBack(this, uri, edit.text.toString())
        toast(err?.let { "$it Use Export instead." } ?: "Saved to ${note.title}.")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_EXPORT && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            val err = NoteImporter.writeBack(this, uri, edit.text.toString())
            toast(err ?: "Exported.")
        }
    }

    // ── small views ────────────────────────────────────────────────────

    private fun iconButton(label: String, desc: String, size: Float, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = size; setTextColor(FG); gravity = Gravity.CENTER
        minWidth = (48 * density).toInt(); minHeight = (48 * density).toInt()
        contentDescription = desc
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun linkChip(label: String, desc: String, stub: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 13.5f
        setTextColor(if (stub) SUB else FG)
        maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = (48 * density).toInt()
        setPadding((14 * density).toInt(), 0, (14 * density).toInt(), 0)
        background = GradientDrawable().apply { cornerRadius = 18 * density; setColor(CARD) }
        contentDescription = desc
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { rightMargin = (8 * density).toInt() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
