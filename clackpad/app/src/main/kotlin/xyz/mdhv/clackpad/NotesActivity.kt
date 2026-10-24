package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The Notes screen: everything jotted from the keyboard, the editor or an opened file, in two views.
 *
 *  - LIST (this screen): newest first, grouped by day, each row showing title, first-line snippet and tags.
 *    Tap opens it in [NoteEditorActivity]; long-press deletes it with an Undo bar (the file is parked in a trash
 *    folder, so Undo survives even if the process dies). A search box filters by words and `#tags`.
 *  - GRAPH: [NotesGraphActivity], the shared word-graph page fed from the same notes.
 *
 * Header actions: New note, Open file (Storage Access Framework, any text type plus octet-stream for `.md`).
 * Built from plain views in the Dictionary/Settings dark look; no layout XML.
 */
class NotesActivity : Activity() {

    companion object {
        private const val REQ_OPEN = 7001
        private const val REQ_EDIT = 7002
        internal const val ROW_TAG_PREFIX = "note-row:"

        /** The List | Graph toggle both screens carry, so each is one tap from the other. */
        fun viewToggle(context: Context, graphSelected: Boolean, onList: () -> Unit, onGraph: () -> Unit): View {
            val d = context.resources.displayMetrics.density
            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = 20 * d; setColor(Color.parseColor("#15131D")); setStroke(d.toInt().coerceAtLeast(1), Color.parseColor("#23202F"))
                }
                setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            }
            fun seg(label: String, selected: Boolean, desc: String, click: () -> Unit) = TextView(context).apply {
                text = label; textSize = 13.5f; gravity = Gravity.CENTER
                minWidth = (64 * d).toInt(); minHeight = (48 * d).toInt()
                isClickable = true; isFocusable = true
                contentDescription = desc + if (selected) ", selected" else ""
                if (selected) {
                    background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(Color.parseColor("#241F37")) }
                    setTextColor(Color.parseColor("#F2F2F2")); setTypeface(null, Typeface.BOLD)
                } else setTextColor(Color.parseColor("#8E8E9A"))
                setOnClickListener { click() }
            }
            track.addView(seg("List", !graphSelected, "Chronological list", onList))
            track.addView(seg("Graph", graphSelected, "Notes graph", onGraph))
            return track
        }
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val SEG = Color.parseColor("#15131D")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val BORDER = Color.parseColor("#23202F")

    private lateinit var store: NoteStore
    private lateinit var listHolder: LinearLayout
    private lateinit var search: EditText
    private lateinit var undoBar: LinearLayout
    private lateinit var undoLabel: TextView
    private var density = 1f
    private var all: List<Note> = emptyList()
    private var pendingUndo: Note? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        val d = density
        store = NoteStore.forContext(this)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // ── header: title · toggle · New · Open file ──
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "Notes"; textSize = 21f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(viewToggle(this, graphSelected = false, onList = {}, onGraph = { openGraph() }))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── where the notes live ──
        root.addView(TextView(this).apply {
            text = "Notes live only on this device, as plain Markdown files in Clackpad's private storage. " +
                "They are never uploaded. Jot from any app with the keyboard's Jot tab."
            textSize = 12f; setTextColor(SUB)
            setPadding((18 * d).toInt(), 0, (18 * d).toInt(), (8 * d).toInt())
        })

        // ── search + actions ──
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), 0, (6 * d).toInt(), (6 * d).toInt())
        }
        search = EditText(this).apply {
            hint = "Search notes or #tags"; setHintTextColor(SUB); setTextColor(FG); textSize = 15f
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(SEG) }
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            minHeight = (48 * d).toInt()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1; isSingleLine = true
            contentDescription = "Search notes"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { render() }
            })
        }
        tools.addView(search, LinearLayout.LayoutParams(0, (48 * d).toInt(), 1f))
        tools.addView(actionButton("Open", "Open a text or Markdown file as a note") { pickFile() })
        tools.addView(actionButton("+ New", "Write a new note") { startActivityForResult(NoteEditorActivity.intent(this@NotesActivity, null), REQ_EDIT) })
        root.addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── the list ──
        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (24 * d).toInt()) }
        val scroll = ScrollView(this).apply { addView(listHolder) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ── undo bar ──
        undoLabel = TextView(this).apply { textSize = 14f; setTextColor(FG) }
        undoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(Color.parseColor("#241F37")) }
            setPadding((16 * d).toInt(), 0, (6 * d).toInt(), 0)
            addView(undoLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@NotesActivity).apply {
                text = "UNDO"; textSize = 13.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER; minWidth = (72 * d).toInt(); minHeight = (48 * d).toInt()
                contentDescription = "Undo delete"
                isClickable = true; isFocusable = true
                setOnClickListener { undoDelete() }
            })
        }
        root.addView(undoBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins((14 * d).toInt(), (4 * d).toInt(), (14 * d).toInt(), (8 * d).toInt()) })

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        all = store.list()
        render()
    }

    /** Rebuild the list for the current search text. */
    private fun render() {
        val d = density
        listHolder.removeAllViews()
        val q = search.text?.toString().orEmpty()
        val shown = store.search(q, all)
        if (shown.isEmpty()) {
            listHolder.addView(TextView(this).apply {
                text = if (all.isEmpty()) "No notes yet.\nTap + New to write one, or open the keyboard's Jot tab in any app and save what you have typed."
                else "No notes match “${q.trim()}”."
                textSize = 14.5f; setTextColor(SUB); gravity = Gravity.CENTER
                setPadding((12 * d).toInt(), (48 * d).toInt(), (12 * d).toInt(), 0)
            })
            return
        }
        val now = System.currentTimeMillis()
        for (g in NoteDays.group(shown, now)) {
            listHolder.addView(TextView(this).apply {
                text = g.label.uppercase(); textSize = 11.5f; setTextColor(SUB); letterSpacing = 0.06f
                setTypeface(null, Typeface.BOLD)
                setPadding((6 * d).toInt(), (16 * d).toInt(), 0, (6 * d).toInt())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            })
            for (n in g.notes) listHolder.addView(row(n, now))
        }
    }

    private fun row(n: Note, now: Long): View {
        val d = density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = ROW_TAG_PREFIX + n.id
            minimumHeight = (56 * d).toInt()
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(CARD); setStroke(d.toInt().coerceAtLeast(1), BORDER) }
            isClickable = true; isFocusable = true; isLongClickable = true
            val tags = n.tags.take(3).joinToString(" ") { "#$it" }
            contentDescription = buildString {
                append(n.displayTitle)
                if (n.snippet.isNotEmpty()) append(". ").append(n.snippet)
                if (tags.isNotEmpty()) append(". Tags ").append(tags)
                append(". Long press to delete.")
            }
            setOnClickListener { startActivityForResult(NoteEditorActivity.intent(this@NotesActivity, n.id), REQ_EDIT) }
            setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); delete(n.id); true }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (8 * d).toInt() }
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = n.displayTitle; textSize = 16f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(TextView(this).apply {
            text = NoteDays.stamp(n.created, now); textSize = 11.5f; setTextColor(SUB)
            setPadding((8 * d).toInt(), 0, 0, 0)
        })
        col.addView(top)
        if (n.snippet.isNotEmpty()) col.addView(TextView(this).apply {
            text = n.snippet; textSize = 13.5f; setTextColor(SUB); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (3 * d).toInt(), 0, 0)
        })
        if (n.tags.isNotEmpty()) col.addView(TextView(this).apply {
            text = n.tags.take(4).joinToString("  ") { "#$it" }; textSize = 12f; setTextColor(ACCENT)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (4 * d).toInt(), 0, 0)
        })
        return col
    }

    // ── delete + undo ──

    internal fun delete(id: String) {
        val removed = store.delete(id) ?: return
        pendingUndo = removed
        undoLabel.text = "Deleted “${removed.displayTitle}”"
        undoBar.visibility = View.VISIBLE
        undoBar.removeCallbacks(hideUndo)
        undoBar.postDelayed(hideUndo, 7000)
        reload()
    }

    private val hideUndo = Runnable { undoBar.visibility = View.GONE; pendingUndo = null }

    internal fun undoDelete() {
        val n = pendingUndo ?: return
        store.restore(n)
        pendingUndo = null
        undoBar.visibility = View.GONE
        reload()
    }

    // ── actions ──

    private fun openGraph() { startActivity(NotesGraphActivity.intent(this)) }

    private fun pickFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, NoteImport.PICKER_MIME_TYPES)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        runCatching { startActivityForResult(i, REQ_OPEN) }.onFailure { toast("No file picker available.") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_OPEN -> if (resultCode == RESULT_OK) data?.data?.let { uri ->
                when (val o = NoteImporter.importUri(this, uri, persist = true)) {
                    is NoteImporter.Outcome.Imported -> startActivityForResult(NoteEditorActivity.intent(this, o.note.id), REQ_EDIT)
                    is NoteImporter.Outcome.Refused -> toast(o.reason)
                }
            }
            REQ_EDIT -> data?.getStringExtra(NoteEditorActivity.RESULT_DELETED_ID)?.let { id ->
                // The editor deleted it (into the trash); offer the same Undo the long-press does.
                reload()
                pendingUndo = store.peekTrash(id)
                if (pendingUndo != null) {
                    undoLabel.text = "Deleted “${pendingUndo!!.displayTitle}”"
                    undoBar.visibility = View.VISIBLE
                    undoBar.removeCallbacks(hideUndo)
                    undoBar.postDelayed(hideUndo, 7000)
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun actionButton(label: String, desc: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 14f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
        gravity = Gravity.CENTER; minWidth = (56 * density).toInt(); minHeight = (48 * density).toInt()
        setPadding((10 * density).toInt(), 0, (10 * density).toInt(), 0)
        contentDescription = desc
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }
}
