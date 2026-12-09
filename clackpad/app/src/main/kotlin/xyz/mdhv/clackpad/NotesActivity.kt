package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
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
import android.view.Window
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** The three ways to look at the same notes. [key] is what is remembered in prefs. */
enum class NotesView(val key: String) {
    LIST("list"), CANVAS("canvas"), GRAPH("graph");

    companion object { fun of(key: String?) = values().firstOrNull { it.key == key } ?: LIST }
}

/**
 * The Notes screen: everything jotted from the keyboard, the editor or an opened file, in three views chosen with
 * one segmented switcher (remembered in prefs, [NotesView]).
 *
 *  - LIST: newest first, grouped by day, each row showing title, first-line snippet and tags.
 *    Tap opens it in [NoteEditorActivity]; long-press deletes it with an Undo bar (the file is parked in a trash
 *    folder, so Undo survives even if the process dies). A search box filters by words and `#tags`.
 *  - CANVAS: [NoteCanvasView], an infinite pan/zoom board of post-it / page cards (positions in the store's
 *    `.canvas.json` sidecar). The same search dims the notes that do not match.
 *  - GRAPH: [NotesGraphActivity], the shared word-graph page fed from the same notes; the switcher's third
 *    segment opens it and its own switcher brings you back.
 *
 * Header actions: board settings (canvas only) and a menu with Export notes... / Import zip... / Import folder...
 * Tools row: search, Open file (Storage Access Framework, any text type plus octet-stream for `.md`), New note.
 * Built from plain views in the Dictionary/Settings dark look; no layout XML.
 */
class NotesActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    companion object {
        private const val REQ_OPEN = 7001
        private const val REQ_EDIT = 7002
        private const val REQ_EXPORT_ZIP = 7003
        private const val REQ_EXPORT_TREE = 7004
        private const val REQ_IMPORT_ZIP = 7005
        private const val REQ_IMPORT_TREE = 7006
        internal const val ROW_TAG_PREFIX = "note-row:"
        internal const val CANVAS_TAG = "notes-canvas"
        internal const val SWITCH_TAG_PREFIX = "notes-view:"
        const val PREF_VIEW = "notes_view"
        const val PREF_BASE_VIEW = "notes_view_base"

        /** The remembered view; [NotesView.GRAPH] means "open the graph", its base view is what Notes itself shows. */
        fun savedView(context: Context): NotesView =
            NotesView.of(context.getSharedPreferences("clackpad_prefs", MODE_PRIVATE).getString(PREF_VIEW, null))

        fun savedBase(context: Context): NotesView =
            NotesView.of(context.getSharedPreferences("clackpad_prefs", MODE_PRIVATE).getString(PREF_BASE_VIEW, null)).let { if (it == NotesView.GRAPH) NotesView.LIST else it }

        fun saveView(context: Context, v: NotesView) {
            val e = context.getSharedPreferences("clackpad_prefs", MODE_PRIVATE).edit().putString(PREF_VIEW, v.key)
            if (v != NotesView.GRAPH) e.putString(PREF_BASE_VIEW, v.key)
            e.apply()
        }

        /** The List | Canvas | Graph switcher both screens carry: one segmented control, 48dp targets. */
        fun viewSwitcher(context: Context, selected: NotesView, onSelect: (NotesView) -> Unit): View {
            val d = context.resources.displayMetrics.density
            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply {
                    cornerRadius = 22 * d; setColor(Color.parseColor("#15131D")); setStroke(d.toInt().coerceAtLeast(1), Color.parseColor("#23202F"))
                }
                setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            }
            fun seg(v: NotesView, label: String, desc: String) = TextView(context).apply {
                val on = v == selected
                text = label; textSize = 13.5f; gravity = Gravity.CENTER
                minHeight = (48 * d).toInt()
                tag = SWITCH_TAG_PREFIX + v.key
                isClickable = true; isFocusable = true
                contentDescription = desc + if (on) ", " + context.getString(R.string.s_selected) else ""
                if (on) {
                    background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(Color.parseColor("#241F37")) }
                    setTextColor(Color.parseColor("#F2F2F2")); setTypeface(null, Typeface.BOLD)
                } else setTextColor(Color.parseColor("#8E8E9A"))
                setOnClickListener { onSelect(v) }
            }
            val lp = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
            track.addView(seg(NotesView.LIST, context.getString(R.string.s_list), context.getString(R.string.s_chronological_list)), lp())
            track.addView(seg(NotesView.CANVAS, context.getString(R.string.s_canvas), context.getString(R.string.s_canvas_board)), lp())
            track.addView(seg(NotesView.GRAPH, context.getString(R.string.s_graph), context.getString(R.string.s_notes_graph)), lp())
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
    private lateinit var listScroll: ScrollView
    private lateinit var canvas: NoteCanvasView
    private lateinit var switcherSlot: FrameLayout
    private lateinit var configButton: View
    private var current = NotesView.LIST
    private var pendingAt: Pair<Float, Float>? = null
    private var canvasSeen = false
    private var loadedOnce = false
    private val changeGate = ChangeGate()
    private var exportFormat = NoteExport.Format.OBSIDIAN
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

        // ── header: title · board settings (canvas) · menu ──
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((18 * d).toInt(), (10 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.s_notes); textSize = 21f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        configButton = iconButton(Icon.TUNE, getString(R.string.s_board_settings)) { showBoardSettings() }
        header.addView(configButton, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
        header.addView(iconButton(Icon.MORE, getString(R.string.s_more_options)) { showMoreMenu() }, LinearLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt()))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The section tabs are always the first thing under the status bar, the same on all six screens.
        root.addView(SectionTabs.build(this, SectionTabs.Section.NOTES, FG), 0)

        // ── the one view switcher (rebuilt when the view changes, so the selected segment follows) ──
        switcherSlot = FrameLayout(this).apply { setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (4 * d).toInt()) }
        root.addView(switcherSlot, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── search + actions ──
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), 0, (6 * d).toInt(), (6 * d).toInt())
        }
        search = EditText(this).apply {
            hint = getString(R.string.s_search_notes_or_tags); setHintTextColor(SUB); setTextColor(FG); textSize = 15f
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(SEG) }
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            minHeight = (48 * d).toInt()
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1; isSingleLine = true
            contentDescription = getString(R.string.s_search_notes)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { render(); if (::canvas.isInitialized) updateHighlight() }
            })
        }
        tools.addView(search, LinearLayout.LayoutParams(0, (48 * d).toInt(), 1f))
        tools.addView(actionButton(getString(R.string.s_open), getString(R.string.s_open_a_text_or_markdown_file_as_a)) { pickFile() })
        tools.addView(actionButton(getString(R.string.s_new), getString(R.string.s_write_a_new_note)) {
            if (current == NotesView.CANVAS && canvas.width > 0) {
                val cam = canvas.camera
                pendingAt = CanvasMath.toWorldX(cam, density, canvas.width / 2f) to CanvasMath.toWorldY(cam, density, canvas.height / 2f)
            }
            startActivityForResult(NoteEditorActivity.intent(this@NotesActivity, null), REQ_EDIT)
        })
        root.addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── the list and the canvas share one frame; the switcher shows one ──
        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (24 * d).toInt()) }
        listScroll = ScrollView(this).apply { addView(listHolder) }
        canvas = NoteCanvasView(this).apply { tag = CANVAS_TAG; host = canvasHost }
        val frame = FrameLayout(this)
        frame.addView(listScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(canvas, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // ── undo bar ──
        undoLabel = TextView(this).apply { textSize = 14f; setTextColor(FG) }
        undoBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(Color.parseColor("#241F37")) }
            setPadding((16 * d).toInt(), 0, (6 * d).toInt(), 0)
            addView(undoLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@NotesActivity).apply {
                text = getString(R.string.s_undo); textSize = 13.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER; minWidth = (72 * d).toInt(); minHeight = (48 * d).toInt()
                contentDescription = getString(R.string.s_undo_delete)
                isClickable = true; isFocusable = true
                setOnClickListener { undoDelete() }
            })
        }
        root.addView(undoBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins((14 * d).toInt(), (4 * d).toInt(), (14 * d).toInt(), (8 * d).toInt()) })

        setContentView(root)
        current = savedView(this).let { if (it == NotesView.GRAPH) savedBase(this) else it }
        applyView()
        if (savedInstanceState == null && savedView(this) == NotesView.GRAPH) openGraph()
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    override fun onResume() {
        super.onResume()
        // Nothing written since the last build (a plain return from a screen that changed nothing): skip the rebuild.
        if (loadedOnce && !changeGate.changed(store.changeStamp)) { syncSavedView(); return }
        reload()
    }

    /** Returning from the graph screen: its switcher may have asked for List or Canvas. */
    private fun syncSavedView() {
        val saved = savedView(this)
        if (saved != NotesView.GRAPH && saved != current) { current = saved; applyView() }
    }

    private fun reload() {
        changeGate.changed(store.changeStamp)
        all = store.list()
        loadedOnce = true
        // Returning from the graph screen: its switcher may have asked for List or Canvas.
        syncSavedView()
        render()
        if (current == NotesView.CANVAS) reloadCanvas()
    }

    // ── view switching ──

    private fun select(v: NotesView) {
        saveView(this, v)
        if (v == NotesView.GRAPH) { openGraph(); return }
        current = v
        applyView()
    }

    private fun applyView() {
        val canvasOn = current == NotesView.CANVAS
        listScroll.visibility = if (canvasOn) View.GONE else View.VISIBLE
        canvas.visibility = if (canvasOn) View.VISIBLE else View.GONE
        configButton.visibility = if (canvasOn) View.VISIBLE else View.INVISIBLE
        switcherSlot.removeAllViews()
        switcherSlot.addView(viewSwitcher(this, current) { select(it) })
        if (canvasOn) reloadCanvas()
    }

    // ── canvas ──

    private val canvasHost = object : NoteCanvasView.Host {
        override fun onOpenNote(id: String) { startActivityForResult(NoteEditorActivity.intent(this@NotesActivity, id), REQ_EDIT) }
        override fun onCardMenu(id: String) { showCardMenu(id) }
        override fun onAddNoteAt(wx: Float, wy: Float) {
            pendingAt = wx to wy
            startActivityForResult(NoteEditorActivity.intent(this@NotesActivity, null), REQ_EDIT)
        }
        override fun onStateChanged(state: CanvasState) { store.saveCanvas(state) }
    }

    /** Sync the board with the notes: place newcomers (a double-tapped spot first), drop vanished ones, save if changed. */
    internal fun reloadCanvas() {
        if (!::canvas.isInitialized || !loadedOnce) return
        val loaded = store.loadCanvas()
        val (st, changed) = CanvasReconcile.apply(loaded, all, pendingAt)
        if (pendingAt != null && st.cards.size > loaded.cards.size) pendingAt = null
        if (changed) store.saveCanvas(st)
        canvas.setData(all, st, CanvasLinks.compute(all), keepCamera = canvasSeen)
        if (!canvasSeen) {
            canvasSeen = true
            // A first look at a board with no saved view shows everything.
            if (loaded.cards.isEmpty() && st.cards.isNotEmpty()) canvas.fitAll()
        }
        updateHighlight()
    }

    private fun updateHighlight() {
        val q = if (::search.isInitialized) search.text?.toString().orEmpty() else ""
        canvas.highlight = if (q.isBlank()) null else store.search(q, all).map { it.id }.toSet()
    }

    private fun showCardMenu(id: String) {
        val card = canvas.card(id) ?: return
        val toPage = card.style == CardStyle.POSTIT
        val items = arrayOf(
            getString(R.string.s_open),
            getString(R.string.s_card_colour),
            getString(if (toPage) R.string.s_style_to_page else R.string.s_style_to_postit),
            getString(R.string.s_bring_to_front),
            getString(R.string.s_delete_from_canvas),
        )
        AlertDialog.Builder(this).setTitle(all.firstOrNull { it.id == id }?.displayTitle).setItems(items) { _, which ->
            when (which) {
                0 -> canvasHost.onOpenNote(id)
                1 -> showColourPicker(card)
                2 -> {
                    val ns = if (toPage) CardStyle.PAGE else CardStyle.POSTIT
                    canvas.updateCard(card.copy(style = ns, w = ns.w, h = ns.h, x = card.centerX - ns.w / 2, y = card.centerY - ns.h / 2))
                }
                3 -> canvas.bringToFront(id)
                4 -> canvas.updateCard(card.copy(hidden = true))
            }
        }.show()
    }

    private fun showColourPicker(card: CanvasCard) {
        val colours = intArrayOf(0) + CanvasPalette.ALL
        val names = colours.map { if (it == 0) getString(R.string.s_color_default) else NoteCanvasSheet.colorName(this, it) }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.s_card_colour).setItems(names) { _, which ->
            canvas.updateCard(card.copy(color = colours[which]))
        }.show()
    }

    private var sheet: Dialog? = null

    internal fun showBoardSettings() {
        val content = NoteCanvasSheet.build(this, canvas.state.config, object : NoteCanvasSheet.Callbacks {
            override fun onConfig(config: CanvasConfig) { canvas.setConfig(config) }
            override fun onFitAll() { canvas.fitAll(); sheet?.dismiss() }
            override fun onShowAll() {
                for (c in canvas.state.cards.values.filter { it.hidden }) canvas.updateCard(c.copy(hidden = false))
                sheet?.dismiss()
            }
        })
        val dlg = Dialog(this)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setContentView(ScrollView(this).apply { addView(content) })
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        sheet = dlg
        dlg.show()
    }

    // ── export / import ──

    private fun showMoreMenu() {
        val items = arrayOf(getString(R.string.s_export_notes), getString(R.string.s_import_zip), getString(R.string.s_import_folder))
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> showExportFormats()
                1 -> runCatching {
                    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
                    }, REQ_IMPORT_ZIP)
                }.onFailure { toast(getString(R.string.s_no_file_picker_available)) }
                2 -> runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_IMPORT_TREE) }
                    .onFailure { toast(getString(R.string.s_no_file_picker_available)) }
            }
        }.show()
    }

    private fun showExportFormats() {
        val fmts = NoteExport.Format.values()
        val names = arrayOf(getString(R.string.s_export_obsidian), getString(R.string.s_export_logseq), getString(R.string.s_export_markdown))
        AlertDialog.Builder(this).setTitle(R.string.s_export_notes).setItems(names) { _, which ->
            exportFormat = fmts[which]
            showExportDestinations()
        }.show()
    }

    private fun showExportDestinations() {
        val names = arrayOf(getString(R.string.s_export_save_zip), getString(R.string.s_export_to_folder), getString(R.string.s_export_share))
        AlertDialog.Builder(this).setTitle(R.string.s_export_notes).setItems(names) { _, which ->
            when (which) {
                0 -> runCatching {
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
                        putExtra(Intent.EXTRA_TITLE, NoteExportIo.zipName(exportFormat))
                    }, REQ_EXPORT_ZIP)
                }.onFailure { toast(getString(R.string.s_no_file_picker_available)) }
                1 -> runCatching { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_EXPORT_TREE) }
                    .onFailure { toast(getString(R.string.s_no_file_picker_available)) }
                2 -> {
                    val files = NoteExportIo.files(this, exportFormat, store)
                    val send = NoteExportIo.shareIntent(this, exportFormat, files, getString(R.string.s_export_notes))
                    if (send != null) runCatching { startActivity(send) }.onFailure { toast(getString(R.string.s_no_app_available_to_share)) }
                    else toast(getString(R.string.s_export_failed))
                }
            }
        }.show()
    }

    private fun importDone(r: NoteExportIo.ImportResult) {
        toast(when (r) {
            is NoteExportIo.ImportResult.Done -> getString(R.string.notes_imported, r.summary.imported, r.summary.skipped)
            NoteExportIo.ImportResult.Nothing -> getString(R.string.s_import_none)
            is NoteExportIo.ImportResult.Failed -> getString(R.string.s_could_not_read_that_file)
        })
        reload()
    }

    private enum class Icon { MORE, TUNE }

    /** A 48dp header icon drawn in code (the app ships no vector set for these two). */
    private fun iconButton(icon: Icon, desc: String, onClick: () -> Unit): View = object : View(this) {
        private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: android.graphics.Canvas) {
            val dd = resources.displayMetrics.density
            val cx = width / 2f; val cy = height / 2f
            p.color = if (isPressed) FG else Color.parseColor("#C9C9D6"); p.strokeCap = android.graphics.Paint.Cap.ROUND
            when (icon) {
                Icon.MORE -> { p.style = android.graphics.Paint.Style.FILL; for (i in -1..1) c.drawCircle(cx, cy + i * 6 * dd, 2f * dd, p) }
                Icon.TUNE -> for ((i, kx) in listOf(-0.4f, 0.5f, -0.1f).withIndex()) {
                    val y = cy + (i - 1) * 7 * dd
                    p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.8f * dd
                    c.drawLine(cx - 9 * dd, y, cx + 9 * dd, y, p)
                    p.style = android.graphics.Paint.Style.FILL
                    c.drawCircle(cx + kx * 9 * dd, y, 3 * dd, p)
                }
            }
        }
    }.apply {
        contentDescription = desc
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    /** Rebuild the list for the current search text. */
    private fun render() {
        val d = density
        listHolder.removeAllViews()
        val q = search.text?.toString().orEmpty()
        val shown = store.search(q, all)
        if (shown.isEmpty()) {
            listHolder.addView(TextView(this).apply {
                text = if (all.isEmpty()) getString(R.string.s_no_notes_yet)
                else getString(R.string.notes_no_match, q.trim())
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
        undoLabel.text = getString(R.string.notes_deleted, removed.displayTitle)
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
        runCatching { startActivityForResult(i, REQ_OPEN) }.onFailure { toast(getString(R.string.s_no_file_picker_available)) }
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
            REQ_EXPORT_ZIP -> if (resultCode == RESULT_OK) data?.data?.let { uri ->
                val ok = NoteExportIo.writeZip(this, uri, NoteExportIo.files(this, exportFormat, store))
                toast(getString(if (ok) R.string.s_exported else R.string.s_export_failed))
            }
            REQ_EXPORT_TREE -> if (resultCode == RESULT_OK) data?.data?.let { uri ->
                val files = NoteExportIo.files(this, exportFormat, store)
                Thread {
                    val n = runCatching { NoteExportIo.writeTree(this, uri, files) }.getOrDefault(0)
                    runOnUiThread { toast(getString(if (n == files.size && n > 0) R.string.s_exported else R.string.s_export_failed)) }
                }.start()
            }
            REQ_IMPORT_ZIP -> if (resultCode == RESULT_OK) data?.data?.let { importDone(NoteExportIo.importZip(this, it, store)) }
            REQ_IMPORT_TREE -> if (resultCode == RESULT_OK) data?.data?.let { importDone(NoteExportIo.importTree(this, it, store)) }
            REQ_EDIT -> data?.getStringExtra(NoteEditorActivity.RESULT_DELETED_ID)?.let { id ->
                // The editor deleted it (into the trash); offer the same Undo the long-press does. (onResume
                // follows and rebuilds on the changed stamp, but the Undo bar needs the list now.)
                reload()
                pendingUndo = store.peekTrash(id)
                if (pendingUndo != null) {
                    undoLabel.text = getString(R.string.notes_deleted, pendingUndo!!.displayTitle)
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
