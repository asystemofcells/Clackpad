package xyz.mdhv.clackpad

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.hypot
import org.json.JSONArray

/**
 * Native Dictionary & Thesaurus screen — a search field over the WordNet shards
 * ([Dict]), plus the Wordbook (a persistent history of successful lookups). Built
 * with plain views (no WebView) so it stands on its own from a second launcher
 * icon, not just from inside the keyboard. Follows the same programmatic-view,
 * dark-palette idioms as SettingsActivity (no XML layouts here either).
 */
class DictionaryActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))

    // item2-c: a shade warmer/lighter than Config's identical boxes, so the
    // two screens' cards read as different surfaces even at a glance.
    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#14131E")
    private val SEG    = Color.parseColor("#15131D")
    private val SEGSEL = Color.parseColor("#241F37")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val RED    = Color.parseColor("#E5484D")
    private val BORDER = Color.parseColor("#2A2740")
    private val SERIF  = Typeface.create(Typeface.SERIF, Typeface.NORMAL)

    private val TRAIL_MAX = 20
    private val SENSES_SHOWN = 3
    private val MAX_CHIPS = 6

    private lateinit var searchBox: EditText
    private lateinit var resultsHolder: LinearLayout
    private lateinit var reviewCountBadge: TextView
    private lateinit var sourceFooter: TextView
    private var density = 1f

    // item1-c: a screen-level backdrop, not merely an empty-state one --
    // assigned EXACTLY ONCE in onCreate. onPause/onResume stop and restart
    // it without hunting the view tree; the various renderX() methods only
    // ever adjust its mode/alpha, never null it out or recreate it.
    private var wordDriftView: WordDriftView? = null

    // item11: whichever view is currently standing in for the "real content"
    // band the ambient field must not be seeded/drawn under -- set whenever
    // that band changes (a fresh renderX() call, or the ScrollView moving
    // under it) and read back by assignAvoidRect(). Null outside the landing
    // state, which also clears wordDriftView.avoidRect.
    private var landingContentView: View? = null

    // item12: true only once configureDriftView() has actually pointed the
    // ambient field at the user's own Wordbook rather than WORD_POOL -- the
    // single source of truth renderHistory() reads to caption the field
    // honestly instead of claiming a personalization that isn't happening.
    private var driftIsPersonalized = false

    private val main = Handler(Looper.getMainLooper())
    private var searchEpoch = 0
    private var suppressWatcher = false
    private var pendingQuery: String? = null
    private val debounceRunnable = Runnable { pendingQuery?.let { onQueryChanged(it) } }

    // The word currently on screen (a resolved headword once a lookup succeeds,
    // otherwise the raw not-found query) — the anchor point trail pushes are
    // measured from. Null while the history list is showing.
    private var currentDisplayed: String? = null
    // Back-stack of previously displayed words, capped at TRAIL_MAX, walked by
    // the system Back button. Only pushed to on an explicit NAVIGATION (tapping
    // a synonym or a Wordbook entry) — plain typing in the search field just
    // replaces what's on screen, same as any search box.
    private val trail = ArrayDeque<String>()

    // item2-x1: the platform predictive-back callback (API 33+); registered
    // in onCreate, unregistered in onDestroy. The deprecated onBackPressed
    // override below stays for API <33.
    private var backInvokedCallback: android.window.OnBackInvokedCallback? = null

    // item2-d: cached so a Wordbook edit elsewhere doesn't blank-and-refill
    // the card on every renderHistory() call.
    private var wotd: DictEntry? = null
    private var wotdLoading = false

    // item2-f: built lazily on first tap; released in onDestroy, not onPause
    // (see that method's own note).
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        val d = density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((10*d).toInt(), (10*d).toInt(), (18*d).toInt(), (2*d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            contentDescription = getString(R.string.s_back); isClickable = true
            setOnClickListener { handleBack() }
        }, LinearLayout.LayoutParams((44*d).toInt(), (44*d).toInt()))
        // One line: the title only. The corpus attribution (a licence requirement) lives in the footer.
        header.addView(TextView(this).apply {
            text = getString(R.string.s_dictionary); textSize = 17f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.02f
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            // A longer translated title ("Wörterbuch") shrinks to fit beside the pill rather than clipping.
            setAutoSizeTextTypeUniformWithConfiguration(11, 17, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(placePill(d))
        header.addView(reviewEntryPoint(d))
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18*d).toInt(), (8*d).toInt(), (18*d).toInt(), (18*d).toInt())
        }
        body.addView(searchField(d))
        resultsHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(resultsHolder)
        sourceFooter = TextView(this).apply {
            textSize = 11f; setTextColor(SUB); typeface = SERIF; gravity = Gravity.CENTER
            setPadding(0, (18*d).toInt(), 0, 0)
        }
        body.addView(sourceFooter)
        paintSourceFooter()

        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // item1-c: the ambient word field is a backdrop for the whole
        // scrolling body, not merely the empty-Wordbook band -- root's own
        // black (set above) still paints behind it, so no background is set
        // on this wrapper. Scoped to below the header so it never renders
        // behind the fixed title bar.
        val driftView = WordDriftView(this).apply { visibility = View.GONE }
        wordDriftView = driftView
        // item13: DriftGestureStage (not a plain FrameLayout) so a fast,
        // deliberate swipe on this surface can adjust driftView's speed
        // without stealing `scroll`'s own drag-to-scroll gesture -- see that
        // class's kdoc. Z-order is UNCHANGED from before (driftView added
        // first/background, scroll second/foreground): this only affects
        // touch interception, never paint order.
        val stage = DriftGestureStage(this, driftView)
        stage.addView(driftView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        configureDriftView()
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // item11: the empty-state band (or whatever real content stands in
        // for it) can move under the field as the ScrollView is dragged --
        // keep wordDriftView.avoidRect current rather than only computing it
        // once at render time.
        scroll.viewTreeObserver.addOnScrollChangedListener {
            landingContentView?.let { assignAvoidRect(it) }
        }

        // targetSdk 35 draws edge-to-edge by default; pad for the nav bar / gesture
        // inset so the last history row (or the search field, in landscape) never
        // sits flush under the system bar — same fix SettingsActivity applies.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bars.bottom)
            insets
        }

        setContentView(root)

        // item2-x1: predictive-back is the default at this app's targetSdk;
        // onBackPressed() is never called on API 33+ without registering
        // the platform callback (mirrors SettingsActivity's own fix).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = android.window.OnBackInvokedCallback { handleBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback!!
            )
        }

        // item2-x3: restore across a rotation before falling back to the
        // launch Intent's "word" extra (which survives rotation on its own,
        // since the Intent is retained -- but a mid-trail position isn't).
        val restoredCur = savedInstanceState?.getString("cur")
        if (savedInstanceState != null) {
            trail.clear()
            savedInstanceState.getStringArray("trail")?.forEach { trail.addLast(it) }
        }
        when {
            savedInstanceState != null && !restoredCur.isNullOrBlank() -> {
                setSearchText(restoredCur)
                navigateTo(restoredCur, pushTrailEntry = false)
            }
            savedInstanceState != null -> renderHistory()
            else -> {
                val prefill = intent?.getStringExtra("word")
                if (!prefill.isNullOrBlank()) {
                    setSearchText(prefill)
                    navigateTo(prefill, pushTrailEntry = false)
                } else {
                    renderHistory()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("cur", currentDisplayed)
        outState.putStringArray("trail", trail.toTypedArray())
    }

    // Due count changes underneath this screen whenever Review is visited (or
    // a fresh lookup lands a new word in the Wordbook at box 1 / due now), so
    // the badge is recomputed on every return here rather than cached.
    override fun onResume() {
        super.onResume()
        refreshReviewBadge()
        wordDriftView?.takeIf { it.visibility == View.VISIBLE && landingContentView != null }?.resume()
    }

    // Belt-and-braces alongside WordDriftView's own window-visibility hook:
    // stops the drift loop the moment this screen isn't the foreground, so a
    // resident-app screen left open behind another Activity never keeps
    // ticking (and burning battery) unattended.
    override fun onPause() {
        super.onPause()
        wordDriftView?.pause()
        tts?.stop()
    }

    override fun onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback?.let { runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) } }
        }
        tts?.stop(); tts?.shutdown(); tts = null; ttsReady = false
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() = handleBack()

    /** Walk the thesaurus trail backwards one step; when it's empty this screen
     *  has nothing left of its own to undo, so behave like an ordinary back tap. */
    @Suppress("DEPRECATION")
    private fun handleBack() {
        if (trail.isNotEmpty()) {
            val prev = trail.removeLast()
            setSearchText(prev)
            currentDisplayed = prev
            performLookup(prev)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // item2-x1: re-entering super.onBackPressed() from inside a
            // registered OnBackInvokedCallback is the one thing the
            // predictive-back migration guide forbids.
            finishAfterTransition()
        } else {
            super.onBackPressed()
        }
    }

    // ── Config | Dictionary pill (item2-a) ──────────────────────────────────
    /** Two-segment pill mirrored (not shared -- see the note at the bottom of
     *  this file) in SettingsActivity.showHome(). "Word" is selected and
     *  inert here; "Config" hands off to Settings with SINGLE_TOP so an
     *  already-running Settings instance (with its scroll position and live
     *  preview WebView intact) is resumed rather than recreated. */
    private fun placePill(d: Float): View {
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG); setStroke((1*d).toInt(), BORDER) }
            setPadding((2*d).toInt(), (2*d).toInt(), (2*d).toInt(), (2*d).toInt())
        }
        fun seg(label: String, selected: Boolean, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label; textSize = 12.5f
            setPadding((11*d).toInt(), (5*d).toInt(), (11*d).toInt(), (5*d).toInt())
            isClickable = true
            if (selected) {
                background = GradientDrawable().apply { cornerRadius = 13*d; setColor(SEGSEL) }
                setTextColor(FG); setTypeface(null, Typeface.BOLD)
            } else {
                background = null; setTextColor(Color.parseColor("#8E8E9A"))
            }
            setOnClickListener { onClick() }
        }
        track.addView(seg(getString(R.string.s_config), selected = false) {
            startActivity(Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        })
        track.addView(seg(getString(R.string.s_word), selected = true) {})
        track.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = (10*d).toInt() }
        return track
    }

    // ── search field ─────────────────────────────────────────────────────────
    private fun searchField(d: Float): View {
        val icon = iconView("ic_search", 18, SUB, d).apply {
            layoutParams = LinearLayout.LayoutParams((18*d).toInt(), (18*d).toInt()).apply { rightMargin = (10*d).toInt() }
        }
        searchBox = EditText(this).apply {
            // item2-x3: a fixed id so the platform's automatic view-state
            // save/restore (selection, IME state) survives a rotation.
            id = R.id.dict_search
            hint = getString(R.string.s_look_up_a_word); setHintTextColor(SUB); setTextColor(FG); textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            maxLines = 1; background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(0, (10*d).toInt(), 0, (10*d).toInt())
            setOnEditorActionListener { _, actionId, ev ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH || ev?.keyCode == KeyEvent.KEYCODE_ENTER) {
                    main.removeCallbacks(debounceRunnable)
                    onQueryChanged(text.toString())
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    if (suppressWatcher) return
                    pendingQuery = s?.toString() ?: ""
                    main.removeCallbacks(debounceRunnable)
                    main.postDelayed(debounceRunnable, 250)
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(icon)
            addView(searchBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(languagePicker(d), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = (8*d).toInt() })
        }
        val underline = View(this).apply { setBackgroundColor(BORDER) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (10*d).toInt())
            addView(row)
            addView(underline, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (1*d).toInt().coerceAtLeast(1))
                .apply { topMargin = (2*d).toInt() })
        }
    }

    // ── Review entry point ──────────────────────────────────────────────────
    /** A small pill in the header, always visible regardless of search/history
     *  state, so Review is never more than one tap away from the Dictionary —
     *  the count badge is what tells the user there's anything to do there. */
    private fun reviewEntryPoint(d: Float): View {
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG) }
            setPadding((12*d).toInt(), (7*d).toInt(), (10*d).toInt(), (7*d).toInt())
            isClickable = true
            setOnClickListener { startActivity(Intent(this@DictionaryActivity, ReviewActivity::class.java)) }
        }
        pill.addView(TextView(this).apply {
            text = getString(R.string.s_review); textSize = 13.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
        })
        reviewCountBadge = TextView(this).apply {
            textSize = 11f; setTextColor(BG); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(ACCENT) }
            setPadding((5*d).toInt(), 0, (5*d).toInt(), 0)
            minWidth = (18*d).toInt()
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (18*d).toInt())
                .apply { leftMargin = (7*d).toInt() }
        }
        pill.addView(reviewCountBadge)
        return pill
    }

    /** Hidden at zero due — an empty badge would just be visual noise on a
     *  screen the user opens for reasons that have nothing to do with Review. */
    private fun refreshReviewBadge() {
        val n = Wordbook.dueCount(applicationContext)
        reviewCountBadge.text = if (n > 99) "99+" else n.toString()
        reviewCountBadge.visibility = if (n > 0) View.VISIBLE else View.GONE
    }

    private fun setSearchText(word: String) {
        suppressWatcher = true
        searchBox.setText(word)
        searchBox.setSelection(searchBox.text?.length ?: 0)
        suppressWatcher = false
    }

    // ── navigation ───────────────────────────────────────────────────────────
    /** Plain typing: replaces whatever's on screen, no trail entry. */
    private fun onQueryChanged(raw: String) {
        val q = raw.trim()
        if (q.isEmpty()) {
            searchEpoch++          // cancel any in-flight lookup for the old query
            currentDisplayed = null
            renderHistory()
            return
        }
        currentDisplayed = q
        performLookup(q)
    }

    /** An explicit navigation (tapping a synonym or a Wordbook entry): pushes
     *  whatever was on screen onto the trail first, so Back can return to it.
     *
     *  [lang] (BUG B fix) is non-null only when the caller knows the word
     *  must resolve in a SPECIFIC language -- a Wordbook history tap, which
     *  carries the language the word was actually found in. When it differs
     *  from whatever's currently active, the language picker is switched
     *  BEFORE [performLookup] runs, so the lookup itself (and the Map-button
     *  gating, TTS, readings/strokes -- everything downstream that reads
     *  [dictLang]) all see the right language. Every other call site (a
     *  tapped synonym chip, the word-of-the-day card, trail Back) passes
     *  null and keeps today's behaviour of looking the word up in whatever
     *  language is already selected. */
    private fun navigateTo(word: String, pushTrailEntry: Boolean, lang: String? = null) {
        if (pushTrailEntry) {
            currentDisplayed?.takeIf { it.isNotBlank() && it != word }?.let {
                trail.addLast(it)
                while (trail.size > TRAIL_MAX) trail.removeFirst()
            }
        }
        if (lang != null && lang != dictLang()) switchDictLang(lang)
        setSearchText(word)
        currentDisplayed = word
        performLookup(word)
    }

    private fun performLookup(query: String) {
        val epoch = ++searchEpoch
        renderLoading()
        val ctx = applicationContext
        Thread {
            val lang = dictLang()
            val entry = MultiLangDict.lookup(ctx, query, lang)
            main.post {
                if (epoch != searchEpoch) return@post   // superseded by a newer query
                if (entry != null) {
                    currentDisplayed = entry.word
                    // BUG B fix: remember the language this word actually
                    // resolved in, not whatever the picker defaults to.
                    if (DefineLookup.worthRecording(ctx, entry.word, lang)) {
                        Wordbook.recordLookup(ctx, entry.word, lang)
                        // Analytics & Trends: the Dictionary screen is the user's own app, outside any field, so only the master
                        // switch applies (the collector merges the same term within 30 s: typing a word is one lookup).
                        runCatching { AnalyticsCollector.get(ctx).lookup(entry.word, "dict-app", fromApp = true) }
                    }
                    refreshReviewBadge()
                    ClackpadWidgetProvider.refreshAllAsync(ctx)
                    renderEntry(entry, query)
                    appendReadingAndStrokes(ctx, entry.word, lang)
                } else {
                    renderNotFound(query)
                }
            }
        }.start()
    }

    // ── Wordbook (lookup history) ────────────────────────────────────────────
    // Storage itself lives in Wordbook.kt (shared with ReviewActivity and the
    // widget) — this screen only renders the history list and the "clear all"
    // confirmation.
    private fun confirmClearWordbook() {
        android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.s_clear_wordbook))
            .setMessage(getString(R.string.s_removes_every_saved_lookup_this_ca))
            .setPositiveButton(getString(R.string.s_clear_all)) { _, _ ->
                Wordbook.clear(this); refreshReviewBadge(); ClackpadWidgetProvider.refreshAllAsync(this); renderHistory()
            }
            .setNegativeButton(getString(R.string.s_cancel), null)
            .show()
    }

    // ── rendering ────────────────────────────────────────────────────────────
    // item1-c: wordDriftView is assigned exactly once (in onCreate) and lives
    // for the Activity's whole lifetime -- these renderX() methods only ever
    // adjust its dim state via updateDriftDim(), never null it out.
    private fun renderLoading() {
        resultsHolder.removeAllViews()
        resultsHolder.addView(TextView(this).apply {
            text = getString(R.string.s_looking_up); textSize = 14f; setTextColor(SUB)
            setPadding(0, (20*d()).toInt(), 0, 0)
        })
        updateDriftDim(landing = false)
    }

    private fun renderNotFound(query: String) {
        resultsHolder.removeAllViews()
        val d = density
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (24*d).toInt(), 0, (10*d).toInt())
        }
        val imgId = resources.getIdentifier("empty_search_cat", "drawable", packageName)
        if (imgId != 0) wrap.addView(ImageView(this).apply {
            setImageResource(imgId); scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams((170*d).toInt(), (170*d).toInt()).apply { bottomMargin = (14*d).toInt() }
        })
        wrap.addView(TextView(this).apply {
            text = getString(R.string.dict_no_entry, query); textSize = 15f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        })
        resultsHolder.addView(wrap)
        updateDriftDim(landing = false)
    }

    private fun renderEntry(entry: DictEntry, typedQuery: String) {
        resultsHolder.removeAllViews()
        val d = density
        resultsHolder.addView(headwordHeader(entry, typedQuery, d))
        addSenseList(entry.senses, d)
        if (entry.senses.isEmpty()) resultsHolder.addView(TextView(this).apply {
            text = getString(R.string.s_no_definitions_on_file_for_this_en); textSize = 13f; setTextColor(SUB)
        })
        updateDriftDim(landing = false)
    }

    private fun headwordHeader(entry: DictEntry, typedQuery: String, d: Float): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, (12*d).toInt()) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val differs = entry.word != typedQuery.lowercase()
        row.addView(TextView(this).apply {
            // The word as typed/tapped leads; the resolved headword (when it
            // differs — an inflection peeled or an alias followed) trails it,
            // e.g. "wrangled · wrangle" — same order as the keyboard's own sheet.
            // item2-c: serif, larger -- definitional prose reads as a
            // dictionary, not a settings list.
            text = typedQuery; textSize = 32f; setTextColor(FG)
            typeface = SERIF; setTypeface(SERIF, Typeface.BOLD)
            isClickable = true; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            setOnLongClickListener { copyToClipboard(typedQuery); true }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // BUG A fix: GraphActivity only understands the English WordNet
        // corpus (assets/defs/<a-z>.txt) -- it takes no language parameter
        // at all, so handing it a non-English word just fails to resolve.
        // Gated the same way the thesaurus chips are elsewhere (see
        // MultiLangDict.hasThesaurus call sites in NativeDefineSheet.kt /
        // ToolsTabDefine.kt): the button simply doesn't appear for a
        // non-English result rather than opening a broken graph.
        if (dictLang() == MultiLangDict.ENGLISH) row.addView(headAction(getString(R.string.s_map), getString(R.string.dict_open_word_map), d, bold = true) { openGraph(entry.word) })
        // item2-f: pronounce. Hidden if TTS has no data for the current
        // dictionary language rather than mispronouncing it in English.
        val speakBtn = headAction("🔈", getString(R.string.s_pronounce), d) { speak(entry.word) }.apply { visibility = View.GONE }
        row.addView(speakBtn)
        ensureTts(entry.word) { available -> speakBtn.visibility = if (available) View.VISIBLE else View.GONE }
        row.addView(headAction("⧉", getString(R.string.dict_copy_word), d) { copyToClipboard(entry.word) })
        // item2-g: share -- a plain glyph next to copy; nothing on this screen advertises long-press.
        row.addView(headAction("↗", getString(R.string.s_share), d) { shareEntry(entry) })
        col.addView(row)
        if (differs) col.addView(TextView(this).apply {
            text = "· ${entry.word}"; textSize = 15f; setTextColor(SUB)
            setPadding(0, (2*d).toInt(), 0, 0); isClickable = true
            setOnLongClickListener { copyToClipboard(entry.word); true }
        })
        return col
    }

    /** One 44dp-high tap target for the headword row: a glyph or word, accent coloured, with a spoken label. */
    private fun headAction(label: String, desc: String, d: Float, bold: Boolean = false, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label; textSize = if (bold) 14.5f else 18f; setTextColor(ACCENT); gravity = Gravity.CENTER
            if (bold) setTypeface(null, Typeface.BOLD)
            minWidth = (44*d).toInt(); minHeight = (44*d).toInt()
            if (bold) setPadding((6*d).toInt(), 0, (6*d).toInt(), 0)
            contentDescription = desc; isClickable = true
            setOnClickListener { onClick() }
        }

    /** The senses as a plain list: one POS header per run of the same part of speech, then one compact row per
     *  sense. The first [SENSES_SHOWN] rows are visible; the rest sit behind a single "N more senses" row. */
    private fun addSenseList(senses: List<DictSense>, d: Float) {
        val groups = senses.groupBy { it.pos }
        var shown = 0
        val hidden = ArrayList<View>()
        var moreRow: View? = null
        fun more(): View = TextView(this).apply {
            val n = senses.size - SENSES_SHOWN
            text = resources.getQuantityString(R.plurals.dict_more_senses, n, n)
            textSize = 13.5f; setTextColor(ACCENT); gravity = Gravity.CENTER_VERTICAL
            minHeight = (44*d).toInt(); isClickable = true
            setOnClickListener { visibility = View.GONE; hidden.forEach { it.visibility = View.VISIBLE } }
        }
        for ((pos, group) in groups) {
            val header = TextView(this).apply {
                text = posLabel(pos).uppercase(); textSize = 11f; setTextColor(ACCENT)
                setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
                setPadding(0, (14*d).toInt(), 0, (2*d).toInt())
            }
            var headerAdded = false
            for (sn in group) {
                val extra = shown >= SENSES_SHOWN
                if (extra && moreRow == null) { moreRow = more(); resultsHolder.addView(moreRow) }
                if (!headerAdded) {
                    resultsHolder.addView(header); headerAdded = true
                    if (extra) { header.visibility = View.GONE; hidden.add(header) }
                }
                val row = senseRow(sn, d)
                if (extra) { row.visibility = View.GONE; hidden.add(row) }
                resultsHolder.addView(row)
                shown++
            }
        }
    }

    /** A sense: the gloss (two lines, tap to expand and show its example in muted italic) over at most one
     *  horizontally scrolling row of chips. Synonyms navigate on tap; opposites are reference-only. */
    private fun senseRow(sn: DictSense, d: Float): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8*d).toInt(), 0, (8*d).toInt())
        }
        val full = DictEntryRenderer.styledGloss(sn.gloss, sn.examples)
        val bare = DictEntryRenderer.bareGloss(sn.gloss)
        val gloss = TextView(this).apply {
            text = bare; textSize = 16f; setTextColor(FG); typeface = SERIF
            setLineSpacing(0f, 1.2f); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            minHeight = (32*d).toInt(); gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            var open = false
            setOnClickListener {
                open = !open
                text = if (open) full else bare
                maxLines = if (open) Int.MAX_VALUE else 2
            }
            setOnLongClickListener { copyToClipboard(sn.gloss); true }
        }
        box.addView(gloss)
        val chips = sn.syn.map { it to true } + sn.ant.map { it to false } +
            (if (sn.syn.size < 3) sn.related.map { it to true } else emptyList())
        val distinct = chips.distinctBy { it.first }.take(MAX_CHIPS)
        if (distinct.isNotEmpty()) box.addView(chipRow(distinct, d))
        return box
    }

    private fun posLabel(pos: String): String = when (pos) {
        "n" -> getString(R.string.dict_pos_noun); "v" -> getString(R.string.dict_pos_verb)
        "adj" -> getString(R.string.dict_pos_adjective); "adv" -> getString(R.string.dict_pos_adverb); else -> pos
    }

    /** ONE single-line, horizontally scrolling row of word chips (synonyms, then opposites, then related). */
    private fun chipRow(words: List<Pair<String, Boolean>>, d: Float): View {
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (4*d).toInt() }
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        words.forEach { (w, tappable) -> row.addView(wordChip(w, tappable, d)) }
        scroller.addView(row)
        return scroller
    }

    private fun wordChip(word: String, tappable: Boolean, d: Float): View =
        TextView(this).apply {
            text = word; textSize = 13.5f; setTextColor(if (tappable) ACCENT else SUB)
            background = GradientDrawable().apply { cornerRadius = 16*d; setColor(SEG) }
            setPadding((12*d).toInt(), (6*d).toInt(), (12*d).toInt(), (6*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { rightMargin = (8*d).toInt() }
            isClickable = true
            if (tappable) setOnClickListener { navigateTo(word, pushTrailEntry = true) }
            setOnLongClickListener { copyToClipboard(word); true }
        }

    // ── Wordbook list ────────────────────────────────────────────────────────
    private fun renderHistory() {
        resultsHolder.removeAllViews()
        val d = density
        val arr = Wordbook.rows(this)
        wordOfDayCard(d)?.let { resultsHolder.addView(it) }
        resultsHolder.addView(statsStrip(d))
        // R5-6: WORDBOOK is a plain label now, not a card. item11 boxed this
        // row (and every row below it) purely to stop the ambient word field
        // bleeding through the gaps around them; the user's own report on
        // the reference app (feedback5/v1_sheet.png -- no boxes anywhere,
        // words drift straight behind the content) asks for exactly that
        // bleed-through, so every one of those boxes comes off this screen,
        // not just this one.
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4*d).toInt(), 0, (8*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (6*d).toInt() }
        }
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.s_wordbook); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (arr.length() > 0) headerRow.addView(TextView(this).apply {
            text = getString(R.string.s_clear_all); textSize = 13f; setTextColor(RED); isClickable = true
            setOnClickListener { confirmClearWordbook() }
        })
        resultsHolder.addView(headerRow)

        if (arr.length() == 0) {
            val empty = emptyWordbookState(d)
            resultsHolder.addView(empty)
            updateDriftDim(landing = true, avoidTarget = empty)
            return
        }
        // R5-6: a hairline BETWEEN rows (LinearLayout's own divider, not a
        // bounding box around the list) replaces each row's individual
        // opaque card -- see historyRow(), which no longer paints one.
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setColor(BORDER); setSize(1, (1*d).toInt().coerceAtLeast(1)) }
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val w = o.optString("w")
            if (w.isBlank()) continue
            // BUG B fix: the language this word was actually found in,
            // not whatever the picker is set to right now.
            val lang = o.optString("lang").ifBlank { MultiLangDict.ENGLISH }
            list.addView(historyRow(w, o.optLong("t"), lang, d))
        }
        resultsHolder.addView(list)
        updateDriftDim(landing = false)
    }

    /** item1-c: the invitation copy -- the ambient word field is a
     *  screen-level backdrop (see [configureDriftView]/[updateDriftDim]),
     *  not something this empty state creates or owns. R5-6: this used to be
     *  an illustrated card (a bowl image plus two lines of copy, boxed in
     *  an opaque background) -- the reference app (feedback5/v1_sheet.png)
     *  has no illustration and no boxes anywhere, so per the user's own
     *  report this is now exactly one dim line of text with nothing behind
     *  it, letting the drifting words read straight through the empty
     *  Wordbook state like they do everywhere else on this screen now. */
    private fun emptyWordbookState(d: Float): View = TextView(this).apply {
        text = getString(R.string.s_nothing_looked_up_yet)
        textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        setPadding(0, (28*d).toInt(), 0, (28*d).toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    // ── ambient word-field backdrop (item1-a/b/c/x1) ────────────────────────

    /** Latin-script dictionary languages -- the same set the language picker
     *  already enumerates (item1-x1). Anything outside this set gets the
     *  English word pool and the default (non-monospace) typeface instead
     *  of tofu. */
    private val LATIN_LANGS = setOf(MultiLangDict.ENGLISH, "de", "fr", "it", "es")

    /** (Re)configures [wordDriftView] for the current `dict_landing_fx` pref
     *  and dictionary language. Called once from onCreate and again whenever
     *  the language picker changes, since the word source and typeface both
     *  depend on it (item1-x1). */
    private fun configureDriftView() {
        val view = wordDriftView ?: return
        val fx = KbConfig.dictLandingFx(getSharedPreferences("clackpad", MODE_PRIVATE))
        if (fx == "off") {
            view.visibility = View.GONE
            view.pause()
            driftIsPersonalized = false
            return
        }
        val lang = dictLang()
        val latin = lang in LATIN_LANGS
        view.typeface = if (latin) Typeface.MONOSPACE else Typeface.DEFAULT
        // item1-x3: only THIS screen may source the field from the user's
        // own saved lookups, and only when there's enough of a pool to
        // avoid an awkward one/two-word repeat; never in the keyboard's
        // Define tab (see ToolsTabDefine, which never touches wordSource).
        val wordbookWords = if (latin) {
            val arr = Wordbook.rows(this)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("w") }.filter { it.isNotBlank() }
        } else emptyList()
        // item12: the single source of truth renderHistory()/emptyWordbookState()
        // read to caption the field -- must stay in lockstep with the wordSource
        // assignment right below it, not a second copy of the >=8 threshold.
        driftIsPersonalized = wordbookWords.size >= 8
        view.wordSource = if (driftIsPersonalized) wordbookWords else WordDriftView.WORD_POOL
        when (fx) {
            "drift" -> {
                // Round 23: the reference's field (DriftModel), laid out on its 1637-unit width, words doubled in
                // size on this reading screen. (Set before the mode so a change of mode seeds at these units.)
                view.unitsAcrossWidth = 1637f
                view.sizeScale = 2f
                view.mode = WordDriftView.Mode.DRIFT
            }
            else -> {
                view.unitsAcrossWidth = 0f
                view.unitScale = resources.displayMetrics.density
                view.sizeScale = 1f
                view.mode = WordDriftView.Mode.MATRIX
                view.matrixAccent = if (fx == "matrix_green") WordDriftView.MATRIX_ACCENT_GREEN else Color.parseColor("#8E7BFF")
            }
        }
        view.visibility = View.VISIBLE
        // Round 23: whichever field is chosen rests until a swipe engages it (see DriftGestureStage).
        view.engageOnSwipe = true
        if (landingContentView != null) view.resume() else { view.alpha = 0f; view.pause() }
    }

    /** item1-c: the field dims behind actual content (a result or a
     *  non-empty Wordbook list) and returns to full strength on the
     *  landing state -- driven from the same render entry points that used
     *  to null the view out entirely. A no-op when the field is off.
     *
     *  item11: [avoidTarget] (non-null only for the landing state) is the
     *  view standing in for "real content" that [WordDriftView.avoidRect]
     *  must not be seeded/drawn under -- recorded in [landingContentView] so
     *  a later scroll can keep the rect current, and measured via
     *  [assignAvoidRect] once `avoidTarget` has actually been laid out
     *  (immediately after `addView`, a fresh view's width/height are still
     *  0). Passing null (every non-landing call site) clears the rect. */
    private fun updateDriftDim(landing: Boolean, avoidTarget: View? = null) {
        val view = wordDriftView ?: return
        landingContentView = avoidTarget
        if (avoidTarget == null) view.avoidRect = null
        if (view.visibility != View.VISIBLE) return
        // Round 26: the field lives on the empty landing state only. Under an entry, the Wordbook list, "Looking
        // up" or "No entry" the background is plain: no word is drawn (alpha 0) and the loop is parked.
        view.animate().cancel()
        if (landing) {
            view.animate().alpha(0.55f).setDuration(180L).start()
            view.resume()
        } else {
            view.alpha = 0f
            view.pause()
        }
        avoidTarget?.post { assignAvoidRect(avoidTarget) }
    }

    /** item11: measures [target]'s bounds in [wordDriftView]'s own
     *  coordinate space (both are attached to the same window, so a plain
     *  getLocationInWindow delta is all that's needed -- unlike
     *  ToolsTabDefine's driftView, this one shares its origin with `stage`)
     *  and assigns them to [WordDriftView.avoidRect], so neither DRIFT
     *  (seed-avoidance) nor MATRIX (skip-draw) ever puts a word on top of
     *  [target]. Safe to call before either view is laid out -- a
     *  zero-sized target just yields an empty (harmless) rect, and the
     *  caller re-invokes this on the next layout/scroll anyway. */
    private fun assignAvoidRect(target: View) {
        val view = wordDriftView ?: return
        if (view.visibility != View.VISIBLE || landingContentView !== target) return
        val targetLoc = IntArray(2); target.getLocationInWindow(targetLoc)
        val viewLoc = IntArray(2); view.getLocationInWindow(viewLoc)
        val left = (targetLoc[0] - viewLoc[0]).toFloat()
        val top = (targetLoc[1] - viewLoc[1]).toFloat()
        view.avoidRect = RectF(left, top, left + target.width, top + target.height)
    }

    private fun historyRow(word: String, ts: Long, lang: String, d: Float): View {
        // R5-6: no card -- the hairline BETWEEN rows (the list this is
        // added to in renderHistory has SHOW_DIVIDER_MIDDLE set) separates
        // entries now, not a per-row opaque box.
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (12*d).toInt(), 0, (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            isClickable = true
            // BUG B fix: resolve in the language this entry was actually
            // found in, switching the active picker first if needed --
            // see navigateTo's own kdoc.
            setOnClickListener { navigateTo(word, pushTrailEntry = true, lang = lang) }
            setOnLongClickListener { copyToClipboard(word); true }
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(this).apply { text = word; textSize = 16f; setTextColor(FG) })
        textCol.addView(TextView(this).apply { text = relTime(ts); textSize = 11.5f; setTextColor(SUB) })
        row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "✕"; textSize = 15f; setTextColor(SUB)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            setOnClickListener {
                Wordbook.removeWord(this@DictionaryActivity, word)
                refreshReviewBadge(); ClackpadWidgetProvider.refreshAllAsync(this@DictionaryActivity); renderHistory()
            }
        })
        return row
    }

    private fun relTime(ts: Long): String {
        if (ts <= 0L) return getString(R.string.ago_previously)
        val mins = (System.currentTimeMillis() - ts) / 60000
        return when {
            mins < 1 -> getString(R.string.ago_just_now)
            mins < 60 -> resources.getQuantityString(R.plurals.ago_minutes, mins.toInt(), mins.toInt())
            mins < 1440 -> { val h = (mins / 60).toInt(); resources.getQuantityString(R.plurals.ago_hours, h, h) }
            else -> { val days = (mins / 1440).toInt(); resources.getQuantityString(R.plurals.ago_days, days, days) }
        }
    }

    // ── small shared helpers ─────────────────────────────────────────────────
    private fun d() = density

    /** Opens the 2D word-relationship graph (GraphActivity) centred on [word]. */
    private fun openGraph(word: String) {
        startActivity(Intent(this, GraphActivity::class.java).putExtra("word", word))
    }

    private fun copyToClipboard(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("word", text))
        Toast.makeText(this, getString(R.string.dict_copied, text), Toast.LENGTH_SHORT).show()
    }

    // ── item2-g: share ───────────────────────────────────────────────────────
    private fun shareEntry(entry: DictEntry) = runCatching {
        val body = buildString {
            appendLine(entry.word)
            entry.senses.forEach { s -> appendLine("${posLabel(s.pos)}. ${s.gloss}") }
            appendLine()
            append(MultiLangDict.sourceLine(dictLang()))
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, entry.word)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        startActivity(Intent.createChooser(send, getString(R.string.s_share_word)))
    }.onFailure { Toast.makeText(this, getString(R.string.s_no_app_available_to_share), Toast.LENGTH_SHORT).show() }

    // ── item2-f: pronunciation ───────────────────────────────────────────────
    /** Builds the engine lazily on first tap (construction can throw outright
     *  on a device with no TTS engine installed) and reports back via
     *  [onAvailable] whether the current dictionary language is actually
     *  speakable, so the caller can hide the button rather than mispronounce. */
    private fun ensureTts(word: String, onAvailable: (Boolean) -> Unit) {
        val locale = Locale.forLanguageTag(dictLang())
        val existing = tts
        if (existing != null) {
            val avail = ttsReady && existing.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE
            onAvailable(avail)
            return
        }
        runCatching {
            tts = TextToSpeech(applicationContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                val avail = ttsReady && tts?.isLanguageAvailable(locale)?.let { it >= TextToSpeech.LANG_AVAILABLE } == true
                onAvailable(avail)
            }
        }.onFailure { onAvailable(false) }
    }

    private fun speak(word: String) {
        val engine = tts ?: return
        if (!ttsReady) return
        val locale = Locale.forLanguageTag(dictLang())
        if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE) return
        engine.language = locale
        engine.speak(word, TextToSpeech.QUEUE_FLUSH, null, "cp_dict")
    }

    // ── item2-d: word of the day ─────────────────────────────────────────────
    private fun wordOfDayCard(d: Float): View? {
        val cached = wotd
        if (cached == null && !wotdLoading) {
            wotdLoading = true
            val ctx = applicationContext
            Thread {
                val picked = runCatching { WordOfDay.pick(ctx) }.getOrNull()
                main.post {
                    wotd = picked
                    wotdLoading = false
                    if (currentDisplayed == null) renderHistory()
                }
            }.start()
        }
        if (cached == null) return null   // nothing to show yet, and nothing at all if pick() ever resolves null
        // R5-6: plain text block, no card -- see the file-wide note on this
        // change in renderHistory().
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (4*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (18*d).toInt() }
            isClickable = true
            setOnClickListener { navigateTo(cached.word, pushTrailEntry = false) }
        }
        card.addView(TextView(this).apply {
            text = getString(R.string.s_word_of_the_day); textSize = 11f; setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
        })
        card.addView(TextView(this).apply {
            text = cached.word; textSize = 21f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            setPadding(0, (6*d).toInt(), 0, 0)
        })
        card.addView(TextView(this).apply {
            text = cached.senses.firstOrNull()?.gloss.orEmpty()
            textSize = 12.5f; setTextColor(SUB); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (4*d).toInt(), 0, 0)
        })
        return card
    }

    // ── item2-e: stats strip ─────────────────────────────────────────────────
    private fun statsStrip(d: Float): View {
        // R5-6: three plain columns with a 1px vertical rule between them,
        // no bounding box -- item11's opaque full-row card is exactly what
        // the reference app (feedback5/v1_sheet.png) and the user's own
        // report ask to remove from this row ("with line separators and no
        // bounding box").
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (12*d).toInt(), 0, (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (14*d).toInt() }
            // LinearLayout's own divider mechanism draws each rule at this
            // row's real final height -- an ordinary child View here with
            // layout_height=MATCH_PARENT would instead measure to 0, since
            // this row's own height is WRAP_CONTENT inside a ScrollView
            // (an UNSPECIFIED height spec resolves MATCH_PARENT to 0; see
            // DictionaryLandingTest for the regression this avoids).
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setColor(BORDER); setSize((1*d).toInt().coerceAtLeast(1), 1) }
        }
        fun col(value: String, caption: String, onClick: (() -> Unit)? = null): View =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                if (onClick != null) { isClickable = true; setOnClickListener { onClick() } }
                addView(TextView(this@DictionaryActivity).apply {
                    text = value; textSize = 20f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
                    gravity = Gravity.CENTER
                })
                addView(TextView(this@DictionaryActivity).apply {
                    text = caption; textSize = 10.5f; setTextColor(SUB); letterSpacing = 0.06f
                    gravity = Gravity.CENTER
                })
            }
        // Placeholder zeros immediately -- filled in off the main thread below.
        val learnedCol = col("0", getString(R.string.s_learned))
        val wordbookCol = col("0", getString(R.string.s_in_wordbook))
        val dueCol = col("0", getString(R.string.s_due)) { startActivity(Intent(this, ReviewActivity::class.java)) }
        row.addView(learnedCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(wordbookCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(dueCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val ctx = applicationContext
        Thread {
            val learned = Wordbook.learnedCount(ctx)
            val size = Wordbook.size(ctx)
            val due = Wordbook.dueIgnoringLimits(ctx)
            main.post {
                (learnedCol as? LinearLayout)?.getChildAt(0)?.let { (it as? TextView)?.text = learned.toString() }
                (wordbookCol as? LinearLayout)?.getChildAt(0)?.let { (it as? TextView)?.text = size.toString() }
                (dueCol as? LinearLayout)?.getChildAt(0)?.let { (it as? TextView)?.text = due.toString() }
            }
        }.start()
        return row
    }

    /** An ImageView showing a (Streamline) vector drawable, tinted [color] — same
     *  helper as SettingsActivity.iconView, duplicated rather than shared since
     *  this screen has no dependency on SettingsActivity otherwise. */
    // ── Dictionary language ──────────────────────────────────────────────────
    // Reads the same "dict_lang" pref the keyboard's Define tab writes through
    // AndroidBridge.setDictLang, so the two screens always agree on which
    // language you are looking words up in.
    //
    // Deliberately NOT the lang2 pref. lang2 means "the other language I type
    // in" and feeds autocorrect and the suggestion strip; this means "the
    // language of the word I am looking up". They are genuinely different
    // questions — you can type English and look up 漢字 — and lang2's code list
    // is only the eleven Latin-script languages glide typing can aim at.
    /** The corpus attribution (a licence requirement; also listed on the Licences screen), kept out of the header. */
    private fun paintSourceFooter() {
        sourceFooter.text = MultiLangDict.sourceLine(dictLang())
    }

    private fun dictLang(): String =
        getSharedPreferences("clackpad", MODE_PRIVATE).getString("dict_lang", MultiLangDict.ENGLISH)
            ?: MultiLangDict.ENGLISH

    private fun setDictLang(code: String) {
        getSharedPreferences("clackpad", MODE_PRIVATE).edit().putString("dict_lang", code).apply()
    }

    // item1-x1 / BUG B fix: [languagePicker] assigns this to its own chip
    // repaint closure so code OUTSIDE that function (navigateTo, for a
    // Wordbook history tap carrying a different language than whatever's
    // currently selected) can keep the picker's own highlighted chip in
    // sync with a language switch it didn't itself originate from a chip
    // tap. Null only in the brief window before languagePicker() first runs.
    private var languagePickerPaint: ((String) -> Unit)? = null

    /** Single place that actually changes the active dictionary language:
     *  writes the pref, repaints the picker's selected chip, and reconfigures
     *  the ambient word-drift backdrop (whose source/typeface depend on the
     *  language -- item1-x1). Does NOT re-run a lookup itself; callers decide
     *  whether/how to do that afterwards (the picker's own tap re-runs
     *  whatever's in the search box, [navigateTo] runs the word it was
     *  given). */
    private fun switchDictLang(code: String) {
        setDictLang(code)
        languagePickerPaint?.invoke(code)
        paintSourceFooter()
        configureDriftView()
    }

    /** One chip showing the active language (in its own name -- someone hunting for Japanese scans for 日本語, not
     *  "Japanese") that opens the list of bundled languages. Switching re-runs whatever is already in the box. */
    private fun languagePicker(d: Float): View {
        val chip = TextView(this).apply {
            textSize = 13f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            minHeight = (44*d).toInt()
            setPadding((14*d).toInt(), 0, (12*d).toInt(), 0)
            background = GradientDrawable().apply { cornerRadius = 22*d; setColor(Color.parseColor("#33FFFFFF")) }
            isClickable = true
        }
        fun paint(active: String) {
            val name = MultiLangDict.LANGS.firstOrNull { it.code == active }?.native ?: active
            chip.text = "$name ▾"
            chip.contentDescription = getString(R.string.dict_language_desc, name)
        }
        chip.setOnClickListener {
            val langs = MultiLangDict.LANGS
            android.app.AlertDialog.Builder(this)
                .setItems(langs.map { it.native }.toTypedArray()) { _, i ->
                    val lang = langs[i]
                    if (dictLang() == lang.code) return@setItems
                    // item1-x1: the word source and typeface both depend on the dictionary language --
                    // switchDictLang is also what navigateTo calls for a Wordbook history tap, so the chip
                    // and the pref can never disagree.
                    switchDictLang(lang.code)
                    val q = searchBox.text?.toString().orEmpty()
                    if (q.isNotBlank()) performLookup(q.trim())
                }
                .show()
        }
        languagePickerPaint = ::paint
        paint(dictLang())
        return chip
    }

    /** Reading line (kana / tone-marked pinyin) plus a stroke-order diagram for
     *  each ideograph in the headword. Appended after [renderEntry] rather than
     *  folded into it so the English path renders byte-identically to before.
     *
     *  A character with no bundled stroke data gets an explicit note: Chinese
     *  coverage is partial (KanjiVG is a Japanese corpus) and that must read as
     *  a known gap, not as a broken screen. */
    private fun appendReadingAndStrokes(ctx: Context, word: String, lang: String) {
        val holder = resultsHolder ?: return
        val d = d()
        val reading = MultiLangDict.reading(ctx, word, lang)
        if (reading.isNotEmpty()) {
            holder.addView(TextView(this).apply {
                text = reading; textSize = 15f; setTextColor(SUB)
                setPadding(0, 0, 0, (8*d).toInt())
            })
        }
        var drewStrokes = false
        val chars = word.filter { isIdeograph(it) }.take(4)
        for (ch in chars) {
            val paths = MultiLangDict.strokes(ctx, ch.toString())
            if (paths == null) {
                holder.addView(TextView(this).apply {
                    text = getString(R.string.dict_no_stroke_data, ch.toString()); textSize = 13f; setTextColor(SUB)
                    setPadding(0, (4*d).toInt(), 0, (4*d).toInt())
                })
            } else {
                drewStrokes = true
                holder.addView(StrokeOrderView(this, paths).apply {
                    layoutParams = LinearLayout.LayoutParams((150*d).toInt(), (150*d).toInt())
                        .apply { topMargin = (6*d).toInt(); bottomMargin = (10*d).toInt() }
                })
            }
        }
        // The dictionary's own attribution is the screen footer (paintSourceFooter); only the stroke source is added here.
        if (drewStrokes) holder.addView(TextView(this).apply {
            text = MultiLangDict.STROKE_SOURCE
            textSize = 10.5f; setTextColor(SUB)
            setPadding(0, (14*d).toInt(), 0, (6*d).toInt())
        })
    }

    private fun isIdeograph(c: Char): Boolean {
        val v = c.code
        return (v in 0x4E00..0x9FFF) || (v in 0x3400..0x4DBF) || (v in 0xF900..0xFAFF)
    }

    private fun iconView(resName: String, sizeDp: Int, color: Int, d: Float): ImageView {
        val id = resources.getIdentifier(resName, "drawable", packageName)
        return ImageView(this).apply {
            if (id != 0) setImageResource(id)
            setColorFilter(color)
            layoutParams = LinearLayout.LayoutParams((sizeDp*d).toInt(), (sizeDp*d).toInt())
        }
    }

    // ── test-only seams ──────────────────────────────────────────────────
    internal fun wordDriftViewForTest(): WordDriftView? = wordDriftView
    internal fun resultsHolderForTest(): LinearLayout = resultsHolder
}

/**
 * Round 23 (replaces item13's speed-adjust interceptor): hosts [WordDriftView] and [DictionaryActivity]'s own
 * `scroll`, and lets a swipe ANYWHERE on the screen set the drifting words falling. The word field RESTS (the
 * words hang) until a swipe engages it ([WordDriftView.engageOnSwipe]); it then falls from the swipe's speed
 * down to the normal fall, keeps going for a while after the last swipe and eases back to rest.
 *
 * It OBSERVES, it never intercepts: every event is handed to `scroll` and its children first, unchanged, so taps
 * on rows/buttons, drag-to-scroll and flings behave exactly as without it; a gesture only counts as a swipe when
 * [DriftSwipeDetector] sees it travel two touch slops (20 dp at least) AND leave at 200 dp/s or more (either axis, either
 * direction), which no tap does. Under Reduce motion / Battery Saver the field never engages.
 *
 * TUNING CAVEAT: the 200 dp/s / 2-slop gate is a starting point; whether a slow scroll drag on a real device
 * should also stir the words is a hand-feel judgment a JVM test cannot make. See DictionaryDriftGestureTest.
 */
private class DriftGestureStage(
    context: Context,
    private val driftView: WordDriftView,
) : FrameLayout(context) {

    private val swipe = DriftSwipeDetector.forContext(context)

    /** Observe, never intercept: the detector reads every event on its way down (so a tap, a scroll drag and a
     *  fling all reach `scroll` and its children exactly as before) and a qualifying release engages the field. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val speed = swipe.onEvent(ev)
        val handled = super.dispatchTouchEvent(ev)
        if (speed != null && driftView.alpha > 0f) driftView.engage(speed)
        return handled
    }
}
