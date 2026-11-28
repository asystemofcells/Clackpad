package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** One line of the My corrections list. [fix] is null for a word that is simply left alone. */
internal data class CorrectionRow(val kind: Kind, val typo: String, val fix: String?, val applied: Long = 0, val reverted: Long = 0) {
    /** MINE: only the user's own rule. EDITED: the user's rule over a fix Clackpad had identified. CLACKPAD: a fix Clackpad
     *  identified that the user has not touched. LEFT_ALONE: a word on the Never Correct list. */
    enum class Kind { MINE, EDITED, CLACKPAD, LEFT_ALONE }

    val keptPercent: Int? get() = if (applied <= 0) null else (((applied - reverted).coerceAtLeast(0)) * 100.0 / applied).toInt().coerceIn(0, 100)
}

/** Pure merge of the three sources the screen shows; unit-tested without a device. */
internal object CorrectionRows {
    /**
     * [rules] the user's rules, [identified] the typo -> fix pairs analytics has (empty when analytics is off), [never] the
     * Never Correct words. A word on the Never Correct list is shown as left alone whatever else says about it (the engine
     * never touches it, so a rule or an identified pair for it would be a promise nothing keeps). Mine and edited first
     * (A-Z), then Clackpad's own fixes by how often they fired, then the words left alone (A-Z). [query] filters on either side.
     */
    fun build(rules: Map<String, String>, identified: List<MistakeStat>, never: Collection<String>, query: String = ""): List<CorrectionRow> {
        val left = never.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val byTypo = identified.groupBy { it.typo }
        val out = ArrayList<CorrectionRow>()
        val seen = HashSet<String>()
        for ((typo, fix) in rules) {
            if (typo in left || !seen.add(typo)) continue
            val own = byTypo[typo]?.firstOrNull { it.fix == fix }
            val replaced = byTypo.containsKey(typo)
            out += CorrectionRow(
                if (replaced) CorrectionRow.Kind.EDITED else CorrectionRow.Kind.MINE, typo, fix,
                own?.applied ?: 0, own?.reverted ?: 0,
            )
        }
        val mine = out.sortedBy { it.typo }
        val clack = ArrayList<CorrectionRow>()
        for ((typo, list) in byTypo) {
            if (typo in left || typo in rules || !seen.add(typo)) continue
            val best = list.maxByOrNull { it.applied + it.reverted } ?: continue
            clack += CorrectionRow(CorrectionRow.Kind.CLACKPAD, typo, best.fix, best.applied, best.reverted)
        }
        clack.sortWith(compareByDescending<CorrectionRow> { it.applied }.thenBy { it.typo })
        val alone = left.sorted().map { CorrectionRow(CorrectionRow.Kind.LEFT_ALONE, it, null) }
        val q = query.trim().lowercase()
        val all = mine + clack + alone
        return if (q.isEmpty()) all else all.filter { it.typo.contains(q) || (it.fix?.contains(q) == true) }
    }
}

/**
 * MY CORRECTIONS: where the autocorrects Clackpad has identified become rules the user controls. Edit a fix and the user's
 * version wins over the built-in one ([UserCorrections], consulted first by [Autocorrect]); delete a pair to stop fixing
 * that word (the typo joins the Never Correct list, pref `no_correct`); add a pair of your own. Rows show `typo -> fix`,
 * how many times the fix was applied and how often it was kept when analytics has it (word-level analytics on); with
 * analytics off the list is the user's own rules and the Never Correct words, which can still be added and removed.
 *
 * Plain views in the same dark look as the other sections (no layout XML), edge-to-edge insets, every control at least
 * 48 dp, TalkBack labels. No explanatory prose (SettingsHelpGuardTest): empty = one dim line and Add. Every delete shows a
 * one-tap Undo strip. Words are never logged. Reached from Analytics > Mistakes and Settings > Typing.
 */
class UserCorrectionsActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    companion object {
        const val MAX_COLUMN_DP = 600
        /** The search box appears once the list is longer than this. */
        const val SEARCH_MIN = 8
        const val UNDO_MS = 6000L
        const val TAG_ADD = "uc-add"
        const val TAG_SEARCH = "uc-search"
        const val TAG_ROW = "uc-row:"
        const val TAG_EDIT = "uc-edit:"
        const val TAG_DELETE = "uc-delete:"
        const val TAG_TYPO_FIELD = "uc-typo-field"
        const val TAG_FIX_FIELD = "uc-fix-field"
        const val TAG_SAVE = "uc-save"
        const val TAG_CANCEL = "uc-cancel"
        const val TAG_ERROR = "uc-error"
        const val TAG_EMPTY = "uc-empty"
        const val TAG_UNDO_STRIP = "uc-undo-strip"
        const val TAG_UNDO = "uc-undo"
        fun intent(context: Context) = Intent(context, UserCorrectionsActivity::class.java)
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val CARD2 = Color.parseColor("#1B1830")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val BORDER = Color.parseColor("#23202F")
    private val DANGER = Color.parseColor("#FC8181")

    private var density = 1f
    private lateinit var prefs: SharedPreferences
    private lateinit var content: LinearLayout
    private lateinit var searchBox: EditText
    private lateinit var list: LinearLayout
    private lateinit var undoStrip: LinearLayout
    private lateinit var undoText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideUndo = Runnable { undoStrip.visibility = View.GONE; pendingUndo = null }
    private var pendingUndo: (() -> Unit)? = null
    private var query = ""
    /** The typo whose fix is being edited, [ADDING] for the add card, or null. */
    private var editing: String? = null
    private val ADDING = "\u0000add"

    private fun dp(v: Float) = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        prefs = getSharedPreferences("clackpad_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(6f), dp(10f), dp(2f))
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            minWidth = dp(48f); minHeight = dp(48f); isClickable = true; isFocusable = true
            contentDescription = getString(R.string.s_back)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.uc_title); textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(pill(getString(R.string.uc_add), getString(R.string.uc_add_cd), primary = true) { startEditing(ADDING) }.apply { tag = TAG_ADD })
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(6f), dp(16f), dp(28f)) }
        searchBox = EditText(this).apply {
            tag = TAG_SEARCH; hint = getString(R.string.uc_search); contentDescription = getString(R.string.uc_search)
            textSize = 15f; setTextColor(FG); setHintTextColor(Color.parseColor("#6B6B80"))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1; isSingleLine = true
            background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
            minHeight = dp(48f); setPadding(dp(14f), 0, dp(14f), 0)
            addTextChangedListener(watcher { query = it; renderList() })
        }
        content.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(this).apply { isFillViewport = false }
        val maxW = minOf(resources.displayMetrics.widthPixels, dp(MAX_COLUMN_DP.toFloat()))
        scroll.addView(content, FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // The snackbar-style strip under the list: what was deleted and a one-tap Undo.
        undoStrip = LinearLayout(this).apply {
            tag = TAG_UNDO_STRIP; orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(CARD2); setStroke(dp(1f), BORDER) }
            setPadding(dp(16f), dp(2f), dp(6f), dp(2f))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        undoText = TextView(this).apply { textSize = 14f; setTextColor(FG); maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        undoStrip.addView(undoText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        undoStrip.addView(textButton(getString(R.string.s_undo), getString(R.string.s_undo_delete)) { undo() }.apply { tag = TAG_UNDO })
        root.addView(undoStrip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12f), dp(4f), dp(12f), dp(10f))
        })

        setContentView(root)
        // opening the screen must not pop the keyboard onto the search box
        root.isFocusableInTouchMode = true
        root.requestFocus()
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        renderList()
    }

    override fun onResume() {
        super.onResume()
        renderList()
    }

    override fun onDestroy() {
        handler.removeCallbacks(hideUndo)
        super.onDestroy()
    }

    // ───────────────────────────── data ─────────────────────────────

    private fun rules(): Map<String, String> = UserCorrections.load(prefs)

    /** Pairs analytics identified, all time; nothing when word-level analytics is off (then they were never recorded or are paused). */
    private fun identified(): List<MistakeStat> =
        if (!AnalyticsSettings.wordLevel(this)) emptyList()
        else runCatching { AnalyticsReport.allMistakeStats(AnalyticsStore.forContext(this)) }.getOrDefault(emptyList())

    // ───────────────────────────── list ─────────────────────────────

    private fun renderList() {
        list.removeAllViews()
        val rules = rules()
        val never = UserCorrections.neverWords(prefs)
        val all = CorrectionRows.build(rules, identified(), never)
        val shown = if (query.isBlank()) all else CorrectionRows.build(rules, identified(), never, query)
        val searchable = all.size > SEARCH_MIN
        searchBox.visibility = if (searchable) View.VISIBLE else View.GONE

        if (editing == ADDING) list.addView(editCard(null, null))
        if (all.isEmpty() && editing != ADDING) {
            list.addView(TextView(this).apply {
                tag = TAG_EMPTY; text = getString(R.string.uc_empty); textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
                minHeight = dp(96f)
            })
            list.addView(bigButton(getString(R.string.uc_add), getString(R.string.uc_add_cd)) { startEditing(ADDING) }.apply { tag = TAG_ADD + "-empty" })
            return
        }
        if (shown.isEmpty()) {
            list.addView(TextView(this).apply { text = getString(R.string.uc_no_match); textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER; minHeight = dp(72f) })
            return
        }
        for (r in shown) list.addView(if (editing == r.typo) editCard(r, r.fix) else rowView(r))
    }

    private fun rowView(r: CorrectionRow): View {
        val line = LinearLayout(this).apply {
            tag = TAG_ROW + r.typo
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56f)
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
            setPadding(dp(14f), dp(4f), dp(6f), dp(4f))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val main = if (r.fix == null) r.typo else "${r.typo} → ${r.fix}"
        col.addView(TextView(this).apply { text = main; textSize = 16f; setTextColor(FG); setTypeface(null, Typeface.BOLD); maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        val sub = subLine(r)
        if (sub.isNotEmpty()) col.addView(TextView(this).apply { text = sub; textSize = 12.5f; setTextColor(SUB); fontFeatureSettings = "tnum"; maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
        line.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(6f) })
        line.contentDescription = (if (r.fix == null) "${r.typo}, ${getString(R.string.uc_left_alone)}" else getString(R.string.uc_row_cd, r.typo, r.fix)) +
            (if (sub.isNotEmpty() && r.fix != null) ", $sub" else "")
        if (r.kind == CorrectionRow.Kind.LEFT_ALONE) {
            line.addView(pill(getString(R.string.uc_allow), getString(R.string.uc_allow_cd, r.typo)) { allow(r) }.apply { tag = TAG_DELETE + r.typo })
        } else {
            line.addView(pill(getString(R.string.s_edit), getString(R.string.uc_edit_cd, r.typo)) { startEditing(r.typo) }.apply { tag = TAG_EDIT + r.typo },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6f) })
            line.addView(pill(getString(R.string.s_delete), getString(R.string.uc_delete_cd, r.typo), danger = true) { delete(r) }.apply { tag = TAG_DELETE + r.typo })
        }
        return line.also { it.layoutParams = rowLp() }
    }

    /** "Clackpad's fix" / "Your fix", then how often it fired and how often it was kept, when analytics has that. */
    private fun subLine(r: CorrectionRow): String {
        val parts = ArrayList<String>()
        when (r.kind) {
            CorrectionRow.Kind.CLACKPAD -> parts += getString(R.string.uc_clackpad_fix)
            CorrectionRow.Kind.MINE, CorrectionRow.Kind.EDITED -> parts += getString(R.string.uc_your_fix)
            CorrectionRow.Kind.LEFT_ALONE -> parts += getString(R.string.uc_left_alone)
        }
        if (r.applied > 0) {
            val k = r.keptPercent
            parts += if (k != null) getString(R.string.uc_applied_kept, r.applied.toInt(), k) else getString(R.string.uc_applied, r.applied.toInt())
        }
        return parts.joinToString(" · ")
    }

    // ───────────────────────────── edit / add ─────────────────────────────

    private fun startEditing(which: String) {
        dismissUndo()
        editing = which
        renderList()
        // the new card's first empty field gets the caret
        (list.findViewWithTag<EditText>(if (which == ADDING) TAG_TYPO_FIELD else TAG_FIX_FIELD))?.requestFocus()
    }

    private fun stopEditing() { editing = null; renderList() }

    /** The inline editor: [row] null = adding (typo and fix), else only the fix of [row] changes. */
    private fun editCard(row: CorrectionRow?, fix: String?): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), ACCENT) }
            setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
            layoutParams = rowLp()
        }
        val typoField = field(TAG_TYPO_FIELD, getString(R.string.uc_typo_hint), row?.typo ?: "").apply { if (row != null) { isEnabled = false } }
        val fixField = field(TAG_FIX_FIELD, getString(R.string.uc_fix_hint), fix ?: "")
        if (row == null) card.addView(typoField, fieldLp())
        else card.addView(TextView(this).apply { text = row.typo; textSize = 16f; setTextColor(SUB); setTypeface(null, Typeface.BOLD); minHeight = dp(32f); gravity = Gravity.CENTER_VERTICAL; contentDescription = row.typo })
        card.addView(fixField, fieldLp())
        val error = TextView(this).apply { tag = TAG_ERROR; textSize = 12.5f; setTextColor(DANGER); visibility = View.GONE; setPadding(0, dp(2f), 0, dp(2f)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        card.addView(error)
        fun save() {
            val typo = row?.typo ?: typoField.text.toString()
            val (next, problem) = UserCorrections.with(rules(), typo, fixField.text.toString())
            if (next == null) {
                error.text = getString(when (problem) {
                    UserCorrections.Problem.BAD_TYPO -> R.string.uc_err_typo
                    UserCorrections.Problem.BAD_FIX -> R.string.uc_err_fix
                    UserCorrections.Problem.SAME -> R.string.uc_err_same
                    else -> R.string.uc_err_full
                })
                error.visibility = View.VISIBLE
                return
            }
            val t = UserCorrections.clean(typo)!!
            UserCorrections.save(prefs, next)
            // A rule for a word on the Never Correct list could never fire (the list wins): writing one means the user wants it.
            UserCorrections.removeNever(prefs, t)
            editing = null
            renderList()
        }
        fixField.setOnEditorActionListener { _, _, _ -> save(); true }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END }
        buttons.addView(pill(getString(R.string.s_cancel), getString(R.string.s_cancel)) { stopEditing() }.apply { tag = TAG_CANCEL },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8f) })
        buttons.addView(pill(getString(R.string.uc_save), getString(R.string.uc_save), primary = true) { save() }.apply { tag = TAG_SAVE })
        card.addView(buttons, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4f) })
        return card
    }

    private fun field(tag: String, hint: String, text: String) = EditText(this).apply {
        this.tag = tag; this.hint = hint; contentDescription = hint; setText(text)
        textSize = 16f; setTextColor(FG); setHintTextColor(Color.parseColor("#6B6B80"))
        // visible-password: the keyboard leaves what is typed here exactly as typed (no autocorrect of the typo being entered)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        isSingleLine = true; maxLines = 1
        typeface = Typeface.DEFAULT   // the visible-password variation above would switch it to monospace
        filters = arrayOf(android.text.InputFilter.LengthFilter(UserCorrections.MAX_LEN))
        background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(CARD2); setStroke(dp(1f), BORDER) }
        minHeight = dp(48f); setPadding(dp(12f), 0, dp(12f), 0)
        setSelection(text.length)
    }

    private fun fieldLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) }

    // ───────────────────────────── delete / undo ─────────────────────────────

    /**
     * Delete = stop correcting that word. The user's own rule just goes; a rule over (or alone with) a fix Clackpad
     * identified also puts the typo on the Never Correct list, otherwise the built-in map would simply fire again.
     */
    private fun delete(r: CorrectionRow) {
        val before = rules()
        val hadRule = r.typo in before
        // (a pair of the user's own that shadows a built-in typo-map entry needs the same, or the built-in fix would just fire again)
        val neverToo = r.kind != CorrectionRow.Kind.MINE || Autocorrect.TYPO.containsKey(r.typo)
        val addedNever = neverToo && UserCorrections.addNever(prefs, r.typo)
        if (hadRule) UserCorrections.save(prefs, UserCorrections.without(before, r.typo))
        showUndo(getString(R.string.uc_deleted, r.typo)) {
            if (hadRule) UserCorrections.save(prefs, UserCorrections.with(rules(), r.typo, before[r.typo]).first ?: rules())
            if (addedNever) UserCorrections.removeNever(prefs, r.typo)
        }
        editing = null
        renderList()
    }

    /** Takes a word off the Never Correct list (autocorrect may touch it again). */
    private fun allow(r: CorrectionRow) {
        UserCorrections.removeNever(prefs, r.typo)
        showUndo(getString(R.string.uc_allowed, r.typo)) { UserCorrections.addNever(prefs, r.typo) }
        renderList()
    }

    private fun showUndo(message: String, undo: () -> Unit) {
        pendingUndo = undo
        undoText.text = message
        undoStrip.visibility = View.VISIBLE
        handler.removeCallbacks(hideUndo)
        handler.postDelayed(hideUndo, UNDO_MS)
    }

    private fun undo() {
        val u = pendingUndo ?: return
        dismissUndo()
        u()
        renderList()
    }

    private fun dismissUndo() {
        handler.removeCallbacks(hideUndo)
        undoStrip.visibility = View.GONE
        pendingUndo = null
    }

    // ───────────────────────────── bits ─────────────────────────────

    private fun rowLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) }

    private fun watcher(onText: (String) -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
        override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { onText(s?.toString() ?: "") }
    }

    /** The small card-style button: a rounded chip, 48 dp tall, accent fill when [primary]. */
    private fun pill(label: String, desc: String, primary: Boolean = false, danger: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
        setTextColor(if (primary) Color.WHITE else if (danger) DANGER else ACCENT)
        background = GradientDrawable().apply {
            cornerRadius = dp(12f).toFloat(); setColor(if (primary) ACCENT else CARD2)
            if (!primary) setStroke(dp(1f), BORDER)
        }
        minHeight = dp(48f); minWidth = dp(64f); setPadding(dp(14f), 0, dp(14f), 0)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
    }

    private fun bigButton(label: String, desc: String, onClick: () -> Unit) = pill(label, desc, primary = true, onClick = onClick).apply {
        textSize = 15f
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52f))
    }

    private fun textButton(label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        minHeight = dp(48f); minWidth = dp(64f); setPadding(dp(12f), 0, dp(12f), 0)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
    }
}
