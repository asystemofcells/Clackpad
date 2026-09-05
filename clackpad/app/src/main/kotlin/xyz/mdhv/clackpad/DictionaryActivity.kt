package xyz.mdhv.clackpad

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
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
import org.json.JSONArray

/** One WordNet sense: part of speech, gloss, and its synonym/antonym lists
 *  (trailing-empty payload fields already dropped by [Dict.parsePayload]). */
data class DictSense(val pos: String, val gloss: String, val syn: List<String>, val ant: List<String>)

/** A resolved dictionary entry. [word] is the actual headword the senses belong
 *  to — it can differ from what the user typed (inflection peeled, or an alias
 *  followed), which is why callers keep the original query alongside it. */
data class DictEntry(val word: String, val senses: List<DictSense>)

/**
 * Native port of keyboard.html's WordNet lookup — see the "Dictionary & thesaurus
 * (WordNet 3.0)" block there (defShard/defCandidates/parseDefPayload/lookupWord).
 * Kept byte-for-byte equivalent in behaviour so this screen and the keyboard's own
 * long-press definition sheet never disagree about what a word means. Reads the
 * same sharded assets (defs/<a-z>.txt) straight from the APK instead of over the
 * JS bridge's intercepted-fetch trick, since there's no WebView here.
 *
 * Not private: ReviewActivity (flashcard backs) and WordOfDay (the widget's
 * word-of-the-day gloss) reuse this same lookup rather than re-reading assets.
 */
object Dict {
    private const val MAX_SHARDS = 3
    // Access-ordered like a tiny LRU: touching a shard moves it to the end of the
    // map, and the oldest (front) entry is evicted once the cache grows past
    // MAX_SHARDS — the same policy as DEF_CACHE in keyboard.html, so a session
    // that bounces between the same couple of letters never re-parses them.
    private val cache = LinkedHashMap<Char, Map<String, String>>()

    @Synchronized
    private fun shard(context: Context, letter: Char): Map<String, String> {
        cache.remove(letter)?.let { m -> cache[letter] = m; return m }
        val m = runCatching {
            val out = HashMap<String, String>()
            context.assets.open("defs/$letter.txt").bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { line ->
                    val t = line.indexOf('\t')
                    if (t > 0) out[line.substring(0, t)] = line.substring(t + 1)
                }
            }
            out
        }.getOrDefault(emptyMap())
        cache[letter] = m
        while (cache.size > MAX_SHARDS) cache.remove(cache.keys.first())
        return m
    }

    /** Inflected forms the corpus doesn't carry as their own headword ("wrangled"
     *  isn't a WordNet entry). Peels regular endings back and retries, longest
     *  suffix first so "-ing" is tried before a false "-g" peel — identical rule
     *  set and ordering to defCandidates() in keyboard.html. */
    private fun candidates(w: String): List<String> {
        val out = mutableListOf(w)
        fun add(x: String) { if (x.length > 2 && x !in out) out.add(x) }
        if (Regex("ies$").containsMatchIn(w)) add(w.dropLast(3) + "y")
        if (Regex("(ches|shes|sses|xes|zes)$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("es$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("s$").containsMatchIn(w) && !Regex("ss$").containsMatchIn(w)) add(w.dropLast(1))
        if (Regex("ing$").containsMatchIn(w)) {
            add(w.dropLast(3)); add(w.dropLast(3) + "e")
            if (Regex("(.)\\1ing$").containsMatchIn(w)) add(w.dropLast(4))
        }
        if (Regex("ed$").containsMatchIn(w)) {
            add(w.dropLast(2)); add(w.dropLast(1))
            if (Regex("(.)\\1ed$").containsMatchIn(w)) add(w.dropLast(3))
        }
        if (Regex("ied$").containsMatchIn(w)) add(w.dropLast(3) + "y")
        if (Regex("ly$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("(er|est)$").containsMatchIn(w)) {
            add(w.replace(Regex("(er|est)$"), ""))
            add(w.replace(Regex("(er|est)$"), "e"))
        }
        return out
    }

    /** payload = sense\x1esense\x1esense (up to 3), sense = pos\x1fgloss\x1fsyn\x1fant,
     *  trailing empty fields dropped at write time — hence the getOrElse below
     *  rather than assuming 4 fields are always present. A sense with no gloss
     *  (shouldn't happen, but mirrors the JS filter) is dropped. */
    private fun parsePayload(word: String, payload: String): DictEntry {
        val senses = payload.split('\u001E').mapNotNull { sn ->
            val f = sn.split('\u001F')
            val pos = f.getOrElse(0) { "" }
            val gloss = f.getOrElse(1) { "" }
            val syn = f.getOrElse(2) { "" }.split(',').filter { it.isNotEmpty() }
            val ant = f.getOrElse(3) { "" }.split(',').filter { it.isNotEmpty() }
            if (gloss.isEmpty()) null else DictSense(pos, gloss, syn, ant)
        }
        return DictEntry(word, senses)
    }

    /** Look a word up. Resolves to a DictEntry or null. Follows ONE alias hop
     *  (a payload starting with "=" points at the lemma carrying the senses) and
     *  falls back through candidates() exactly like lookupWord() in keyboard.html. */
    fun lookup(context: Context, raw: String): DictEntry? {
        val w = raw.lowercase().filter { it in 'a'..'z' || it == '\'' || it == '-' }
        if (w.length < 2) return null
        for (c in candidates(w)) {
            val letter = c.firstOrNull() ?: continue
            if (letter < 'a' || letter > 'z') continue
            val p = shard(context, letter)[c] ?: continue
            if (p.startsWith("=")) {
                val lem = p.substring(1)
                val lemLetter = lem.firstOrNull() ?: continue
                val p2 = shard(context, lemLetter)[lem]
                if (p2 != null && !p2.startsWith("=")) return parsePayload(lem, p2)
                continue
            }
            return parsePayload(c, p)
        }
        return null
    }
}

/**
 * Native Dictionary & Thesaurus screen — a search field over the WordNet shards
 * above, plus the Wordbook (a persistent history of successful lookups). Built
 * with plain views (no WebView) so it stands on its own from a second launcher
 * icon, not just from inside the keyboard. Follows the same programmatic-view,
 * dark-palette idioms as SettingsActivity (no XML layouts here either).
 */
class DictionaryActivity : Activity() {

    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#101018")
    private val SEG    = Color.parseColor("#15131D")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val RED    = Color.parseColor("#E5484D")
    private val BORDER = Color.parseColor("#23202F")

    private val TRAIL_MAX = 20

    private lateinit var searchBox: EditText
    private lateinit var resultsHolder: LinearLayout
    private lateinit var reviewCountBadge: TextView
    private var density = 1f

    // The ambient parallax word-drift backdrop behind the empty Wordbook state
    // (see WordDriftView) -- tracked so onPause/onResume can stop and restart
    // it without hunting the view tree, and null whenever the empty state
    // isn't the thing currently on screen.
    private var wordDriftView: WordDriftView? = null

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
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (4*d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG)
            setPadding(0, 0, (16*d).toInt(), 0); isClickable = true
            setOnClickListener { handleBack() }
        })
        header.addView(TextView(this).apply {
            text = "Dictionary & Thesaurus"; textSize = 19f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.02f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(reviewEntryPoint(d))
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18*d).toInt(), (8*d).toInt(), (18*d).toInt(), (18*d).toInt())
        }
        body.addView(searchField(d))
        body.addView(languagePicker(d))
        resultsHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(resultsHolder)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // targetSdk 35 draws edge-to-edge by default; pad for the nav bar / gesture
        // inset so the last history row (or the search field, in landscape) never
        // sits flush under the system bar — same fix SettingsActivity applies.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bars.bottom)
            insets
        }

        setContentView(root)

        val prefill = intent?.getStringExtra("word")
        if (!prefill.isNullOrBlank()) {
            setSearchText(prefill)
            navigateTo(prefill, pushTrailEntry = false)
        } else {
            renderHistory()
        }
    }

    // Due count changes underneath this screen whenever Review is visited (or
    // a fresh lookup lands a new word in the Wordbook at box 1 / due now), so
    // the badge is recomputed on every return here rather than cached.
    override fun onResume() {
        super.onResume()
        refreshReviewBadge()
        wordDriftView?.resume()
    }

    // Belt-and-braces alongside WordDriftView's own window-visibility hook:
    // stops the drift loop the moment this screen isn't the foreground, so a
    // resident-app screen left open behind another Activity never keeps
    // ticking (and burning battery) unattended.
    override fun onPause() {
        super.onPause()
        wordDriftView?.pause()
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
        } else {
            super.onBackPressed()
        }
    }

    // ── search field ─────────────────────────────────────────────────────────
    private fun searchField(d: Float): View {
        val icon = iconView("ic_search", 18, SUB, d).apply {
            layoutParams = LinearLayout.LayoutParams((18*d).toInt(), (18*d).toInt()).apply { rightMargin = (10*d).toInt() }
        }
        searchBox = EditText(this).apply {
            hint = "Look up a word…"; setHintTextColor(SUB); setTextColor(FG); textSize = 16f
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
        }
        val underline = View(this).apply { setBackgroundColor(BORDER) }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (16*d).toInt())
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
            text = "Review"; textSize = 13.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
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
     *  whatever was on screen onto the trail first, so Back can return to it. */
    private fun navigateTo(word: String, pushTrailEntry: Boolean) {
        if (pushTrailEntry) {
            currentDisplayed?.takeIf { it.isNotBlank() && it != word }?.let {
                trail.addLast(it)
                while (trail.size > TRAIL_MAX) trail.removeFirst()
            }
        }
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
                    Wordbook.recordLookup(ctx, entry.word)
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
            .setTitle("Clear Wordbook?")
            .setMessage("Removes every saved lookup. This can't be undone.")
            .setPositiveButton("Clear all") { _, _ ->
                Wordbook.clear(this); refreshReviewBadge(); ClackpadWidgetProvider.refreshAllAsync(this); renderHistory()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ── rendering ────────────────────────────────────────────────────────────
    private fun renderLoading() {
        wordDriftView = null   // its view is about to be removed from resultsHolder
        resultsHolder.removeAllViews()
        resultsHolder.addView(TextView(this).apply {
            text = "Looking up…"; textSize = 14f; setTextColor(SUB)
            setPadding(0, (20*d()).toInt(), 0, 0)
        })
    }

    private fun renderNotFound(query: String) {
        wordDriftView = null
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
            text = "No entry for “$query”."; textSize = 15f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        })
        wrap.addView(TextView(this).apply {
            text = "The dictionary covers ordinary English words — names, brands and slang won't be in it."
            textSize = 13f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding((8*d).toInt(), (6*d).toInt(), (8*d).toInt(), 0)
        })
        resultsHolder.addView(wrap)
    }

    private fun renderEntry(entry: DictEntry, typedQuery: String) {
        wordDriftView = null
        resultsHolder.removeAllViews()
        val d = density
        resultsHolder.addView(headwordHeader(entry, typedQuery, d))
        entry.senses.forEach { sn -> resultsHolder.addView(senseCard(sn, d)) }
        if (entry.senses.isEmpty()) resultsHolder.addView(TextView(this).apply {
            text = "No definitions on file for this entry."; textSize = 13f; setTextColor(SUB)
        })
    }

    private fun headwordHeader(entry: DictEntry, typedQuery: String, d: Float): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, (12*d).toInt()) }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val differs = entry.word != typedQuery.lowercase()
        row.addView(TextView(this).apply {
            // The word as typed/tapped leads; the resolved headword (when it
            // differs — an inflection peeled or an alias followed) trails it,
            // e.g. "wrangled · wrangle" — same order as the keyboard's own sheet.
            text = typedQuery; textSize = 24f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            isClickable = true
            setOnLongClickListener { copyToClipboard(typedQuery); true }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "Map"; textSize = 14.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            setOnClickListener { openGraph(entry.word) }
        })
        row.addView(TextView(this).apply {
            text = "⧉"; textSize = 17f; setTextColor(ACCENT)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            setOnClickListener { copyToClipboard(entry.word) }
        })
        col.addView(row)
        if (differs) col.addView(TextView(this).apply {
            text = "· ${entry.word}"; textSize = 15f; setTextColor(SUB)
            setPadding(0, (2*d).toInt(), 0, 0); isClickable = true
            setOnLongClickListener { copyToClipboard(entry.word); true }
        })
        return col
    }

    private fun senseCard(sn: DictSense, d: Float): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = 14*d; setStroke((1*d).toInt(), BORDER) }
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (10*d).toInt() }
        }
        box.addView(TextView(this).apply {
            text = posLabel(sn.pos).uppercase(); textSize = 11f; setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.08f
            setPadding(0, 0, 0, (4*d).toInt())
        })
        box.addView(TextView(this).apply {
            text = sn.gloss; textSize = 15.5f; setTextColor(FG); setLineSpacing(0f, 1.15f)
            isClickable = true
            setOnLongClickListener { copyToClipboard(sn.gloss); true }
        })
        if (sn.syn.isNotEmpty()) box.addView(chipRow("also", sn.syn, tappable = true, d))
        if (sn.ant.isNotEmpty()) box.addView(chipRow("opposite", sn.ant, tappable = false, d))
        return box
    }

    private fun posLabel(pos: String): String = when (pos) {
        "n" -> "noun"; "v" -> "verb"; "adj" -> "adjective"; "adv" -> "adverb"; else -> pos
    }

    /** A labelled, horizontally-scrolling row of word chips. Synonyms navigate
     *  the thesaurus on tap; antonyms are reference-only (still copyable via
     *  long-press) — same asymmetry as the keyboard's own definition sheet. */
    private fun chipRow(label: String, words: List<String>, tappable: Boolean, d: Float): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, (8*d).toInt(), 0, 0) }
        col.addView(TextView(this).apply { text = label; textSize = 11f; setTextColor(SUB); letterSpacing = 0.05f })
        val scroller = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (6*d).toInt(), 0, 0)
        }
        words.forEach { w -> row.addView(wordChip(w, tappable, d)) }
        scroller.addView(row)
        col.addView(scroller)
        return col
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
        wordDriftView = null   // reset; emptyWordbookState() below re-sets it if the list is empty
        resultsHolder.removeAllViews()
        val d = density
        val arr = Wordbook.rows(this)
        val headerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        headerRow.addView(TextView(this).apply {
            text = "WORDBOOK"; textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
            setPadding(0, (12*d).toInt(), 0, (2*d).toInt())
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (arr.length() > 0) headerRow.addView(TextView(this).apply {
            text = "Clear all"; textSize = 13f; setTextColor(RED); isClickable = true
            setPadding(0, (12*d).toInt(), 0, (2*d).toInt())
            setOnClickListener { confirmClearWordbook() }
        })
        resultsHolder.addView(headerRow)

        if (arr.length() == 0) {
            resultsHolder.addView(emptyWordbookState(d))
            return
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val w = o.optString("w")
            if (w.isBlank()) continue
            resultsHolder.addView(historyRow(w, o.optLong("t"), d))
        }
    }

    /** Empty Wordbook: the bowl icon + invitation copy, over an ambient
     *  parallax word-drift backdrop (see WordDriftView) — the same landing
     *  effect keyboard.html runs behind the in-keyboard Define tab's empty
     *  state, ported natively here so this standalone screen isn't a flatter
     *  experience than the one inside the keyboard. */
    private fun emptyWordbookState(d: Float): View {
        val stageHeight = (240 * d).toInt()
        val stage = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, stageHeight)
        }
        val drift = WordDriftView(this)
        wordDriftView = drift
        stage.addView(drift, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (18*d).toInt(), 0, (8*d).toInt())
        }
        val imgId = resources.getIdentifier("empty_bowl", "drawable", packageName)
        if (imgId != 0) wrap.addView(ImageView(this).apply {
            setImageResource(imgId); scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams((160*d).toInt(), (160*d).toInt()).apply { bottomMargin = (12*d).toInt() }
        })
        wrap.addView(TextView(this).apply {
            text = "Nothing looked up yet — search any English word above."
            textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        })
        stage.addView(wrap, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        return stage
    }

    private fun historyRow(word: String, ts: Long, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = 14*d; setStroke((1*d).toInt(), BORDER) }
            setPadding((14*d).toInt(), (12*d).toInt(), (14*d).toInt(), (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = (8*d).toInt() }
            isClickable = true
            setOnClickListener { navigateTo(word, pushTrailEntry = true) }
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
        if (ts <= 0L) return "previously"
        val mins = (System.currentTimeMillis() - ts) / 60000
        return when {
            mins < 1 -> "just now"
            mins < 60 -> "$mins minute${if (mins == 1L) "" else "s"} ago"
            mins < 1440 -> { val h = mins / 60; "$h hour${if (h == 1L) "" else "s"} ago" }
            else -> { val days = mins / 1440; "$days day${if (days == 1L) "" else "s"} ago" }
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
        Toast.makeText(this, "Copied “$text”", Toast.LENGTH_SHORT).show()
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
    private fun dictLang(): String =
        getSharedPreferences("clackpad", MODE_PRIVATE).getString("dict_lang", MultiLangDict.ENGLISH)
            ?: MultiLangDict.ENGLISH

    private fun setDictLang(code: String) {
        getSharedPreferences("clackpad", MODE_PRIVATE).edit().putString("dict_lang", code).apply()
    }

    /** Horizontally scrolling chip row, one per bundled language, labelled in
     *  the language's own name — someone hunting for Japanese scans for 日本語,
     *  not "Japanese". Switching re-runs whatever is already in the box. */
    private fun languagePicker(d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (4*d).toInt(), 0, (8*d).toInt())
        }
        val chips = HashMap<String, TextView>()
        fun paint(active: String) {
            for ((code, tv) in chips) {
                val on = code == active
                tv.setTextColor(if (on) Color.WHITE else SUB)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 14*d
                    setColor(if (on) ACCENT else Color.parseColor("#22FFFFFF"))
                }
            }
        }
        for (lang in MultiLangDict.LANGS) {
            val tv = TextView(this).apply {
                text = lang.native; textSize = 13f
                setPadding((12*d).toInt(), (6*d).toInt(), (12*d).toInt(), (6*d).toInt())
                isClickable = true
                setOnClickListener {
                    if (dictLang() == lang.code) return@setOnClickListener
                    setDictLang(lang.code)
                    paint(lang.code)
                    val q = searchBox?.text?.toString().orEmpty()
                    if (q.isNotBlank()) performLookup(q.trim())
                }
            }
            chips[lang.code] = tv
            row.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = (8*d).toInt() })
        }
        paint(dictLang())
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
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
                    text = "No stroke data for $ch"; textSize = 13f; setTextColor(SUB)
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
        // Required on every dictionary screen, not just in About — see
        // MultiLangDict.sourceLine.
        holder.addView(TextView(this).apply {
            text = MultiLangDict.sourceLine(lang) +
                if (drewStrokes) "\n" + MultiLangDict.STROKE_SOURCE else ""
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
}
