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

    /** WordNet has no closed-class parts of speech at all, so "the", "of",
     *  "because" or "she" have no entry, and words like "in"/"was"/"lest"
     *  resolve only to an abbreviation, a bad alias ("was" -> Washington) or
     *  a data error. This small hand-written file (same row format as the
     *  letter shards) fills that gap; it is loaded once and kept. */
    private const val FUNCTION_WORDS = "defs/function_words.txt"
    /** The bundled shards keep at most three WordNet senses per word, nouns
     *  first, so many of the commonest verbs and adjectives open on a rare
     *  sense or lack their main one entirely ("come", "go", "see", "good",
     *  "run"). This file, in the same row format, supplies the leading senses
     *  for those words; see [lookup]. */
    private const val CORE_WORDS = "defs/core_words.txt"
    @Volatile private var functionWords: Map<String, String>? = null
    @Volatile private var coreWords: Map<String, String>? = null

    private fun readSupplement(context: Context, path: String): Map<String, String> = runCatching {
        val out = HashMap<String, String>()
        context.assets.open(path).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val t = line.indexOf('\t')
                if (t > 0) out[line.substring(0, t)] = line.substring(t + 1)
            }
        }
        out
    }.getOrDefault(emptyMap())

    private fun functionWords(context: Context): Map<String, String> =
        functionWords ?: readSupplement(context, FUNCTION_WORDS).also { functionWords = it }

    private fun coreWords(context: Context): Map<String, String> =
        coreWords ?: readSupplement(context, CORE_WORDS).also { coreWords = it }

    /** True when [raw] resolves through the function-word supplement. */
    fun isFunctionWord(context: Context, raw: String): Boolean = normalize(raw) in functionWords(context)

    /** How many of [headword]'s leading senses (as [lookup] returns them) are
     *  Clackpad's own text rather than WordNet's — 0 for a plain WordNet entry. */
    fun ownSenseCount(context: Context, headword: String): Int {
        val payload = functionWords(context)[headword] ?: coreWords(context)[headword] ?: return 0
        return parsePayload(headword, payload).senses.size
    }

    private fun normalize(raw: String): String =
        raw.lowercase().replace('’', '\'').filter { it in 'a'..'z' || it == '\'' || it == '-' }

    /** A WordNet sense that reads as an error when it follows hand-written
     *  ones: a proper name ("who" -> WHO, "here" -> Hera), a chemical element
     *  or other symbol ("be" -> beryllium, "in" -> indium), or an
     *  abbreviation ("in" -> inch, "it" -> information technology). */
    private fun isNameOrAbbreviation(word: String, s: DictSense): Boolean {
        if (s.gloss.any { it.isUpperCase() }) return true
        val short = word.length <= 4
        return s.syn.any { syn ->
            syn.any { it.isUpperCase() || it.isDigit() } ||
                (short && ' ' !in syn && syn.length > word.length && syn.startsWith(word)) ||
                (short && ' ' in syn && syn.split(' ').joinToString("") { it.take(1) } == word)
        }
    }

    /** [headword]'s own WordNet row, without following an alias. */
    private fun wordNetSenses(context: Context, headword: String): List<DictSense> {
        val letter = headword.firstOrNull() ?: return emptyList()
        if (headword.length < 2 || letter !in 'a'..'z') return emptyList()
        val p = shard(context, letter)[headword]?.takeUnless { it.startsWith("=") } ?: return emptyList()
        return parsePayload(headword, p).senses
    }

    /** A supplement entry: its own senses, then the WordNet senses for the
     *  same headword in parts of speech the supplement does not cover (those
     *  would repeat it), minus names and abbreviations. */
    private fun supplemented(context: Context, headword: String, payload: String): DictEntry {
        val own = parsePayload(headword, payload).senses
        val covered = own.map { DictEntryRenderer.posName(it.pos) }.toSet()
        val wn = wordNetSenses(context, headword).filter {
            DictEntryRenderer.posName(it.pos) !in covered && !isNameOrAbbreviation(headword, it)
        }
        return DictEntry(headword, own + wn)
    }

    /** Look a word up. Resolves to a DictEntry or null. Follows ONE alias hop
     *  (a payload starting with "=" points at the lemma carrying the senses) and
     *  falls back through candidates() exactly like lookupWord() in keyboard.html.
     *
     *  A function word resolves to its supplement senses first, followed by
     *  WordNet's own senses for that exact headword (see [supplemented]:
     *  "back" keeps the body part, "in" loses "inch"). WordNet aliases and
     *  inflection peels are not followed for these words — they are what
     *  turned "was" into Washington and "does" into a deer.
     *
     *  A core word ("come", "went", "running") resolves through WordNet's
     *  aliases and peels as usual, and its lemma's entry is built the same
     *  way. Every other word is resolved by WordNet alone. */
    fun lookup(context: Context, raw: String): DictEntry? {
        val w = normalize(raw)
        functionWords(context)[w]?.let { fw -> return supplemented(context, w, fw) }
        if (w.length < 2) return null
        val core = coreWords(context)
        for (c in candidates(w)) {
            core[c]?.let { return supplemented(context, c, it) }
            val letter = c.firstOrNull() ?: continue
            if (letter < 'a' || letter > 'z') continue
            val p = shard(context, letter)[c] ?: continue
            if (p.startsWith("=")) {
                val lem = p.substring(1)
                core[lem]?.let { return supplemented(context, lem, it) }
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

    private lateinit var searchBox: EditText
    private lateinit var resultsHolder: LinearLayout
    private lateinit var reviewCountBadge: TextView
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
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (4*d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG)
            setPadding(0, 0, (16*d).toInt(), 0); isClickable = true
            setOnClickListener { handleBack() }
        })
        // item2-a/item2-c: a title column (short "Dictionary" + a serif
        // corpus-attribution subtitle) built together since both hang off
        // these same four lines.
        val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(TextView(this).apply {
            text = "Dictionary"; textSize = 17f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.02f
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(this).apply {
            text = if (dictLang() == MultiLangDict.ENGLISH) "WordNet 3.0 · offline"
                else MultiLangDict.sourceLine(dictLang()).substringBefore(" ·")
            textSize = 12f; setTextColor(SUB); typeface = SERIF
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(placePill(d))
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
        wordDriftView?.takeIf { it.visibility == View.VISIBLE }?.resume()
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
        track.addView(seg("Config", selected = false) {
            startActivity(Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        })
        track.addView(seg("Word", selected = true) {})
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
                    if (DefineLookup.worthRecording(ctx, entry.word, lang)) Wordbook.recordLookup(ctx, entry.word, lang)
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
    // item1-c: wordDriftView is assigned exactly once (in onCreate) and lives
    // for the Activity's whole lifetime -- these renderX() methods only ever
    // adjust its dim state via updateDriftDim(), never null it out.
    private fun renderLoading() {
        resultsHolder.removeAllViews()
        resultsHolder.addView(TextView(this).apply {
            text = "Looking up…"; textSize = 14f; setTextColor(SUB)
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
            text = "No entry for “$query”."; textSize = 15f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        })
        wrap.addView(TextView(this).apply {
            text = "The dictionary covers ordinary English words — names, brands and slang won't be in it."
            textSize = 13f; setTextColor(SUB); gravity = Gravity.CENTER
            setPadding((8*d).toInt(), (6*d).toInt(), (8*d).toInt(), 0)
        })
        resultsHolder.addView(wrap)
        updateDriftDim(landing = false)
    }

    private fun renderEntry(entry: DictEntry, typedQuery: String) {
        resultsHolder.removeAllViews()
        val d = density
        resultsHolder.addView(headwordHeader(entry, typedQuery, d))
        entry.senses.forEach { sn -> resultsHolder.addView(senseCard(sn, d)) }
        if (entry.senses.isEmpty()) resultsHolder.addView(TextView(this).apply {
            text = "No definitions on file for this entry."; textSize = 13f; setTextColor(SUB)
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
            text = typedQuery; textSize = 30f; setTextColor(FG)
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
        if (dictLang() == MultiLangDict.ENGLISH) row.addView(TextView(this).apply {
            text = "Map"; textSize = 14.5f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            setOnClickListener { openGraph(entry.word) }
        })
        // item2-f: pronounce. Hidden if TTS has no data for the current
        // dictionary language rather than mispronouncing it in English.
        val speakBtn = TextView(this).apply {
            text = "🔈"; textSize = 17f; setTextColor(ACCENT)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            contentDescription = "Pronounce"
            visibility = View.GONE
            setOnClickListener { speak(entry.word) }
        }
        row.addView(speakBtn)
        ensureTts(entry.word) { available -> speakBtn.visibility = if (available) View.VISIBLE else View.GONE }
        row.addView(TextView(this).apply {
            text = "⧉"; textSize = 17f; setTextColor(ACCENT)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            setOnClickListener { copyToClipboard(entry.word) }
        })
        // item2-g: share -- a plain second glyph next to copy; nothing on
        // this screen advertises long-press, so it isn't hidden behind one.
        row.addView(TextView(this).apply {
            text = "↗"; textSize = 17f; setTextColor(ACCENT)
            setPadding((14*d).toInt(), 0, 0, 0); isClickable = true
            contentDescription = "Share"
            setOnClickListener { shareEntry(entry) }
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
            // item2-c: serif, more generous line height -- definitional
            // prose, unlike the label above it.
            text = sn.gloss; textSize = 16.5f; setTextColor(FG); typeface = SERIF
            setLineSpacing(0f, 1.30f)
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
            text = "WORDBOOK"; textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (arr.length() > 0) headerRow.addView(TextView(this).apply {
            text = "Clear all"; textSize = 13f; setTextColor(RED); isClickable = true
            setOnClickListener { confirmClearWordbook() }
        })
        resultsHolder.addView(headerRow)

        if (arr.length() == 0) {
            val empty = emptyWordbookState(d)
            resultsHolder.addView(empty)
            updateDriftDim(landing = true, avoidTarget = empty)
            return
        }
        // item12: the field is replaying the user's OWN saved lookups only
        // once configureDriftView() actually turned that on -- said plainly,
        // right above the list it's drawn from. R5-6: no longer boxed --
        // still genuine information, just not walled off from the backdrop
        // it's describing.
        if (driftIsPersonalized) resultsHolder.addView(driftSourceNote(personalized = true).apply {
            setPadding(0, 0, 0, (10*d).toInt())
        })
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
        text = "Nothing looked up yet — search any English word above."
        textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        setPadding(0, (28*d).toInt(), 0, (28*d).toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** item12: an honest one-line caption for the ambient word backdrop,
     *  worded for whichever pool [configureDriftView] actually sourced it
     *  from -- never implying a live dictionary sample (WORD_POOL is a
     *  fixed, hand-picked list, not a WordNet sample) or a curriculum
     *  (there's no learning logic behind it either way). Callers own their
     *  own padding/background -- this just returns the bare label. */
    private fun driftSourceNote(personalized: Boolean): TextView = TextView(this).apply {
        text = if (personalized) "The words drifting behind this screen include some you've looked up."
            else "The words drifting behind this screen are just decorative, not a dictionary sample."
        textSize = 11.5f; setTextColor(SUB); gravity = Gravity.CENTER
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
            "drift" -> view.mode = WordDriftView.Mode.DRIFT
            else -> {
                view.mode = WordDriftView.Mode.MATRIX
                view.matrixAccent = if (fx == "matrix_green") WordDriftView.MATRIX_ACCENT_GREEN else Color.parseColor("#8E7BFF")
            }
        }
        view.visibility = View.VISIBLE
        view.resume()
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
        // item11: was 1f -- the landing state is still the most content-dense
        // state on this screen (word-of-day + stats + WORDBOOK + the list or
        // its one-line empty state), so it reads as a calm backdrop rather
        // than the loudest state anywhere on screen. R5-6 removed the boxes
        // that used to sit between this field and that content, not the
        // dimming itself.
        view.animate().alpha(if (landing) 0.55f else 0.35f).setDuration(180L).start()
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
        startActivity(Intent.createChooser(send, "Share word"))
    }.onFailure { Toast.makeText(this, "No app available to share.", Toast.LENGTH_SHORT).show() }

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
            text = "WORD OF THE DAY"; textSize = 11f; setTextColor(ACCENT)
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
        val learnedCol = col("0", "LEARNED")
        val wordbookCol = col("0", "IN WORDBOOK")
        val dueCol = col("0", "DUE") { startActivity(Intent(this, ReviewActivity::class.java)) }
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
        configureDriftView()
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
                    // item1-x1: the word source and typeface both depend on
                    // the dictionary language -- switchDictLang (below) is
                    // also what navigateTo calls for a Wordbook history tap,
                    // so the picker's own chip tap and a history tap can
                    // never leave the chip highlight and the pref disagreeing.
                    switchDictLang(lang.code)
                    val q = searchBox?.text?.toString().orEmpty()
                    if (q.isNotBlank()) performLookup(q.trim())
                }
            }
            chips[lang.code] = tv
            row.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { rightMargin = (8*d).toInt() })
        }
        languagePickerPaint = ::paint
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

    // ── test-only seams ──────────────────────────────────────────────────
    internal fun wordDriftViewForTest(): WordDriftView? = wordDriftView
    internal fun resultsHolderForTest(): LinearLayout = resultsHolder
}

/**
 * item13: hosts [WordDriftView] and [DictionaryActivity]'s own `scroll` as
 * its two children and decides which one a touch belongs to. A plain
 * FrameLayout would let `scroll` (added on top, per z-order) claim every
 * touch outright, so [driftView] -- which has no touch handling of its own
 * -- would never see a gesture regardless of Z-order; this class is what
 * lets a swipe on the SAME surface adjust [WordDriftView.speedMultiplier]
 * without stealing `scroll`'s own drag-to-scroll gesture.
 *
 * Interception is DELIBERATELY LATE and THRESHOLD-GATED: only once a touch's
 * total travel exceeds [MIN_TRAVEL_DP] (well past a ScrollView's own touch
 * slop) within [MAX_GESTURE_MS] of ACTION_DOWN, AND its effective velocity
 * clears [MIN_VELOCITY_MULT] times the platform's own minimum fling
 * velocity (so an ordinary drag-to-scroll doesn't qualify), does
 * [onInterceptTouchEvent] return true -- at which point Android itself
 * cancels whatever `scroll` had already started consuming and hands the rest
 * of the gesture to [onTouchEvent] below. Anything slower/shorter returns
 * false and falls through to `scroll` untouched, which is the concrete
 * answer to conflicting with ordinary Wordbook-list scrolling.
 *
 * The swipe axis is picked from [driftView]'s CURRENTLY ACTIVE mode at
 * gesture-end: vertical (dy) for MATRIX (matches its top-to-bottom fall,
 * and is Dictionary's default fx), horizontal (dx, sign-flipped so swiping
 * WITH the field's own right-to-left travel reads as "speed up") for DRIFT.
 *
 * NOT ported from keyboard.html: grepping assets/keyboard.html turns up no
 * swipe-to-adjust-speed gesture on the JS drift/matrix field at all -- this
 * is new behaviour the task explicitly asked for, not a parity port.
 *
 * TUNING CAVEAT: [MIN_TRAVEL_DP]/[MAX_GESTURE_MS]/[MIN_VELOCITY_MULT] are a
 * starting point, not a validated result -- distinguishing "a deliberate
 * speed-adjust swipe" from "an unusually fast scroll fling" is a hand-feel
 * judgment call a JVM/Robolectric test cannot make; see
 * DictionaryDriftGestureTest for what IS covered (the logic paths as
 * written) and its own note on what on-device verification would still need
 * to confirm.
 */
private class DriftGestureStage(
    context: Context,
    private val driftView: WordDriftView,
) : FrameLayout(context) {

    private companion object {
        const val MIN_TRAVEL_DP = 24f
        const val MAX_GESTURE_MS = 300L
        // A multiple of the platform's own "this counts as a fling" floor,
        // so an ordinary scroll drag/fling is unlikely to clear this bar.
        const val MIN_VELOCITY_MULT = 3f
        // One full step of speedMultiplier per this much travel (item13's
        // WordRainMath.clampSpeedMultiplier "unitPx" -- a comfortable, most-
        // of-the-screen-height swipe fully speeds up or slows down the field).
        const val UNIT_DP = 240f
    }

    private val density = context.resources.displayMetrics.density
    private val minTravelPx = MIN_TRAVEL_DP * density
    private val unitPx = UNIT_DP * density
    private val minVelocityPxPerS =
        ViewConfiguration.get(context).scaledMinimumFlingVelocity * MIN_VELOCITY_MULT

    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x; downY = ev.y; downTimeMs = ev.eventTime
            }
            MotionEvent.ACTION_MOVE -> {
                val elapsed = ev.eventTime - downTimeMs
                if (elapsed <= 0L || elapsed > MAX_GESTURE_MS) return false
                val dist = hypot(ev.x - downX, ev.y - downY)
                if (dist < minTravelPx) return false
                val velocity = dist / elapsed * 1000f
                if (velocity >= minVelocityPxPerS) return true
            }
        }
        return false
    }

    /** Reached only once [onInterceptTouchEvent] has claimed the gesture --
     *  every event from here to ACTION_UP/CANCEL belongs to this view, never
     *  `scroll`. Nothing needs doing mid-gesture; the net swipe is measured
     *  once, on release. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val dx = event.x - downX
            val dy = event.y - downY
            // See class kdoc: the axis and its sign both follow whichever
            // direction the field is actually travelling in right now.
            val delta = if (driftView.mode == WordDriftView.Mode.MATRIX) dy else -dx
            driftView.speedMultiplier = WordRainMath.clampSpeedMultiplier(driftView.speedMultiplier, delta, unitPx)
        }
        return true
    }
}
