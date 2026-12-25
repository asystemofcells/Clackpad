package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper

/**
 * typing-1 (item8-b/8-c/5-g) — the ONE native typing pipeline coordinator, per
 * the architect's plan's "ONE NATIVE TYPING PIPELINE" section. Owned by
 * [HorizKeebService] (see its own `engine()`/`typingEngine` fields), holding
 * the single [Autocorrect] instance for the IME's lifetime, the pending
 * typed-vs-fixed choice, the [lastAc] revert record, and the [epoch] counter
 * every background result is guarded by.
 *
 * NEVER touches an `InputConnection` directly — every edit comes back as
 * [EditOp]s through [EngineHost.apply], which [HorizKeebService.applyEngineOps]
 * implements using `currentInputConnection` DIRECTLY (never `doCommitText`/
 * `doCommitPastedText` — see the P8.1 ledger risk in the stage brief: those
 * two feed a ledger the native surface deliberately never maintains).
 *
 * THREADING CONTRACT (see the plan's own section): every dictionary-touching
 * call — [ensureEngine], [Autocorrect.fixFor] — runs on [EngineHost.background]
 * (HorizKeebService's `nativeSuggestExecutor()`, the existing single
 * `clackpad-suggest` daemon thread). The only thing this class ever does on
 * the CALLING thread of [onWordFinalised]/[onCharTyped]/[onBackspaceIntercept]/
 * [onPendingChoiceTap] is cheap bookkeeping (`epoch++`, clearing/setting
 * [pendingChoice]) — no `getTextBeforeCursor`, no dictionary lookups. The one
 * exception, load-bearing and deliberate, is the STALENESS RE-READ: applying a
 * correction, or reverting one, always re-reads `textBeforeCursor` on the MAIN
 * thread immediately before editing — an IPC call, but at WORD-BOUNDARY rate,
 * not keystroke rate (see [applyCorrection]/[revertChoice]'s own docs).
 *
 * STALENESS GUARD (RISK 6): a correction computed on the background thread
 * must never land over text the user has since moved past. Two independent
 * guards, both required: [epoch] (bumped by every edit that isn't itself the
 * fresh word boundary being decided — see [invalidateInFlight]) and the
 * `textBeforeCursor` re-read immediately before the batch. Either failing
 * silently drops the correction — the word is treated as unchanged, which is
 * correct (see the plan's own note: it DID survive untouched).
 */
class NativeTypingEngine(private val ctx: Context, private val host: EngineHost) {

    companion object {
        /** keyboard.html autocorrectWord's own gate (~7159):
         *  `w.length<2||!/^[a-z]+$/.test(w)`. */
        private val SIMPLE_LOWER = Regex("^[a-z]+$")
        /** round 19 — `i'm`, `i'll`, `i've`, `i'd` typed with the pronoun in lower case (either apostrophe). */
        private val LOWER_I_CONTRACTION = Regex("^i['’](m|ll|ve|d)$")
        /** round 22 — what follows the apostrophe of `i'm`, `i'll`, `i've`, `i'd`: the words the board reports on their own
         *  when the apostrophe split the token. */
        private val I_CONTRACTION_SUFFIX = setOf("m", "ll", "ve", "d")
        /** round 19 — how much of the field is read at a word boundary to see how the word was typed
         *  (case), whether it opens a sentence and what precedes it. One word plus a few words of context. */
        private const val CTX_WINDOW = 64
        /** glide-wire — default bound on a glide's wait for a cold lexicon build ([glideLexiconWaitMs]). */
        const val GLIDE_LEXICON_WAIT_MS = 150L
        /** item H/I — every real breaker this codebase ever commits (space,
         *  one punctuation mark, or "\n" for Enter) is exactly one character;
         *  the revert paths below deliberately hard-code "+1" rather than a
         *  tracked breaker length, matching keyboard.html's own acceptAcChoice/
         *  vernMaybeRevert, which make the same one-character assumption. */
        private const val REVERT_WINDOW_MS = 4000L
        private const val NOTED_CLEAR_MS = 900L
        /** keyboard.html `DBLSP_TAIL` (:4244) — the watermark length compared
         *  between the first and second space press (item B). */
        private const val DBLSP_TAIL = 12
        /** How much of the field this engine re-reads to re-seed the view's
         *  tail mirror after a host-driven edit whose exact resulting tail
         *  isn't already known in full (auto-pair-empty-pair backspace, list
         *  continue, auto indent) — a little more than NativeKeyboardView's
         *  own TAIL_MAX(16) so its own `takeLast` still has real context to
         *  work with after this engine's own trim. Boundary/Enter/backspace
         *  rate, not keystroke rate — one extra IPC read is cheap here. */
        private const val POST_EDIT_TAIL_READ = 24
        /** round 19 — how much of the field [candidates] reads before the caret to build the n-gram context
         *  (the previous 1-3 words and any sentence break between them): ~20 words of ordinary text. When the
         *  read comes back shorter than this the field start is inside it, which the model treats as a
         *  sentence start. Same single IPC call as before, only a longer string. */
        private const val CONTEXT_READ = 100
        /** keyboard.html's own double-space regex (:9392): the field must end
         *  in one non-space/non-terminal char then exactly the whitespace this
         *  second space press is about to duplicate. */
        private val DOUBLE_SPACE_RE = Regex("[^\\s.!?]\\s$")
        /** handleListContinue's two line shapes (:9047/9056). */
        private val LIST_BULLET_RE = Regex("^(\\s*)([-*•])(\\s+)(.*)$")
        private val LIST_NUM_RE = Regex("^(\\s*)(\\d+)([.)])(\\s+)(.*)$")
        /** handleAutoIndent's leading-whitespace capture (:9077). */
        private val LEADING_WS_RE = Regex("^(\\s*)")
        /** maybeEvalCalc's own raw-expression window (:8921) and whitelist (:8911). */
        private val CALC_RAW_RE = Regex("([^\\n]{1,40})$")
        private val CALC_WHITELIST_RE = Regex("^[\\d+\\-*/().\\s]+$")
        private val CALC_HAS_DIGIT_RE = Regex("\\d")
        private val UNIT_CONVERT_RE = Regex("^(-?[\\d.]+)\\s*([a-zA-Z]+)\\s+to\\s+([a-zA-Z]+)$", RegexOption.IGNORE_CASE)
        private val CALC_UNITS: Map<String, Pair<String, Double>> = mapOf(
            "km" to ("mi" to 0.621371), "mi" to ("km" to 1.609344),
            "kg" to ("lb" to 2.20462), "lb" to ("kg" to 0.453592),
            "m" to ("ft" to 3.28084), "ft" to ("m" to 0.3048),
            "cm" to ("in" to 0.393701), "in" to ("cm" to 2.54),
            "l" to ("gal" to 0.264172), "gal" to ("l" to 3.78541),
        )

        // ── typing-4/item A — second-language (code-mixing) dictionaries ────
        /** keyboard.html's `LANG2_CODES` (:3814) — every code `doSetLang2`
         *  (HorizKeebService.kt:~1483) also accepts, minus "off". */
        val LANG2_CODES: List<String> = listOf("hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro")
        /** keyboard.html's `LANG_NAMES` (:7015) — but the JS map only names 6
         *  of the 12 codes `doSetLang2` accepts ("nl"/"pl"/"tr"/"id"/"ro" are
         *  missing there, a JS-side gap this port does not reproduce: an
         *  un-named code there falls through langSwitch's own
         *  "!LANG_NAMES[next]" guard and the whole switch silently no-ops,
         *  i.e. those 5 languages can be SET in Settings but the spacebar
         *  gesture can never switch TO them on the WebView engine). Every
         *  code is named here so the native flash can never read "English +
         *  undefined" for a language Settings actually lets you pick. */
        val LANG_NAMES: Map<String, String> = mapOf(
            "hi" to "Hindi", "es" to "Español", "fr" to "Français", "de" to "Deutsch",
            "it" to "Italiano", "pt" to "Português",
            "nl" to "Nederlands", "pl" to "Polski", "tr" to "Türkçe",
            "id" to "Bahasa Indonesia", "ro" to "Română",
        )

        /**
         * Port of langSwitch's pure decision step (keyboard.html:7016-7037,
         * up to but not including `vernFlush()`) — given the CURRENT `lang2`
         * pref and the remembered `lang2_last`, decide what the spacebar
         * pull-down gesture does. Deliberately holds no prefs/dictionary I/O
         * of its own so it is trivially unit-testable; [HorizKeebService]
         * writes the pref (`doSetLang2`, which already does the JS's own
         * `CFG._lastLang2=cur` bookkeeping on the way OUT of a language) and
         * dispatches [NativeTypingEngine.applyLangSwitch] for the dictionary
         * side once [LangSwitchDecision.newLang2] is non-null.
         */
        fun decideLangSwitch(currentLang2: String, lastLang2: String): LangSwitchDecision {
            val cur = currentLang2.ifEmpty { "off" }
            if (cur != "off") {
                // 7018 — leaving a language: CFG._lastLang2 is remembered by
                // doSetLang2's own `cur!='off'&&v=='off'` branch, not here.
                return LangSwitchDecision("off", "Suggestions: English only")
            }
            val next = lastLang2
            val name = LANG_NAMES[next]
            if (next.isEmpty() || name == null) {
                // 7022 — nothing remembered, or it names a language this map
                // (deliberately wider than the JS's own) still doesn't know.
                return LangSwitchDecision(null, "Pick a second language in Clackpad Config")
            }
            return LangSwitchDecision(next, "Suggestions: English + $name")
        }
    }

    /** [decideLangSwitch]'s result: [newLang2] is the pref value to write and
     *  switch the dictionary to, or null when the gesture is a no-op (only
     *  [flashMessage] happens — keyboard.html:7022's early return). */
    data class LangSwitchDecision(val newLang2: String?, val flashMessage: String)

    /** keyboard.html's `{k,v}` snippet entry (matchSnippet, :9320). */
    private data class Snippet(val k: String, val v: String)

    /** Port of the "shortcut=expansion" line parser both KbConfig.snippetsJson
     *  and (now-deleted) HorizKeebService's own private copy shared (RISK 10) —
     *  read straight from the raw pref here rather than round-tripping through
     *  that JSON string, since this side never needs the JS-facing encoding. */
    private fun parseSnippets(raw: String): List<Snippet> {
        if (raw.isBlank()) return emptyList()
        return raw.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) return@mapNotNull null
            val k = line.substring(0, i).trim()
            val v = line.substring(i + 1).trim()
            if (k.isEmpty() || v.isEmpty()) null else Snippet(k, v)
        }
    }

    /** Port of `matchSnippet(buf)` (keyboard.html:9320-9329). */
    private fun matchSnippet(buf: String): Snippet? {
        for (s in snippets) {
            if (buf.endsWith(s.k)) {
                val beforeIdx = buf.length - s.k.length - 1
                val before = buf.getOrNull(beforeIdx)
                val ok = before == null || before.toString().matches(Regex("[\\s.,;:!?(]")) ||
                    s.k.firstOrNull() == '/' || s.k.firstOrNull() == '@'
                if (ok) return s
            }
        }
        return null
    }

    /** Port of `expandSnippetValue(v)` (keyboard.html:9334-9345). {clipboard}
     *  pulls the top clip-history entry through [EngineHost.clipboardTop];
     *  {date}/{time} use the device's short locale format, matching the JS's
     *  own `toLocaleDateString()`/`toLocaleTimeString()` defaults closely
     *  enough for a value-add convenience feature (exact locale-format parity
     *  with a browser's Intl implementation is not attempted). */
    private fun expandSnippetValue(v: String): String {
        var out = v
        if (out.contains("{date}")) {
            out = out.replace("{date}", java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date()))
        }
        if (out.contains("{time}")) {
            out = out.replace("{time}", java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date()))
        }
        if (out.contains("{clipboard}")) {
            out = out.replace("{clipboard}", host.clipboardTop() ?: "")
        }
        return out
    }

    // ── config mirror (KbConfig-backed prefs read by [applyPrefs]) ─────────
    var autocorrectOn: Boolean = true; private set
    /** glide-wire — `glide_legacy_decoder`: decode glides with the legacy [GlideDecoder] instead of [GlideBeamDecoder]. */
    var glideLegacyDecoder: Boolean = false; private set
    var acStrength: String = "balanced"; private set
    var dictPacks: String = ""; private set
    var userWords: String = ""; private set
    var noCorrect: String = ""; private set
    /** The raw `user_corrections` pref last parsed into [Autocorrect.userRules] (parsed again only when it changes). */
    private var userCorrectionsRaw: String? = null
    var autocap: Boolean = true; private set
    /** What the focused field asks to auto-capitalise ([FieldCaps.requestFor], pushed at every field
     *  start); only the glide commit reads it, to leave a search / URL / e-mail box's first word
     *  lower-case like the keys do. */
    var fieldCapsRequest: Int = FieldCaps.DEFAULT; private set
    var dblSpaceOn: Boolean = true; private set
    var autoPairOn: Boolean = true; private set
    var speechEcho: String = "off"; private set
    var swipeAcross: String = "glide"; private set
    var lang2: String = "off"; private set
    var privateMode: Boolean = false; private set
    var neverLearnField: Boolean = false; private set
    /** round 22 fix-up — the app asked for no suggestions (`TYPE_TEXT_FLAG_NO_SUGGESTIONS`: a launcher's "Search apps" box, a
     *  username or code box) and NOTHING ELSE makes the field private (not a password, not incognito, not an app the user
     *  marked never-learn). It is still a [neverLearnField] (nothing is learned there), and no word is looked up in the
     *  dictionary or re-cased, but a CONTRACTION is still restored: `im` -> `I’m`, `dont` -> `don’t`, a split `i'm` -> `I'm`
     *  is not a suggestion, it is the spelling of a word the writer typed. */
    var contractionsOnlyField: Boolean = false; private set
    /** round 19 — the focused field belongs to a code app (terminal, IDE): nothing is corrected, re-cased or capitalised
     *  there. An identifier is not a typo (`usa`, `teh`, `im`), and a keyboard that "fixes" source code is worse than none. */
    var codeField: Boolean = false; private set
    /** round 19 fix-up — the focused field takes an e-mail address, a web address or a search filter (the Android input
     *  type says so): what is typed there is an address or a query, never prose, and is left exactly as typed. Same
     *  effect as [codeField]. */
    var rawTextField: Boolean = false; private set
    /** Nothing is corrected, re-cased or capitalised in a code app or an address field. */
    private val verbatimField: Boolean get() = codeField || rawTextField
    // stage3 — text-services prefs (item E/F).
    var inlineCalcOn: Boolean = true; private set
    var listContinueOn: Boolean = true; private set
    var autoIndentOn: Boolean = true; private set
    // round7/items5-6 — NEW behaviour, no keyboard.html equivalent (see
    // CasingRules' own doc). Both are independent of [autocorrectOn]: a
    // user who has turned typo-autocorrect off entirely may still want
    // "usa"->"USA" and "microsoft"->"Microslop", so each gets its own pref
    // rather than being folded under autocorrect_on.
    var fixCasingOn: Boolean = true; private set
    // Off until chosen (Setup, or Settings > Typing).
    var microslopOn: Boolean = false; private set
    private var snippets: List<Snippet> = emptyList()

    private var currentPkg: String = ""
    /** Last [SharedPreferences] handed to [applyPrefs] — retained only so
     *  [candidates] can read `user_words` the same way [onWordFinalised]
     *  onward always has (item F: `NativeSuggest.userWords(prefs)`), without
     *  every caller having to thread a `SharedPreferences` through. */
    private var prefsRef: SharedPreferences? = null

    /** The one [Autocorrect] instance for the IME's lifetime — see the class doc. */
    val autocorrect: Autocorrect = Autocorrect()

    /** round7/item5 — the one [CasingRules] table for the IME's lifetime;
     *  assets/casing_en.txt is a static bundled asset like [Autocorrect
     *  .baseWords], so it is read once (lazily, off whichever thread first
     *  touches a word — always [EngineHost.background] in practice, same as
     *  every other dictionary-shaped asset this engine owns) and never
     *  invalidated. `by lazy` defaults to SYNCHRONIZED, which is the only
     *  reason this is safe to leave un-guarded by [dictLock]. */
    private val casingRules: CasingRules by lazy {
        val text = runCatching {
            ctx.assets.open("casing_en.txt").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrDefault("")
        CasingRules(CasingRules.parseTable(text))
    }

    /** round7/item5 — "the previous committed word is itself a casing-table
     *  entry" (see [CasingRules]' own doc on why THIS is the only context
     *  signal implemented). Mutated only from [EngineHost.background]
     *  (single daemon thread — see the class doc's threading contract), so
     *  it stays in commit order even though [applyCorrection] that actually
     *  APPLIES a context fix runs later, on the main thread. Reset on
     *  [onFieldStart]: a new field starts no proper-noun run. */
    @Volatile private var casingPrevSignal: Boolean = false

    /** typing-2 — the one [NativeVernacular] instance for the IME's lifetime,
     *  bound to the SAME `clackpad_prefs` file [doLearnedWords]/
     *  [doSaveLearnedWords] read/write (HorizKeebService.kt:1468-1475), so
     *  whichever surface last wrote `learned_words` is always the one both
     *  paths see next. */
    val vern: NativeVernacular = NativeVernacular(
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE),
        // vern-save-on-main-thread-race — the debounced save must mutate
        // [learned]/[store] on the SAME thread [observe] does (see
        // NativeVernacular's own doc); [EngineHost.background] IS that
        // thread (`nativeSuggestExecutor()`), same as every other dictionary
        // touch this engine makes.
        exec = host::background
    )

    // ── Analytics & Trends (docs/ANALYTICS.md) ────────────────────────────────────────────────────────
    // The engine tells the collector what happened at WORD-BOUNDARY rate: a word kept, a spelling fix, a revert, a
    // shortcut. Every call is one small queue add; the collector decides (master switch, word-level, the private-field
    // gate the service handed it at field start) whether anything at all is kept, and swallows its own failures.
    private val analytics: AnalyticsCollector get() = AnalyticsCollector.get(ctx)
    /** The user's own words (personal dictionary + learned vernacular): never labelled "English" by the language guess. */
    @Volatile private var analyticsPersonal: Set<String> = emptySet()
    /** Was the correction now on offer / last applied a spelling fix (not a casing or brand fix)? Read by the revert paths. */
    private var lastFixWasTypo = false

    /** The second language's words that the English dictionary does NOT also have (an overlap such as "in" or "was" is English). */
    @Volatile private var analyticsLang2Only: Set<String> = emptySet()

    /**
     * Rebuilt whenever the dictionary is: the user's own words, and the second-language words that are only that language's.
     * The active dictionary already contains the second language's words (so they are not "typos"), which is why "is it in the
     * dictionary" alone cannot tell English from the second language. Background thread, inside [ensureEngine]'s lock; one pass
     * over the base words per rebuild, nothing per keystroke.
     */
    private fun refreshAnalyticsSets() {
        analyticsPersonal = HashSet<String>(autocorrect.vernacularWords).apply {
            userWords.split(Regex("[^\\p{L}\\p{Nd}'\\-]+")).forEach { if (it.isNotEmpty()) add(it.lowercase()) }
        }
        val l2 = autocorrect.secondLanguageWords
        analyticsLang2Only = if (l2.isEmpty()) emptySet() else {
            val overlap = HashSet<String>()
            for (w in autocorrect.baseWords) if (w in l2) overlap += w
            l2 - overlap
        }
    }

    private fun analyticsLang(word: String): String =
        LangGuess.of(word, { autocorrect.wordSet().contains(it) && it !in analyticsPersonal && it !in analyticsLang2Only }, lang2) { it in analyticsLang2Only }

    /** Analytics is optional: a throw (the collector, the language guess, a dictionary read it triggers) must never cut a commit short. */
    private inline fun analyticsSafe(block: () -> Unit) = Containment.guard(Containment.Feature.ANALYTICS, Unit, block)

    private fun analyticsWord(word: String) = analyticsSafe { analytics.wordTyped(word, analyticsLang(word)) }

    /** The user reverted [to] back to [from]: counted as a reverted spelling fix, never for a casing/brand fix. */
    private fun noteRevert(from: String, to: String) {
        if (!lastFixWasTypo) return
        analyticsSafe {
            analytics.spellingFix(from.lowercase(), to.lowercase(), true)
            analytics.wordReverted(from.lowercase(), to.lowercase())
        }
    }

    /** A suggestion-strip tap typed [word] after [typedPrefixLen] typed letters: a word typed, and keystrokes saved. */
    fun analyticsSuggestionPicked(word: String, typedPrefixLen: Int) {
        analyticsSafe { analytics.suggestionTaken(word, typedPrefixLen) }
        val w = word.trim().lowercase()
        if (w.isNotEmpty()) analyticsWord(w)
    }

    /** Bumped by every edit that is not itself the fresh boundary a background
     *  result is being checked against; a result computed at epoch E is
     *  discarded unless the epoch is still E when it comes back. */
    var epoch: Int = 0
        private set

    /** keyboard.html's `lastAc` (~6853): `{orig, out, at}` of the most recent
     *  autocorrect, for the 4-second backspace-revert window.
     *
     *  [atEpoch] is the position pin keyboard.html gets for free from
     *  `typedBuffer.length===lastAc.bufLen` (vernMaybeRevert, :6861) — "has
     *  ANYTHING edited the field since this correction landed?" — which this
     *  port dropped (lastac-revert-no-position-pin). Without it, case 2 of
     *  [onBackspaceIntercept] (the punctuation-breaker fallback) matches any
     *  LATER, unrelated occurrence of [to] typed after the correction and
     *  reverts THAT one instead — e.g. correct "hte"->"the", type "and the ",
     *  backspace once, and the SECOND "the" gets rewritten back to "hte" and
     *  permanently blacklisted. [epoch] already bumps on every edit that
     *  isn't the fresh boundary itself, so requiring `atEpoch == epoch`
     *  reproduces bufLen's meaning exactly while leaving case 1 (the
     *  pendingChoice fast path, which already covers "nothing typed since")
     *  untouched. */
    data class LastAc(val from: String, val to: String, val atMs: Long, val atEpoch: Int)
    private var lastAc: LastAc? = null
    /** The last correction landed on a word closed by a comma, so what follows it in the field is ", " (the comma and the
     *  space the board adds itself), not the single character every other breaker is. Read by the revert paths. */
    private var acCommaTail: Boolean = false
    /** Test-only seam. */
    internal fun lastAcForTest(): LastAc? = lastAc

    /** keyboard.html's `acChoice` (~4197). See [NativeKeyboardView.PendingChoice]. */
    var pendingChoice: NativeKeyboardView.PendingChoice? = null
        private set

    /** keyboard.html's `dblSpaceMark` (:4243) — item B. Armed by [onSpaceKey]
     *  right after an ordinary (non-double, non-snippet) space commit; cleared
     *  by [onBackspaceIntercept]/[bumpEpoch]-adjacent edit sites per the class
     *  doc's own note on why an explicit clear is only needed for a delete
     *  (everything else naturally changes the watermarked tail anyway). */
    private var dblSpaceMark: String? = null
    /** Test-only seam. */
    internal fun dblSpaceMarkForTest(): String? = dblSpaceMark
    /** Test-only seam — applydict-rebuild-every-field regression. */
    internal fun dictDirtyForTest(): Boolean = dictDirty
    /** Test-only seam — typing-1/item G glide twin: primes [glideAlternatives]
     *  and [lastGlideOut] directly so [onGlideAlternativeTap] can be tested
     *  deterministically, without depending on the real bundled dictionary
     *  producing a particular multi-candidate glide decode. */
    internal fun primeGlideAlternativesForTest(alts: NativeKeyboardView.GlideAlternatives, committedOut: String) {
        glideAlternatives = alts
        lastGlideOut = committedOut
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var baseWordsLoaded = false
    @Volatile private var dictDirty = true
    /** applydict-rebuild-every-field — the exact set of values
     *  [Autocorrect.applyDict] (via [ensureEngine]) actually consumes;
     *  [applyPrefs] only sets [dictDirty] when this changes, rather than on
     *  every field focus regardless. `null` until the first [applyPrefs]
     *  call, so that one always dirties (matching [dictDirty]'s own initial
     *  `true`). */
    private data class DictInputsSignature(
        val acStrength: String,
        val dictPacks: String,
        val userWords: String,
        val noCorrect: String,
        val lang2: String,
        val vernacularOn: Boolean,
        val vernacularPairsOn: Boolean,
    )
    private var lastDictInputs: DictInputsSignature? = null
    private val dictLock = Any()
    private val packCache = HashMap<String, List<String>>()
    // ── typing-4/item A — second-language (code-mixing) word lists ─────────
    /** keyboard.html's `_lang2Cache` (:3815) — code -> word array, fetched
     *  once and kept for the engine's lifetime (same reasoning as
     *  [packCache]: bundled, static assets that nothing ever invalidates). */
    private val lang2Cache = HashMap<String, List<String>>()
    /** The code [lang2Words]/[Autocorrect.secondLanguageWords] are currently
     *  built from, so [syncLang2] only re-reads the asset when [lang2]
     *  actually changed — not on every dirty-dictionary rebuild. Distinct
     *  from [lang2] itself: that field mirrors the PREF (or, mid-gesture,
     *  the value [applyLangSwitch] is switching TO); this one is "what the
     *  loader has actually applied so far". */
    private var lang2Loaded: String? = null
    /** WORDS2 (:3818) — the SAME list fed to [NativeSuggest.Inputs.lang2]
     *  and (as a set, via [Autocorrect.secondLanguageWords]) the
     *  correction/fat-finger shield, so the two can never drift apart again
     *  (item B; this is the "ONE place" [loadLang2Dict] is). */
    private var lang2Words: List<String> = emptyList()

    /**
     * Re-read every pref this engine honours. Called from `onFieldStart` (via
     * [HorizKeebService]) — the same "there is no SharedPreferences listener,
     * settings land at the next field focus" discipline every other native
     * surface here already follows. Marks the dictionary dirty; [applyDict]
     * itself only ever runs later, lazily, on the background thread, at the
     * next word boundary (item J) — never inline here.
     */
    fun applyPrefs(p: SharedPreferences) {
        autocorrectOn = p.getBoolean("autocorrect_on", true)
        acStrength = p.getString("ac_strength", "balanced") ?: "balanced"
        userWords = p.getString("user_words", "") ?: ""
        noCorrect = p.getString("no_correct", "") ?: ""
        // "My corrections": one small JSON read per field start, parsed only when it changed; the suggest thread reads the map.
        val rawRules = p.getString(UserCorrections.KEY, "") ?: ""
        if (rawRules != userCorrectionsRaw) {
            userCorrectionsRaw = rawRules
            autocorrect.userRules = UserCorrections.parse(rawRules)
        }
        dictPacks = KbConfig.dictPacks(p)
        autocap = p.getBoolean("autocap_on", true)
        dblSpaceOn = p.getBoolean("dblspace_on", true)
        autoPairOn = p.getBoolean("auto_pair", true)
        speechEcho = p.getString("speech_echo", "off") ?: "off"
        swipeAcross = p.getString("swipe_across", "glide") ?: "glide"
        // glide-wire — a hidden escape hatch back to the keyboard.html-parity decoder (no Settings row).
        glideLegacyDecoder = p.getBoolean("glide_legacy_decoder", false)
        lang2 = p.getString("lang2", "off") ?: "off"
        // typing-2/item D — CFG.vernacular/CFG.vernPairs (KbConfig.kt:426,430).
        vern.enabled = p.getBoolean("vernacular_on", true)
        vern.pairsEnabled = p.getBoolean("vernacular_pairs_on", true)
        // stage3/item E/F — keyboard.html:8918/9044/9074's own CFG reads.
        inlineCalcOn = p.getBoolean("inline_calc", true)
        listContinueOn = p.getBoolean("list_continue", true)
        autoIndentOn = p.getBoolean("auto_indent", true)
        // round7/items5-6 — own prefs, deliberately not gated by
        // autocorrect_on (see the field declarations' own doc).
        fixCasingOn = p.getBoolean("fix_casing", true)
        microslopOn = p.getBoolean("microslop", false)
        snippets = parseSnippets(p.getString("snippets", "") ?: "")
        prefsRef = p
        // applydict-rebuild-every-field — applyPrefs runs on EVERY field
        // focus (onFieldStart), but [Autocorrect.applyDict] only ever
        // actually consumes these seven values; unconditionally dirtying the
        // dictionary here rebuilt three fresh 119k-entry collections at the
        // first keystroke of every single field, even across fields in the
        // SAME app with byte-identical prefs. Only dirty when one of
        // applyDict's real inputs actually changed since the last call.
        val dictInputs = DictInputsSignature(acStrength, dictPacks, userWords, noCorrect, lang2, vern.enabled, vern.pairsEnabled)
        if (dictInputs != lastDictInputs) {
            dictDirty = true
            lastDictInputs = dictInputs
        }
    }

    /** A new field (or a restart of the same one) got focus. [capsRequest] is what the field asks to
     *  auto-capitalise ([FieldCaps.requestFor]); [code] marks a code/terminal app and [rawText] an e-mail / web
     *  address / filter field, where nothing is corrected or re-cased. [noSuggestionsOnly] marks a field that is
     *  never-learn only because the app set `TYPE_TEXT_FLAG_NO_SUGGESTIONS` (see [contractionsOnlyField]): nothing is
     *  learned there and no dictionary correction is made, but a contraction is still restored. */
    fun onFieldStart(
        pkg: String, neverLearn: Boolean, priv: Boolean, capsRequest: Int = FieldCaps.DEFAULT, code: Boolean = false,
        rawText: Boolean = false, noSuggestionsOnly: Boolean = false,
    ) {
        fieldCapsRequest = capsRequest and FieldCaps.MASK
        currentPkg = pkg
        neverLearnField = neverLearn
        privateMode = priv
        // only meaningful for a field that is never-learn BECAUSE of the flag: a private field never gets the exemption
        contractionsOnlyField = noSuggestionsOnly && neverLearn && !priv
        codeField = code
        rawTextField = rawText
        lastAc = null
        dblSpaceMark = null   // keyboard.html:9828's own field-reset
        casingPrevSignal = false   // round7/item5 — a new field starts no proper-noun run
        invalidateInFlight()
        // typing-2/item D — vernLang()/setFieldApp/setFieldSensitive
        // (:6733/6739/6941): scoped to NEVER-LEARN, not private mode alone
        // (RISK 7). [NativeVernacular.rebind] is a cheap in-memory rebuild,
        // but only once [ensureEngine]'s one-time [NativeVernacular.load]
        // has actually parsed the persisted store; before that, everything
        // below is a no-op field assignment that [onWordFinalised]'s own
        // first [ensureEngine] call picks up when it loads.
        //
        // vern-rebind-without-flush — [rebind] REPLACES the live maps from
        // [store], so a field/app switch inside the still-pending
        // [NativeVernacular.SAVE_DEBOUNCE_MS] window would silently discard
        // whatever this field just taught vernObserve, exactly like
        // keyboard.html's setFieldApp (:6941) flushes FIRST for. Route the
        // whole flush-then-rebind (plus the field assignments, so they land
        // on the same thread in the same order setFieldApp uses) through
        // [EngineHost.background] — [applyLangSwitch] already gets this
        // right for the lang-switch case; this is the field/app-switch twin.
        val newLang = if (lang2 != "off") lang2 else "en"
        if (baseWordsLoaded) {
            host.background {
                vern.flushAndSave()
                vern.lang = newLang
                vern.app = pkg
                vern.sensitive = neverLearn
                vern.rebind()
            }
        } else {
            vern.lang = newLang
            vern.app = pkg
            vern.sensitive = neverLearn
        }
    }

    /** The caret moved to a new spot WITHOUT going through any of this
     *  engine's own edit paths — [HorizKeebService.onUpdateSelection]'s
     *  external-move branch calls this alongside its existing
     *  `nativeView?.onCursorMovedExternally`/`nativeLandscapeView?.
     *  onCursorMovedExternally` (the VIEW's own local prefix/tail reset).
     *  Parallel to [onFieldStart], but LIGHTER: the field itself hasn't
     *  changed — only the caret's position in it has — so [currentPkg]/
     *  [neverLearnField]/[privateMode] and the [vern] rebind stay exactly
     *  as they are; only the state that is a POSITION's, not the field's,
     *  gets dropped.
     *
     *  caret-move-corruption — before this method existed, NOTHING on this
     *  engine ever reacted to an external caret move: [pendingChoice],
     *  [lastAc], [epoch] and [glideAlternatives] (via [invalidateInFlight])
     *  and [dblSpaceMark] all survived a jump to a different spot in the
     *  field completely untouched. [onBackspaceIntercept]/[revertChoice]
     *  could then misapply a correction or revert recorded at the OLD
     *  caret position to whatever now sits at the NEW one — e.g. autocorrect
     *  lands "I'll" mid-word, the user taps the caret elsewhere and keeps
     *  typing, and the stale [pendingChoice]/[lastAc] fast path rewrites
     *  text at the new spot instead ("wI'll" instead of "will"). [lastAc]/
     *  [dblSpaceMark] get the exact same explicit `null` [onFieldStart]
     *  already gives them for the same reason; [invalidateInFlight] is the
     *  one call that also bumps [epoch] and clears [pendingChoice]/
     *  [glideAlternatives] WITH notify, so the chip/row actually disappears
     *  from the view too, exactly as a fresh word boundary already does. */
    fun onCaretMovedExternally() {
        lastAc = null
        dblSpaceMark = null
        invalidateInFlight()
    }

    /**
     * typing-2/vern-ownership — the spacebar pause/resume gesture
     * (HorizKeebService's own `performGestureAction("pause_vernacular")`)
     * toggles pause through THIS engine's live [vern] binding, the single
     * place [onWordFinalised]/[candidates]/[applyDict] all read pause state
     * from, rather than writing [prefs] straight via
     * [VernacularStore.togglePause] and separately telling this engine to
     * reload afterwards (that used to be this method's whole job, under the
     * name `refreshVernPause` — deleted, since routing the write itself
     * through [vern] makes the reload unnecessary: there is no second copy of
     * the flag left to fall out of sync, and therefore no window where a
     * correction running on this same thread could read a stale one).
     *
     * vern-pause-second-writer — [ToolsHost.toggleVernPause] (the real
     * [HorizKeebService] implementation, behind the Tools tab's own
     * Pause/Resume button) is the SECOND caller of this exact method, for the
     * exact same reason: that button used to write [VernacularStore.
     * togglePause]/persist straight to prefs itself, a second writer this
     * method's whole existence was meant to make unnecessary. See that
     * override's own doc for the call-site side of the fix.
     *
     * [ensureEngine] runs first to guarantee [vern] has actually loaded its
     * store from prefs at least once this session — toggling before that
     * would mutate the fresh, empty [NativeVernacular] built at construction,
     * and the debounced save [NativeVernacular.togglePauseHere] schedules
     * would then persist that near-empty bucket over whatever the user
     * learned in earlier sessions. [ensureEngine] is idempotent and cheap
     * after its first real call, so paying for it here — a rare, deliberate
     * gesture, not a hot path — is the same trade every other engine entry
     * point ([onWordFinalised], [candidates], [onGlide]…) already makes.
     *
     * Background thread only, same contract as every other [vern] touch (see
     * that class's own threading doc) — the caller hops onto
     * `nativeSuggestExecutor()` itself before calling this, exactly as it
     * used to for the deleted `refreshVernPause`.
     */
    fun toggleVernPauseHere(): Boolean {
        ensureEngine()
        return vern.togglePauseHere()
    }

    /** A printable character reached the field. keyboard.html:9266 — "typing
     *  on closes the pending-choice window" — plus the generic staleness bump
     *  every edit that isn't the boundary itself needs (RISK 6). */
    fun onCharTyped(ch: String) = invalidateInFlight()

    /** The generic epoch bump for every OTHER host-side edit that isn't a
     *  fresh word boundary and isn't itself routed through this engine yet
     *  this stage (the ordinary, non-intercepted backspace; Enter; a picked
     *  suggestion) — mirrors keyboard.html's own acChoice=null at
     *  onCursorContext (9240) and the unconditional acChoice=null at the top
     *  of doDeleteBack (9284) once its own fast path doesn't apply. */
    fun bumpEpoch() = invalidateInFlight()

    /** item B — keyboard.html:9305's own `dblSpaceMark=null` ("a delete is
     *  not the user just pressed space"), reached ONLY on the genuine,
     *  non-intercepted backspace path (never from [onBackspaceIntercept]'s
     *  own two fast paths, which the JS's doDeleteBack never reaches this
     *  line from either — see [onBackspaceIntercept]'s own note). Called
     *  from the host's `onBackspace()`, alongside [bumpEpoch]. */
    fun onOrdinaryBackspace() { dblSpaceMark = null }

    private fun invalidateInFlight() {
        epoch++
        clearPendingChoice(notify = true)
        // typing-1/item G — keyboard.html pairs `acChoice=null;glideChoice=
        // null;` at every one of these call sites (typing on: 8865/9266,
        // cursor moved: 9240); [glideAlternatives] gets the same treatment
        // [pendingChoice] does just above.
        clearGlideAlternatives(notify = true)
    }

    private fun clearPendingChoice(notify: Boolean) {
        if (pendingChoice == null) return
        pendingChoice = null
        if (notify) host.setPendingChoice(null)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Lazy dictionary build (item B/C) — background thread only, idempotent.
    // ─────────────────────────────────────────────────────────────────────

    /**
     * First-use build of [NativeSuggest.words] + [Autocorrect.applyDict].
     * NEVER call from the main thread and never from a field-start hook —
     * only from the first word boundary of a session (item B). Re-applies
     * the dictionary (still on THIS thread) whenever [applyPrefs] has marked
     * it dirty, but never rebuilds [Autocorrect.baseWords] itself twice — the
     * ~6MB word list is the one shared, immutable copy for the process
     * lifetime (RISK 5).
     */
    private fun ensureEngine() {
        if (baseWordsLoaded && !dictDirty) return
        synchronized(dictLock) {
            if (!baseWordsLoaded) {
                autocorrect.baseWords = NativeSuggest.words(ctx)
                // round 19 — the curated typo map, the chat-register words and the loan words / foreign names are tiny static assets read once
                // beside the dictionary; the bigram table is the corrector's (weak) context signal.
                autocorrect.extraTypos = loadTypoMap()
                autocorrect.protectedWords = loadWordList("chat_words_en.txt") + loadWordList("loan_words_en.txt")
                autocorrect.followersOf = { prev -> NativeSuggest.bigramFollowers(ctx, prev) }
                // typing-2/item A — vernLoad(): once per process lifetime,
                // same split as the JS's own vernLoad (once)/vernRebind
                // (every field). [onFieldStart] already set lang/app/
                // sensitive before this ever runs (RISK 7).
                vern.load()
                baseWordsLoaded = true
            }
            if (dictDirty) {
                // Cleared BEFORE the inputs are read, not after: [applyPrefs] runs on another thread and may mark the
                // dictionary dirty again while this build is under way (a language picked just as a prewarm build
                // runs); clearing at the end would swallow that mark and leave the old second language in place.
                dictDirty = false
                try {
                    autocorrect.acStrength = acStrength
                    autocorrect.dictPacks = dictPacks
                    autocorrect.userWords = userWords
                    autocorrect.noCorrect = noCorrect
                    autocorrect.packSource = loadPacks(dictPacks)
                    // typing-4/item B — WORDS2/WORDS2_SET, kept in lockstep by
                    // going through the ONE loader (syncLang2/loadLang2Dict)
                    // rather than setting [Autocorrect.secondLanguageWords]
                    // directly here — see that method's own header on the JS
                    // bug (setWords2) this mirrors the fix for.
                    syncLang2()
                    // typing-2/item F — vernPromoted() joins the suggestion pool
                    // AND shields autocorrect from touching it (Autocorrect.
                    // applyDict's own NO_CORRECT union, matching keyboard.html's
                    // applyDict, ~7148).
                    autocorrect.vernacularWords = vern.promoted()
                    autocorrect.vernacularActive = !vern.appOff()
                    autocorrect.applyDict()
                    vern.wordSet = autocorrect.wordSet()   // item B — one shared index, never a second
                    refreshAnalyticsSets()
                } catch (t: Throwable) {
                    dictDirty = true
                    throw t
                }
            }
        }
    }

    /** round 19 — assets/typo_map_en.txt: `typo<TAB>fix` per line, `#` comments. Missing/corrupt = empty. */
    private fun loadTypoMap(): Map<String, String> = runCatching {
        val text = ctx.assets.open("typo_map_en.txt").use { it.readBytes().toString(Charsets.UTF_8) }
        val m = LinkedHashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val typo = line.substring(0, tab).trim()
            val fix = line.substring(tab + 1).trim()
            if (typo.isNotEmpty() && fix.isNotEmpty() && typo != fix) m[typo] = fix
        }
        m
    }.getOrDefault(emptyMap())

    /** round 19 — a one-word-per-line asset (`#` comments), lower-cased. Missing/corrupt = empty. */
    private fun loadWordList(name: String): Set<String> = runCatching {
        val text = ctx.assets.open(name).use { it.readBytes().toString(Charsets.UTF_8) }
        text.lineSequence().map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toHashSet()
    }.getOrDefault(emptySet())

    /**
     * typing-4/item A/B — loads `dicts/lang_$code.json` (a bundled JSON
     * array of high-frequency function words — hi has 80, es 64, fr 86, de
     * 78; these are NOT full lexicons, just enough that a code-mixed word is
     * recognised as real rather than flagged a typo, matching keyboard.html's
     * own comment at :3790-3800) the first time [lang2] names a code this
     * process hasn't fetched yet, caching per-code like [loadPacks]; "off" or
     * an unrecognised code degrades to an empty list, same as
     * `fetchDictJson`'s own catch-everything contract (:3808-3811) — never
     * throws, never leaves the previous language's words stuck in place.
     * Background thread only (called from inside [ensureEngine]'s lock, or
     * from [applyLangSwitch] which shares that same contract).
     */
    private fun syncLang2() {
        if (lang2 == lang2Loaded) return
        val code = lang2
        val words = if (code == "off" || code !in LANG2_CODES) {
            emptyList()
        } else {
            lang2Cache.getOrPut(code) {
                runCatching {
                    val text = ctx.assets.open("dicts/lang_$code.json").use { it.readBytes().toString(Charsets.UTF_8) }
                    val arr = org.json.JSONArray(text)
                    (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
                }.getOrDefault(emptyList())
            }
        }
        lang2Words = words
        // item B's second consumer, fed from the SAME list right here so the
        // two can never disagree again (this is precisely the drift the JS's
        // own setWords2 doc — keyboard.html:3820-3827 — was written to stop).
        autocorrect.secondLanguageWords = words.toHashSet()
        lang2Loaded = code
    }

    /**
     * typing-4/item E — langSwitch's dictionary-side effects, everything
     * AFTER the pref write (keyboard.html:7027-7036): flush the OLD
     * language's vernacular buckets BEFORE the key changes (7027 — otherwise
     * the very next word's count lands in the NEW language's bucket), point
     * every lang2-aware field at [newLang2], (re)load its dictionary, rebind
     * the vernacular layer onto the new bucket, then rebuild the active
     * dictionary so both the correction shield and the suggestion pool pick
     * up the switch immediately rather than at the next word boundary.
     * Background thread only — call via [EngineHost.background], same
     * contract as [ensureEngine]. [HorizKeebService] calls this AFTER it has
     * already written the `lang2` pref (`doSetLang2`), so a process death
     * mid-switch leaves the persisted pref and the in-memory engine
     * disagreeing for at most one field focus, never the reverse (a pref
     * that names a language whose buckets were never flushed).
     */
    fun applyLangSwitch(newLang2: String) {
        ensureEngine()
        vern.flushAndSave()
        lang2 = newLang2
        vern.lang = if (newLang2 != "off") newLang2 else "en"
        vern.rebind()
        syncLang2()
        refreshAnalyticsSets()
        autocorrect.vernacularWords = vern.promoted()
        autocorrect.vernacularActive = !vern.appOff()
        autocorrect.applyDict()
        vern.wordSet = autocorrect.wordSet()
    }

    /** typing-2/item A — keyboard.html's promotion side effect inside
     *  vernObserve (n===VERN_PROMOTE, ~6925): re-run applyDict() so the word
     *  joins BOTH the suggestion pool and the correction shield, then flash
     *  once. Background thread only (mutates [Autocorrect]'s derived state);
     *  the flash itself is posted to the main thread. */
    private fun applyVernPromotion(obs: NativeVernacular.Observation) {
        if (!obs.learned || obs.promotedNow == null) return
        autocorrect.vernacularWords = vern.promoted()
        autocorrect.vernacularActive = !vern.appOff()
        autocorrect.applyDict()
        vern.wordSet = autocorrect.wordSet()
        val w = obs.promotedNow
        host.main { host.flash("Learned “$w”") }
    }

    /** item C — assets/dicts/pack_$name.json, a plain JSON array of words,
     *  loaded once per pack name and cached for the engine's lifetime (packs
     *  are static bundled assets — nothing ever invalidates a cached one). */
    private fun loadPacks(csv: String): Map<String, List<String>> {
        val names = Autocorrect.splitCsv(csv)
        for (n in names) {
            if (packCache.containsKey(n)) continue
            packCache[n] = runCatching {
                val text = ctx.assets.open("dicts/pack_$n.json").use { it.readBytes().toString(Charsets.UTF_8) }
                val arr = org.json.JSONArray(text)
                (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
            }.getOrDefault(emptyList())
        }
        return packCache
    }

    // ─────────────────────────────────────────────────────────────────────
    // The boundary (item D/E/F) — keyboard.html:9381-9383's own order:
    // `const vw=curWord; autocorrectWord(); speakWordEcho(); acObserveBoundary(vw); fixLoneI();`
    // ─────────────────────────────────────────────────────────────────────

    /**
     * A word just closed. [word] is always lowercase (WordPrefixRules.append
     * — see its own kdoc); [breaker] is the single character/string that
     * closed it (a space, one punctuation mark, or "\n" for Enter).
     *
     * RISK 12 — the previous pending choice is cleared FIRST, unconditionally,
     * before anything else about this boundary is decided (keyboard.html:7157;
     * this is exactly the ordering bug acObserveBoundary's own kdoc at 6847
     * documents: run the correction exactly once per boundary and never wipe a
     * choice AFTER computing a new one).
     */
    fun onWordFinalised(word: String, breaker: String) {
        clearPendingChoice(notify = true)
        clearGlideAlternatives(notify = true)   // keyboard.html:7157's own paired clear
        // speakWordEcho (5263) — gated on speech_echo=="word", and never in a
        // private field: what is typed there must not be said out loud.
        if (speechEcho == "word" && !privateMode) host.speak(word)
        // vernObserve's own gates (6897) map onto neverLearnField (fieldSensitive),
        // not privateMode alone (RISK 7) — but this method also blocks the
        // CORRECTION path on privateMode, which is at least as strict as the
        // JS ever requires (never LESS strict), so both flags gating entry
        // here together is deliberate, not a privacy shortcut.
        // round 22 fix-up — a field that asked for NO SUGGESTIONS (and is not private for any other reason) is the one
        // never-learn field that gets past this gate, for the contraction rules alone: [contractionsOnly] below.
        if (privateMode || (neverLearnField && !contractionsOnlyField)) return
        val contractionsOnly = neverLearnField
        // item E's gate is for the CORRECTION attempt only — unlike stage 1,
        // vernObserve must still run when the word survives for ANY reason,
        // including autocorrect being off entirely (autocorrectWord's own
        // `!CFG.autocorrect` early return leaves curWord unchanged, so
        // acObserveBoundary(vw) still calls vernObserve(vw) — keyboard.html
        // ~7156-7157/9381-9383). Only the ATTEMPT is gated below.
        val eligibleForCorrection = autocorrectOn && !verbatimField && word.length >= 2 && SIMPLE_LOWER.matches(word)
        // round7/items5-6 — NEW behaviour, independent of [autocorrectOn]
        // (own prefs; see the field declarations' own doc). Only the CHEAP
        // shape gate lives out here (matches [eligibleForCorrection] exactly
        // — no dictionary/set reads on the calling thread; see the class
        // doc's threading contract). The never-correct honouring
        // [Autocorrect.fixFor] gives typo fixes at its own top is
        // reproduced below, INSIDE [host.background], once [ensureEngine]
        // has run (RISK: without it, reverting "USA" once would do nothing
        // — the chip-revert path adds the ORIGINAL typed text to these exact
        // sets, see [revertChoice]).
        val eligibleForCasing = !verbatimField && !contractionsOnly && word.length >= 2 && SIMPLE_LOWER.matches(word)
        // round 19 — `i'm` typed in lower case: the pronoun is always a capital. Round 22 fix-up: a contraction fix, so it
        // does not ask the Auto-capitalise switch either (that switch decides the lone "i" and the sentence capital; `im` has
        // always become `I’m` with it off, and `i'm` is the same word with its apostrophe typed).
        val lowerIContraction = !verbatimField && LOWER_I_CONTRACTION.matches(word)
        // round 22 — the board splits a word at the apostrophe it types (the long press, the symbols layer), so a typed "i'm"
        // reaches this method as "i" and then "m". In a field that asked for no capitals the lone "i" was left as typed (a
        // capitalisation, [FieldCaps.fixesLoneI]) and nothing ever looked at the suffix, so "im" became "I'm" and "i'm" stayed
        // "i'm". The suffix closes a contraction: it is read as the token it completes, "i'm", when the field shows a lower-case
        // "i" and an apostrophe right before it. A contraction fix is not a capitalisation of the field, so the field's own
        // request is not asked, and neither is the Auto-capitalise switch ([lowerIContraction]); the never-correct list and
        // glued tokens still are.
        val iSuffixMayFire = !verbatimField && word in I_CONTRACTION_SUFFIX
        val myEpoch = epoch
        // round 19 — how the word was typed (case), whether it opens a sentence, the word before it and whether it
        // is glued to a URL / e-mail / handle / path / number. ONE read of the text before the caret, at word-boundary
        // rate, only for a word one of the three paths below can act on (typo / apostrophe, casing table and Microslop,
        // lower-case `i'm`); the prediction path already reads the same window on every keystroke. A read that does not
        // end with the word just typed (an app that lags behind commitText) degrades to the exact-match maps:
        // [applyCorrection] would drop an edit-distance fix over such text anyway.
        val casingMayFire = eligibleForCasing && (fixCasingOn || microslopOn)
        val before = if (eligibleForCorrection || casingMayFire || lowerIContraction || iSuffixMayFire) host.textBeforeCursor(CTX_WINDOW) else ""
        // The board types a comma, then a space of its own (autoSpaceComma, NativeKeyboardView.commit), THEN reports the
        // word: the field ends ", " here, not ",". Treat the pair as the breaker, or no word followed by a comma is ever
        // corrected (the text would not match what [applyCorrection] expects) and the context is lost.
        val tail = if (breaker == "," && before.endsWith(", ")) ", " else breaker
        val splitI = if (iSuffixMayFire) loneIBeforeApostrophe(before, word, tail) else null
        val token = if (splitI != null) splitI + word else word
        val expectSuffix = token + tail
        val wordCtx: WordCtx? = if (before.isNotEmpty()) WordCtx.parse(before, token, tail) else null
        // A token glued to a longer one (`#sarah`, `@mike`, `mike@work.com`, `/home/john/docs`, `t.co/abc`, `john2024`) is not
        // a word to re-case or to correct: the casing path honours the same flag the typo path does.
        val gluedToken = wordCtx?.joined == true
        host.background {
            ensureEngine()
            var fix: String? = null
            var kind = FixKind.TYPO
            val casingBlocked = eligibleForCasing &&
                (autocorrect.noCorrectWords().contains(word) || autocorrect.sessionNoCorrect.contains(word))
            val casingOk = eligibleForCasing && !casingBlocked && !gluedToken
            // round7/item6 — Microslop checked first: it has no eligibility
            // gate at all ("in any casing"), so nothing else should get a
            // chance to touch "microsoft" first.
            // Not when the word may be the start of an address ("microsoft.com",
            // "microsoft@..."): what follows is not typed yet, so any character
            // that can continue one leaves it as typed.
            if (casingOk && microslopOn && breaker.none { it in ADDRESS_CHARS }) {
                casingRules.microslopFor(word)?.let { fix = it; kind = FixKind.MICROSLOP }
            }
            // round7/item5 — casing table, checked BEFORE the typo-fix path
            // below: a curated acronym/proper noun must never fall through
            // to edit-distance correction instead (e.g. "claude" is one
            // adjacent-key edit from the real dictionary word "clause" —
            // without this ordering, ordinary typo autocorrect would win
            // and mangle it before this code ever saw it).
            if (fix == null && casingOk && fixCasingOn) {
                casingRules.casingFixFor(word, casingPrevSignal)?.let { fix = it; kind = FixKind.CASING }
            }
            // Feeds the NEXT word's context check — lexical table membership
            // only (see [CasingRules]' own doc on why), so this is safe to
            // compute regardless of whether a fix actually applied above.
            if (casingOk) casingPrevSignal = casingRules.isCasingEntry(word)
            // round 19 — "i'm" / "i'll" / "i've" / "i'd" typed in lower case. A verbatim capitalisation, so it travels
            // the CASING path (shape-gated, never-correct honoured) rather than the typo path.
            if (fix == null && (lowerIContraction || splitI != null) && !gluedToken && !autocorrect.isProtected(token)) {
                ContractionPolicy.capitaliseI(token)?.let { fix = it; kind = FixKind.CASING }
            }
            if (fix == null && eligibleForCorrection) {
                // round 19 — ONE entry point: [Autocorrect.fixFor] applies the shields (never-correct list,
                // reverted fixes, vernacular, second language, URL/handle/number tokens, names and acronyms), then
                // the context-aware apostrophe rules ([ContractionPolicy]: `dont` always, `ill` only after "and",
                // "think" or at a sentence start ...), then the typo maps, then the noisy channel. It replaces the
                // context-free [ContractionRules] table, which ignored the never-correct list altogether.
                //
                // round 22 fix-up — in a field that asked for no suggestions only the contraction half of it runs
                // ([Autocorrect.contractionFor]: same shields, no typo map, no noisy channel).
                fix = runCatching {
                    if (contractionsOnly) autocorrect.contractionFor(word, wordCtx ?: WordCtx.NONE)
                    else if (wordCtx != null) autocorrect.fixFor(word, wordCtx)
                    else autocorrect.fixFor(word, WordCtx.NONE, allowEdit = false)
                }.getOrNull()
                if (fix == word) fix = null
            }
            if (fix.isNullOrEmpty()) {
                // acObserveBoundary(vw) (~6847): the word survived untouched
                // — a confirmed non-typo, the ONLY case vernObserve ever runs. Never in a no-suggestions field: that is
                // still a never-learn one.
                if (!contractionsOnly) {
                    analyticsWord(word)
                    applyVernPromotion(vern.observe(word))
                }
                return@background
            }
            host.main { applyCorrection(myEpoch, word, tail, expectSuffix, fix!!, kind) }
        }
    }

    /**
     * round 22 — the lower-case "i" and the apostrophe the user typed (as typed: `'` or `’`) right before the word [suffix]
     * that ends [before] (followed by [tail]), e.g. `i'` for "so i'm ", or null when the field does not read that way:
     * the "i" must stand alone (nothing letter-like, a digit or an apostrophe in front of it), so `bi'm` and `@i'm` are not
     * the pronoun and a capital `I'` needs no fix.
     */
    private fun loneIBeforeApostrophe(before: String, suffix: String, tail: String): String? {
        val end = before.length - tail.length - suffix.length
        if (end < 2) return null
        val apostrophe = before[end - 1]
        if ((apostrophe != '\'' && apostrophe != '’') || before[end - 2] != 'i') return null
        if (end >= 3) {
            val c = before[end - 3]
            if (c.isLetterOrDigit() || c == '\'' || c == '’') return null
        }
        return before.substring(end - 2, end)
    }

    /** round7/items5-6 — which of the three independent replace paths
     *  produced [applyCorrection]'s `fix`, since each re-cases the result
     *  differently: TYPO re-derives allCap/leadCap from what the user
     *  actually typed (existing behaviour); CASING applies the canonical
     *  text verbatim but ONLY when the typed shape is eligible (see
     *  [CasingRules.isEligibleShape]) — a deliberately-cased word is left
     *  alone entirely; MICROSLOP applies verbatim with no shape gate at all. */
    private enum class FixKind { TYPO, CASING, MICROSLOP }

    /** Characters that can carry a word on into a web, e-mail or file address. */
    private val ADDRESS_CHARS = "./@:-_\\#&=?%+~"

    /**
     * Main thread, item F. Guarded by BOTH [epoch] and a re-read of
     * `textBeforeCursor` — the case-insensitive comparison is deliberate: the
     * field carries the REAL typed case ("Teh "/"TEH ") while [word] is always
     * lowercase, so an exact-case compare would reject the very common
     * "sentence-start" and ALL-CAPS cases this correction is supposed to
     * handle. [orig], recovered from that same re-read, carries the real case
     * — [item E]'s allCap/leadCap rule reads it from there, not from a second
     * `prefixLeadCap()` round trip, because this read already has to happen
     * for the staleness guard and reflects the WHOLE word's case, not just
     * its first character.
     *
     * [breaker] is what closed the word as it sits in the field: one character,
     * or ", " for a comma plus the space the board adds itself (see
     * [onWordFinalised]); [expectSuffix] is `word + breaker`.
     */
    private fun applyCorrection(myEpoch: Int, word: String, breaker: String, expectSuffix: String, fix: String, kind: FixKind = FixKind.TYPO) {
        // Either guard below can decide the correction must NOT be applied
        // (a stale epoch, or the field no longer holding the expected
        // suffix — the user backspaced or the host edited underneath us).
        // Both are native-only failure modes with no JS equivalent (the
        // synchronous JS never has this async gap), and neither is the
        // "word survived untouched" case onWordFinalised's vernObserve rule
        // covers — the caret probe below existing at all proves the field
        // is no longer in the state we typed [word] into, so vernObserve
        // must NOT fire here: doing so would teach the personal vernacular
        // the very typo the correction was trying to fix. Just bail.
        if (myEpoch != epoch) { analyticsWord(word); return }
        val probe = host.textBeforeCursor(expectSuffix.length)
        if (!probe.equals(expectSuffix, ignoreCase = true)) { analyticsWord(word); return }
        val orig = probe.substring(0, probe.length - breaker.length)
        // round7/item5 — "never when they cased it deliberately": this is
        // the one gate that needs the REAL typed case, so it can only be
        // checked here, after the re-read above, never back in
        // [onWordFinalised] (background thread, [word] already lowercased).
        // A candidate CASING fix that fails this shape check is dropped
        // entirely — no re-derivation, no partial apply — matching item5's
        // "keeps the sentence capital" rule: leave a deliberately-cased or
        // ALL-CAPS word exactly as the user typed it.
        if (kind == FixKind.CASING && !CasingRules.isEligibleShape(orig)) { analyticsWord(word); return }
        val allCap = orig.length > 1 && orig == orig.uppercase()
        val leadCap = orig.isNotEmpty() && orig[0].isUpperCase()
        val out = when (kind) {
            // round7/items5-6 — the canonical text IS the desired output
            // verbatim (e.g. "Wi-Fi", "iPhone", "Microslop"); re-deriving
            // allCap/leadCap the way a TYPO fix does would corrupt it
            // ("USA".uppercase() is harmless but "iPhone".uppercase() is not).
            FixKind.CASING, FixKind.MICROSLOP -> fix
            FixKind.TYPO -> when {
                allCap -> fix.uppercase()
                leadCap -> fix.replaceFirstChar { it.uppercase() }
                else -> fix
            }
        }
        // round 19 — a "fix" that leaves the text exactly as typed (a capitalisation of something already
        // capitalised) is not a correction: no edit, no typed-vs-fixed chip, nothing for the user to revert.
        if (out == orig) { analyticsWord(word); return }
        // Analytics: the corrected word is what was typed; only a spelling fix (not casing/brand) is a "mistake".
        lastFixWasTypo = kind == FixKind.TYPO
        if (lastFixWasTypo) analyticsSafe { analytics.spellingFix(orig.lowercase(), out.lowercase(), false) }
        analyticsWord(out.lowercase())
        // glide-wipes-recovery-ledger — expectSuffix (typo+breaker) is a
        // loss, out+breaker is the corrected keyboard-authored text; see
        // EditOp.Replace's own doc.
        host.apply(listOf(EditOp.Replace(expectSuffix.length, out + breaker, authored = out + breaker, lossBefore = expectSuffix.length)))
        host.feedback("autocorrect")
        host.setWordState("", out + breaker)
        // item B — a space-breaker correction rewrites the tail the view had
        // already armed [dblSpaceMark] against (keyboard.html never needs this
        // because typedBuffer IS the single mutable mirror; this port keeps a
        // separate watermark, so it must be re-armed to the CORRECTED tail or
        // a race between "type word, space, space-again fast" and the
        // background correction lands would silently drop a legitimate
        // double-space).
        if (breaker == " ") dblSpaceMark = (out + breaker).takeLast(DBLSP_TAIL)
        lastAc = LastAc(orig, out, System.currentTimeMillis(), epoch)
        acCommaTail = breaker == ", "
        val choice = NativeKeyboardView.PendingChoice(orig, out)
        pendingChoice = choice
        host.setPendingChoice(choice)
        // typing-1/item G — defensive twin of [commitGlide]'s own clear:
        // these two ribbon states are meant to be mutually exclusive (see
        // [GlideAlternatives]' own doc), and this correction landed
        // asynchronously — a glide the user fired in the meantime could
        // still be showing its own alternatives row.
        clearGlideAlternatives(notify = true)
    }

    // ─────────────────────────────────────────────────────────────────────
    // The chip pair (item G/H) + the backspace fast path (item I).
    // ─────────────────────────────────────────────────────────────────────

    /** Port of acceptAcChoice(which) — keyboard.html:7190-7213. [keepTyped]
     *  true == 'orig' (grey chip — revert), false == 'fix' (violet chip —
     *  already committed, just close the choice). */
    fun onPendingChoiceTap(keepTyped: Boolean) {
        val pc = pendingChoice ?: return
        if (!keepTyped) {
            clearPendingChoice(notify = true)
            host.feedback("suggest")
            return
        }
        revertChoice(pc)
    }

    /**
     * What follows the corrected word [to] in the field: a single space (the usual case), ", " (a word closed by a comma,
     * after the board's own auto-space; only when the last correction was such a one, see [acCommaTail]), or "" when the
     * field is exactly [to] and nothing else. Null when the text moved on since, i.e. there is nothing to revert.
     */
    private fun tailAfter(to: String): String? {
        val probe = host.textBeforeCursor(to.length + 2)
        return when {
            acCommaTail && probe.endsWith("$to, ") -> ", "
            probe.endsWith("$to ") -> " "
            probe == to -> ""
            else -> null
        }
    }

    /**
     * keyboard.html:7198-7213 exactly: a re-read decides whether the field
     * still carries `to+' '` (hadSpace) or is exactly `to` (a field that was
     * only ever this one word); anything else means "text moved on since"
     * (7199) and this is a no-op past clearing the choice. On a real revert:
     * one batch edit, learn the word into both [Autocorrect.sessionNoCorrect]
     * (this session only) and the persistent `no_correct` pref
     * ([EngineHost.addNeverCorrectWord]), then the brief "noted" (green) flash
     * for [NOTED_CLEAR_MS] before the choice clears itself.
     */
    private fun revertChoice(pc: NativeKeyboardView.PendingChoice) {
        val tail = tailAfter(pc.to)
        if (tail == null) {
            clearPendingChoice(notify = true)
            return
        }
        val removeLen = pc.to.length + tail.length
        val restore = pc.from + tail
        host.apply(listOf(EditOp.Replace(removeLen, restore)))
        val w = pc.from.lowercase()
        autocorrect.sessionNoCorrect.add(w)
        host.addNeverCorrectWord(w)
        host.feedback("del")
        host.setWordState(if (tail.isNotEmpty()) "" else w, restore)
        epoch++
        noteRevert(pc.from, pc.to)
        val noted = pc.copy(picked = true)
        pendingChoice = noted
        host.setPendingChoice(noted)
        mainHandler.postDelayed({
            val cur = pendingChoice
            if (cur != null && cur.picked && cur.to == noted.to && cur.from == noted.from) {
                pendingChoice = null
                host.setPendingChoice(null)
            }
        }, NOTED_CLEAR_MS)
        observeRevertedWordHard(w)
    }

    /**
     * typing-2/item A — vernMaybeRevert's "learn it hard" double call
     * (keyboard.html:6876-6877): the user just told us this exact fix was
     * wrong, so the word AS TYPED is recorded TWICE — once as the real word
     * boundary (pairs with whatever preceded it), once as a pure count bump
     * (`trackPair=false`, so a self-pair is never fabricated). Both calls —
     * and the promotion side effect either one may trigger — run on the
     * background executor, same as every other [NativeVernacular] touch;
     * the text edit itself has already landed synchronously on the caller's
     * thread by the time this is scheduled.
     */
    private fun observeRevertedWordHard(word: String) {
        host.background {
            ensureEngine()
            val obs1 = vern.observe(word, trackPair = true)
            val obs2 = vern.observe(word, trackPair = false)
            applyVernPromotion(if (obs2.promotedNow != null) obs2 else obs1)
        }
    }

    /**
     * keyboard.html's doDeleteBack acChoice fast path (~9281-9284) PLUS
     * vernMaybeRevert (~6860-6879), folded into one host-called intercept
     * since native calls this BEFORE the backspace it may replace (unlike the
     * JS, which runs vernMaybeRevert AFTER an ordinary single-char delete —
     * see this method's own inline notes for how the two orderings reach the
     * same external behaviour). Returns true iff it fully handled the press —
     * the caller must then skip BOTH `onBackspace()` and `noteBackspace()`.
     */
    fun onBackspaceIntercept(): Boolean {
        val pc = pendingChoice
        if (pc != null) {
            if (tailAfter(pc.to) != null) {
                revertChoice(pc)
                return true
            }
            // 7199's own "text moved on since" — the choice is stale the
            // instant this read disagrees with it, whether or not the plain
            // backspace goes on to do anything else.
            clearPendingChoice(notify = true)
        }
        // A glide just committed and nothing has edited since: one press takes the whole word and its auto-space
        // back and brings the alternatives row up for a different pick (otherwise it falls through unchanged).
        val gu = glideUndo
        if (gu != null && gu.epoch == epoch && lastGlideTrail == " " && lastGlideOut == gu.word) {
            val len = gu.lead.length + gu.word.length + 1
            if (host.textBeforeCursor(len) == "${gu.lead}${gu.word} ") {
                host.apply(listOf(EditOp.Replace(len, "", lossBefore = len)))
                host.feedback("del")
                host.setWordState("", host.textBeforeCursor(POST_EDIT_TAIL_READ))
                dblSpaceMark = null
                glideUndo = null
                epoch++
                glideDeletedEpoch = epoch
                val alts = glideAlternatives
                if (alts != null) {
                    glideDeleted = true
                    host.setGlideAlternatives(alts)
                }
                return true
            }
        }
        // item A — keyboard.html:9291-9301: an auto-paired bracket/quote with
        // nothing typed between its two halves backspaces as ONE unit. Checked
        // SECOND (after the acChoice fast path, before the lastAc/vernMaybeRevert
        // fallback below), matching doDeleteBack's own order; this path does
        // NOT touch [dblSpaceMark] (the JS's own `dblSpaceMark=null` at 9305
        // sits further down, only on the ORDINARY delete fallthrough neither of
        // these two fast paths ever reaches).
        if (autoPairOn) {
            val before = host.textBeforeCursor(1)
            // enginehost-reads-private-field — [EngineHost.textAfterCursor]
            // itself returns "" for a private field now; see
            // [handleAutoPairKey]'s doc for why this used to be a second,
            // redundant `if (privateMode)` copy here.
            val after = host.textAfterCursor(1)
            if (AutoPair.shouldBackspaceRemoveEmptyPair(true, before, after)) {
                host.apply(listOf(EditOp.DeleteAround(1, 1)))
                host.feedback("del")
                host.setWordState("", host.textBeforeCursor(POST_EDIT_TAIL_READ))
                epoch++
                return true
            }
        }
        val la = lastAc ?: return false
        if (System.currentTimeMillis() - la.atMs > REVERT_WINDOW_MS) { lastAc = null; return false }
        // lastac-revert-no-position-pin — the position pin keyboard.html
        // gets for free from `typedBuffer.length===lastAc.bufLen`
        // (vernMaybeRevert, :6861): nothing may have edited the field since
        // THIS correction landed. Without it, a LATER, unrelated occurrence
        // of `la.to` (typed after the correction, e.g. a re-typed "the")
        // matches the probe below just as well and gets reverted instead —
        // see [LastAc.atEpoch]'s own doc. [epoch] already bumps on every
        // such edit, so this reproduces bufLen's check exactly.
        if (la.atEpoch != epoch) { lastAc = null; return false }
        // The JS reaches vernMaybeRevert AFTER an ordinary backspace has
        // already deleted exactly one character (the trailing breaker) — by
        // the time it runs, the buffer ends bare in `lastAc.out`. This method
        // runs BEFORE any deletion, so it reads one character further back:
        // either the breaker still sits right before the caret (consumesBreaker)
        // or the field is short enough that `to` alone is everything before it
        // (exact, e.g. nothing was ever typed after the correction at all).
        val probe = host.textBeforeCursor(la.to.length + 1)
        val consumesBreaker = probe.length == la.to.length + 1 && probe.startsWith(la.to)
        val exact = probe == la.to
        if (!consumesBreaker && !exact) return false
        val removeLen = if (consumesBreaker) la.to.length + 1 else la.to.length
        host.apply(listOf(EditOp.Replace(removeLen, la.from)))
        val w = la.from.lowercase()
        autocorrect.sessionNoCorrect.add(w)
        host.addNeverCorrectWord(w)
        host.feedback("del")
        host.flash("Restored “${la.from}”")
        host.setWordState(w, la.from)
        lastAc = null
        epoch++
        noteRevert(la.from, la.to)
        observeRevertedWordHard(w)
        return true
    }

    // ─────────────────────────────────────────────────────────────────────
    // stage3/item A — auto-pair veto point for a bracket/quote/closer key.
    // ─────────────────────────────────────────────────────────────────────

    /** item A — AutoPair.autoPairHandle, run by the host BEFORE the char
     *  would otherwise commit via onChar (keyboard.html pressKey's isPunc/
     *  isSym/alt branches, ~8955-8971/9021-9027/9034, all of which call
     *  autoPairHandle before ever calling bridge.commitText for the SAME
     *  character). [textBefore] is the view's own tail mirror — no IPC on
     *  that side; this triggers the ONE new field read the stage brief
     *  calls for, a single getTextAfterCursor(1,0) via [EngineHost.
     *  textAfterCursor] — which returns "" for a private field ON ITS OWN
     *  now (enginehost-reads-private-field: [EngineHost.textBeforeCursor]/
     *  [textAfterCursor] carry the P2.1 gate directly, mirroring
     *  AndroidBridge's identical guard, so this is the ONE gate rather than
     *  a second copy re-checking [privateMode] here) — per AutoPair.kt's own
     *  header note. Returns true iff [host] fully applied the result — the
     *  caller must then skip its own onChar commit for this key (the view's
     *  OWN tail bookkeeping is unaffected either way — see
     *  NativeKeyboardView.commit's own note on why every consumed outcome
     *  still ends with `tail+ch`). */
    fun handleAutoPairKey(ch: Char, textBefore: String): Boolean {
        if (!autoPairOn) return false
        val after = host.textAfterCursor(1)
        val result = AutoPair.autoPairHandle(ch, true, textBefore, after)
        if (!result.consumed) return false
        val ops = buildList<EditOp> {
            result.commitText?.let { add(EditOp.Commit(it)) }
            result.moveCursorBy?.let { add(EditOp.MoveCursor(it)) }
        }
        host.apply(ops)
        invalidateInFlight()   // 9266 — "typing on closes the pending-choice window"
        return true
    }

    // ─────────────────────────────────────────────────────────────────────
    // stage3/item B/E — the SPACE key (snippet expansion, then double-space)
    // and the ENTER key (list-continue, then auto-indent).
    // ─────────────────────────────────────────────────────────────────────

    /**
     * keyboard.html's onFn 'space' branch (9355-9403). Checks snippet
     * expansion FIRST (matchSnippet/expandSnippetValue, 9320-9345), then the
     * double-space→period transform (item B) — in that order, matching the
     * JS exactly. [prefix]/[tail] are the view's own mirrors (no IPC on the
     * view's side); this reads [EngineHost.textBeforeCursor] itself, ONCE,
     * ONLY when the double-space watermark already matches (word-boundary
     * rate). Returns true iff [host] fully handled the SPACE press — the
     * caller must then skip its OWN ordinary space commit (and, for the
     * snippet branch, its own fixLoneI/onWordFinalised entirely — matches
     * the JS, which never reaches autocorrectWord for a shortcut; see
     * [applySnippet]'s own doc).
     */
    fun onSpaceKey(prefix: String, tail: String): Boolean {
        clearPendingChoice(notify = true)   // 9266 — typing on closes the window
        val snip = matchSnippet(tail)
        if (snip != null) { applySnippet(snip, tail); return true }
        if (prefix.isNotEmpty()) return false   // a genuine word boundary — caller finalises it normally
        if (verbatimField) return false   // an address, a password or code is left exactly as typed: "  " stays two spaces
        if (!dblSpaceOn || dblSpaceMark == null || dblSpaceMark != tail.takeLast(DBLSP_TAIL)) return false
        val dsSrc = host.textBeforeCursor(2).ifEmpty { tail.takeLast(2) }
        if (!DOUBLE_SPACE_RE.containsMatchIn(dsSrc)) return false
        host.apply(listOf(EditOp.Replace(1, ". ")))
        host.feedback("action")
        // Re-seed from whichever source was actually tested — keyboard.html's
        // own note (9394-9397): if the mirror had drifted (no trailing space
        // of its own) re-seed from dsSrc instead of mangling it further.
        val base = if (tail.isNotEmpty() && tail.last().isWhitespace()) tail else dsSrc
        host.setWordState("", (base.trimEnd() + ". ").takeLast(POST_EDIT_TAIL_READ))
        dblSpaceMark = null
        epoch++
        return true
    }

    /** Arms [dblSpaceMark] right after an ORDINARY (non-double, non-snippet)
     *  space commit — keyboard.html:9402. [tail] is the view's OWN mirror,
     *  already including the space just committed (see the SPACE key's own
     *  fireKey branch, called only when [onSpaceKey] returned false). */
    fun onPlainSpaceCommitted(tail: String) {
        if (dblSpaceOn) dblSpaceMark = tail.takeLast(DBLSP_TAIL)
    }

    /** Port of the onFn 'space' snippet branch (keyboard.html:9356-9372).
     *  Deletes the shortcut [snip].k and commits its (possibly {date}/
     *  {time}/{clipboard}/{cursor}-expanded) value plus a trailing space,
     *  moving the caret back to a single {cursor} marker if present. */
    private fun applySnippet(snip: Snippet, tail: String) {
        val expanded = expandSnippetValue(snip.v)
        val cursorAt = expanded.indexOf("{cursor}")
        val finalText = if (cursorAt >= 0) expanded.replace("{cursor}", "") else expanded
        val ops = buildList<EditOp> {
            add(EditOp.Replace(snip.k.length, "$finalText "))
            if (cursorAt >= 0) {
                val afterLen = (finalText.length - cursorAt) + 1
                if (afterLen != 0) add(EditOp.MoveCursor(-afterLen))
            }
        }
        host.apply(ops)
        host.feedback("action")
        analyticsSafe { analytics.snippet(snip.k) }
        // The caret may now sit INSIDE finalText (a {cursor} marker moved it
        // back) — the tail mirror must only carry what precedes it, not the
        // whole expansion.
        val newTailSuffix = if (cursorAt >= 0) finalText.substring(0, cursorAt) else "$finalText "
        host.setWordState("", (tail.dropLast(snip.k.length) + newTailSuffix).takeLast(POST_EDIT_TAIL_READ))
        dblSpaceMark = null   // a snippet commit must not leave a stale arm
        epoch++
    }

    /**
     * keyboard.html's onFn ENTER branch, list/indent portion (9427-9428):
     * handleListContinue (9043-9066) then handleAutoIndent (9073-9086), in
     * that order, BEFORE the ordinary word-boundary/pressEnter path. Reads
     * `textBeforeCursor(220)` once (Enter-boundary rate). Returns true iff
     * one of them fully handled the press — the caller must then skip its
     * OWN fixLoneI/onEnter/onWordFinalised/reset entirely (matches the JS:
     * neither helper ever runs autocorrectWord for the word mid-flight when
     * Enter was pressed — each JS function returns before ever reaching
     * that code).
     */
    fun onEnterKey(): Boolean {
        if (!listContinueOn && !autoIndentOn) return false
        clearPendingChoice(notify = true)
        val before = host.textBeforeCursor(220)
        val line = before.substringAfterLast('\n')
        if (listContinueOn) {
            LIST_BULLET_RE.find(line)?.let { m ->
                val g = m.groupValues   // [1]=indent [2]=bullet [3]=sp [4]=rest
                applyListContinue(g[1].length + g[2].length + g[3].length, g[4], "${g[1]}${g[2]} ")
                return true
            }
            LIST_NUM_RE.find(line)?.let { m ->
                val g = m.groupValues   // [1]=indent [2]=num [3]=delim [4]=sp [5]=rest
                val next = (g[2].toIntOrNull() ?: 0) + 1
                applyListContinue(g[1].length + g[2].length + g[3].length + g[4].length, g[5], "${g[1]}$next${g[3]} ")
                return true
            }
        }
        if (autoIndentOn) {
            var indent = LEADING_WS_RE.find(line)?.groupValues?.get(1) ?: ""
            val lastCh = line.trimEnd().lastOrNull()
            if (lastCh == '{' || lastCh == '[' || lastCh == '(') indent += "  "
            if (indent.isNotEmpty()) {
                host.apply(listOf(EditOp.Commit("\n$indent")))
                host.setWordState("", indent)
                epoch++
                return true
            }
        }
        return false
    }

    private fun applyListContinue(markerLen: Int, rest: String, marker: String) {
        if (rest.isBlank()) {
            host.apply(listOf(EditOp.DeleteAround(markerLen, 0)))
            host.setWordState("", host.textBeforeCursor(POST_EDIT_TAIL_READ))
        } else {
            host.apply(listOf(EditOp.Commit("\n$marker")))
            host.setWordState("", marker)
        }
        epoch++
    }

    // ─────────────────────────────────────────────────────────────────────
    // stage3/item F — inline calculator, keyboard.html:8890-8935.
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Port of `maybeEvalCalc` (8918-8935), fired by the host right after a
     * "=" commits via ANY punctuation/symbol/alt-glyph path (the JS gate is
     * only `typedBuffer.endsWith('=')`, not which key produced it — see
     * NativeKeyboardView.commit's own call site). Reads
     * `textBeforeCursor(41)` itself (the JS's own 40-char expression window
     * plus the "=" already committed) rather than the view's own 16-char
     * tail mirror, which is too short for this window.
     */
    fun onCalcTrigger(): Boolean {
        if (!inlineCalcOn) return false
        val before = host.textBeforeCursor(41)
        if (!before.endsWith("=")) return false
        val withoutEq = before.dropLast(1)
        val m = CALC_RAW_RE.find(withoutEq) ?: return false
        val raw = m.groupValues[1]
        val expr = raw.trim()
        if (expr.isEmpty()) return false
        val result = tryUnitConvert(expr) ?: tryMathEval(expr) ?: return false
        val delLen = raw.length + 1
        host.apply(listOf(EditOp.Replace(delLen, "$result ")))
        host.feedback("action")
        host.setWordState("", "$result ".takeLast(POST_EDIT_TAIL_READ))
        epoch++
        return true
    }

    /** Port of `tryUnitConvert(expr)` (8897-8907). */
    private fun tryUnitConvert(expr: String): String? {
        val m = UNIT_CONVERT_RE.find(expr) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        val from = m.groupValues[2].lowercase()
        val to = m.groupValues[3].lowercase()
        if (from == "c" && to == "f") return String.format(java.util.Locale.US, "%.1f°F", v * 9 / 5 + 32)
        if (from == "f" && to == "c") return String.format(java.util.Locale.US, "%.1f°C", (v - 32) * 5 / 9)
        val u = CALC_UNITS[from] ?: return null
        if (u.first != to) return null
        val out = Math.round(v * u.second * 100) / 100.0
        return jsNumberToString(out) + " " + to
    }

    /** Port of `tryMathEval(expr)` (8908-8917) — a real recursive-descent
     *  evaluator over the SAME whitelist the JS pre-checks before it ever
     *  reaches `Function()`, never an eval-by-string. */
    private fun tryMathEval(expr: String): String? {
        if (!CALC_WHITELIST_RE.matches(expr) || !CALC_HAS_DIGIT_RE.containsMatchIn(expr)) return null
        val result = SafeMathEval.eval(expr) ?: return null
        if (result.isNaN() || result.isInfinite()) return null
        val rounded = Math.round(result * 1e6) / 1e6
        return jsNumberToString(rounded)
    }

    /** `String(number)` for the plain doubles this calculator ever produces:
     *  Kotlin's `Double.toString()` always keeps a decimal point ("4.0")
     *  where JS's `String(4)` does not ("4") — everything else about both
     *  languages' shortest-round-trip decimal formatting already agrees for
     *  values already rounded to 6 (unit-convert: 2) decimal places. */
    private fun jsNumberToString(d: Double): String {
        val s = d.toString()
        return if (s.endsWith(".0")) s.dropLast(2) else s
    }

    // ─────────────────────────────────────────────────────────────────────
    // typing-2/item F — the real candidate pipeline: refreshSugg
    // (:5006-5100)/suggestWords (:5306-5344), assembled onto
    // NativeSuggest.suggest's Inputs layering. Background thread only.
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Up to 12 candidates for [prefix] (empty means the REST-state branch —
     * item F step 2), best first; [leadCap] re-cases the WHOLE list the same
     * way [HorizKeebService.onPrefixChanged] always has (item8-d), and [allCaps] (round 22 fix-up: a CAP_CHARACTERS field or the
     * caps lock, where the keys type every letter as a capital) makes every letter of every entry one, so a tapped completion
     * reads like the keys did ("HEL" -> "HELLO", not "Hello"). Dispatches
     * to the background executor and posts the result back via [onResult] on
     * the main thread — callers do not need their own generation guard for
     * dictionary work, only for which prefix the reply still matches (see
     * that call site's own `nativeSuggestGen`).
     */
    fun candidates(prefix: String, leadCap: Boolean, allCaps: Boolean = false, right: String = "", onResult: (List<String>) -> Unit) {
        val p = prefsRef
        // round 29 — the caret is INSIDE a word (letters on both sides): the unit is the whole token, left + right, never the
        // half before the caret ([midWordCandidates]). [right] is empty on every ordinary keystroke, which keeps the path below
        // exactly what it was (no extra read, no extra work).
        if (right.isNotEmpty() && prefix.isNotEmpty()) {
            val before = host.textBeforeCursor(CONTEXT_READ)
            val leftRaw = if (before.length >= prefix.length) before.substring(before.length - prefix.length) else prefix
            val ctxText = stripTypedPrefix(before, prefix)
            val atFieldStart = before.length < CONTEXT_READ
            host.background {
                ensureEngine()
                val out = runCatching { midWordCandidates(leftRaw, right, p, ctxText, atFieldStart, leadCap, allCaps) }.getOrDefault(emptyList())
                host.main { onResult(out) }
            }
            return
        }
        // 5a — CFG.aiPredict (keyboard.html:4457) is defined in the JS but
        // never actually consumed anywhere in keyboard.html (grepped: the
        // flag exists, `suggestWords`/refreshSugg never read it) — there is
        // no JS augmentation logic to port byte-for-byte here. This is a
        // genuinely native-only addition, scoped deliberately narrow to what
        // the flag's own comment promises ("AI next-word augmentation"): the
        // REST state only (nothing typed yet — a true "what comes next"
        // prediction, not a mid-word completion, which suggestWords already
        // owns), gated behind the exact same privacy checks [onWordFinalised]
        // already applies to a correction attempt.
        val aiOn = (p?.getBoolean("ai_predict", true) ?: true) &&
            prefix.isEmpty() && !privateMode && !neverLearnField
        // round7/item1 — the previous word for pair/bigram prediction must
        // come from the REAL field text, not [vern.lastWord]'s own tracked
        // state: that field only updates on a SURVIVED word boundary
        // ([NativeVernacular.observe]'s own trackPair path), so it goes
        // stale the moment autocorrect rewrites the last word or the user
        // simply moves the caret somewhere it never saw. Read HERE, on
        // whatever thread called [candidates] (main, per
        // [EngineHost.textBeforeCursor]'s own "main thread only" contract —
        // exactly like the [host.main] wrapped [EngineHost.aiPredict] call
        // below already has to), BEFORE handing off to [host.background].
        //
        // round 19 — the half-typed word is stripped before the previous word is read. Until now the "previous
        // word" of a one-letter prefix was the prefix itself (the last run of letters before the caret), so
        // the bigram and the learned word pairs were consulted under "th" and never helped a completion
        // (docs/PREDICTION_BENCHMARK.md finding F2).
        val before = host.textBeforeCursor(CONTEXT_READ)
        val atFieldStart = before.length < CONTEXT_READ
        val ctxText = stripTypedPrefix(before, prefix)
        // round 20 — the "Fix typos" chip's gate rides on THIS read: the host asks
        // VernacularGuard.proofreadWouldChange about the text just typed, so the chip is offered
        // only when tapping it would change something, with no InputConnection round trip of its own.
        host.onProofreadProbe(ctxText, atFieldStart)
        val prevWord = prevWordFromField(ctxText)
        val sentenceStart = prefix.isEmpty() && isSentenceStart(ctxText, atFieldStart)
        host.background {
            ensureEngine()
            val out = runCatching { buildCandidates(prefix.lowercase(), p, prevWord, ctxText, atFieldStart) }.getOrDefault(emptyList())
            val cased = recase(out, leadCap, allCaps)
            // The base list is ALWAYS posted first and immediately — an AI
            // lookup (on-device inference, or a network round trip through
            // RemoteAi) must never hold up or replace the strip the user is
            // already looking at; see EngineHost.aiPredict's own doc.
            host.main { onResult(cased) }
            warmGlideLexicon()
            if (!aiOn) return@background
            // EngineHost.textBeforeCursor's own "main thread only" IPC
            // contract applies here too — [EngineHost.aiPredict] typically
            // needs the live field text, so the CALL itself (not just
            // [onResult]'s own eventual arrival, which may be a genuinely
            // async AI callback on any thread) is made from [host.main].
            host.main {
                host.aiPredict(prefix) { predicted ->
                    val word = predicted?.trim()?.lowercase()?.takeIf { w -> w.isNotEmpty() && w.all { it.isLetter() } }
                        ?: return@aiPredict
                    if (cased.any { it.equals(word, ignoreCase = true) }) return@aiPredict
                    // a sentence start capitalises the whole REST list (see buildCandidates), the AI word too
                    val lead = FieldCaps.glideCase(word, leadCap || sentenceStart, allCaps)
                    // Prepend only — never re-shrink a list the strip already
                    // showed. The base `cased` list here is always the
                    // REST-branch one (aiOn only fires when prefix.isEmpty(),
                    // above), capped at 8 by NativeSuggest.REST, so 1+8=9
                    // items can never need truncating below the 12-cap
                    // [candidates]' own doc promises; take(12) is just the
                    // ceiling, matching keyboard.html:5089's own
                    // prepend-then-recap-to-12 shape for the fat-finger lead
                    // (`cands=[ff].concat(cands).slice(0,12)`) rather than the
                    // 8-cap this used to (wrongly) reuse from the REST branch.
                    val augmented = (listOf(lead) + cased).distinct().take(12)
                    host.main { onResult(augmented) }
                }
            }
        }
    }

    /**
     * round 29 — the strip for a caret INSIDE a word: [leftRaw] (what stands before the caret, as in the field) plus [right]
     * (what stands after it) is ONE token, and every entry replaces all of it. First the token's own fix (`i'm` -> `I'm`, a
     * restored apostrophe, a typo), then the words that continue it; an entry that reads exactly as the field already does is
     * dropped, and a suffix-only fragment (`'m`) is never a candidate because nothing here is built from the half after the
     * caret alone. Same shields as the end-of-word path: nothing in a code / address field, the never-correct list honoured.
     * Background thread only.
     */
    private fun midWordCandidates(
        leftRaw: String, right: String, p: SharedPreferences?, ctxText: String, atFieldStart: Boolean,
        leadCap: Boolean, allCaps: Boolean,
    ): List<String> {
        val tokenRaw = leftRaw + right
        val lower = tokenRaw.lowercase()
        val out = LinkedHashSet<String>()
        if (!verbatimField && !autocorrect.isProtected(lower.replace('’', '\''))) {
            ContractionPolicy.capitaliseI(lower)?.let { out.add(it) }
            if (out.isEmpty() && autocorrectOn && lower.length >= 2 && SIMPLE_LOWER.matches(lower)) {
                val wctx = WordCtx.parse(ctxText + tokenRaw, tokenRaw, "") ?: WordCtx.NONE
                autocorrect.fixFor(lower, wctx)?.takeIf { it != lower }?.let { f ->
                    out.add(if (allCaps || (tokenRaw.length > 1 && tokenRaw == tokenRaw.uppercase())) f.uppercase()
                        else if (tokenRaw[0].isUpperCase()) f.replaceFirstChar { c -> c.uppercase() } else f)
                }
            }
        }
        out.addAll(recase(buildCandidates(lower, p, prevWordFromField(ctxText), ctxText, atFieldStart), leadCap, allCaps))
        return out.filter { it != tokenRaw }.take(12)
    }

    private fun recase(out: List<String>, leadCap: Boolean, allCaps: Boolean = false): List<String> = when {
        allCaps -> out.map { it.uppercase() }
        leadCap -> out.map { it.replaceFirstChar { c -> c.uppercaseChar() } }
        else -> out
    }

    private fun buildCandidates(w: String, p: SharedPreferences?, prevWord: String, ctxText: String, atFieldStart: Boolean): List<String> {
        val model = NativeSuggest.ngramModel(ctx)
        val context = model?.contextOf(ctxText, atFieldStart)
        if (w.isEmpty()) {
            // refreshSugg's REST branch (:5081-5086) EXTENDED (round7/item1
            // — see NativeSuggest.Inputs.bigramLeads' own doc for why): the
            // user's own learned phrasing leads, then the shipped n-gram
            // model's guess (round 19: up to three previous words, a
            // sentence start after . ! ? or a line break), their top-2
            // promoted words kept on screen, own private/sensitive gate
            // already applied by the caller before this is even dispatched
            // (item F's own note).
            val own = if (vern.appOff()) emptyList() else vern.promoted().take(2)
            val pairLeads = vern.pairContinuationsRest(prevWord)
            // only when the model has evidence about this context: for a previous word it never saw, the list
            // stays what it was before round 19 (promoted words first, then the REST starters), because a
            // unigram guess must not outrank what the user's own typing has taught the board
            val modelLeads = if (model != null && context != null && model.knows(context)) modelWords(model, context, "", 8) else emptyList()
            val rest = NativeSuggest.suggest(
                ctx, "", 8,
                NativeSuggest.Inputs(pairLeads = pairLeads, bigramLeads = modelLeads, promoted = own, rest = true),
            )
            // the first word of a sentence is capitalised, as the board's own auto-capitalisation would
            // capitalise it if it were typed (so "I", "Thanks", "The" are the exact strings to tap)
            val sentenceStart = isSentenceStart(ctxText, atFieldStart)
            return if (sentenceStart) rest.map { it.replaceFirstChar { c -> c.uppercaseChar() } } else rest
        }
        val userWordsList = p?.let { NativeSuggest.userWords(it) } ?: emptyList()
        // Layer 2 (:5327-5338) — continuations of the REAL previous word
        // (see [candidates]' own doc for why this is [prevWord], not
        // [vern.lastWord]), top 2, ahead of everything.
        val pairLeads = vern.pairContinuations(prevWord, w, 2)
        // round 19 — the model's completions of [w] given the previous words, best first (it ranks the
        // typed prefix's matches by P(word | context), falling back to the unigram order); ranked above the
        // plain frequency scan, below pairLeads/promoted/userWords (see NativeSuggest.suggest's own doc).
        val modelLeads = if (model != null && context != null) modelWords(model, context, w, 12) else emptyList()
        // vernPromoted() prefix matches (:5311-5317), top 3, next.
        val promotedOwn = if (vern.appOff()) emptyList() else
            vern.promoted().asSequence().filter { it != w && it.startsWith(w) }.take(3).toList()
        // Analytics & Trends > "Use my frequent words": only when the user switched it on (docs/ANALYTICS.md); with it off
        // this is exactly [promotedOwn], so the suggestions and the prediction benchmark are untouched. The user's frequent
        // words travel through the SAME promoted input, after the learned vernacular, within the same cap of three.
        val promotedMatches = if (AnalyticsBoost.isEnabled()) (promotedOwn + AnalyticsBoost.matches(w, 3)).distinct().take(3) else promotedOwn
        // Fat-finger (:5087-5090) — non-destructive, only offered for an
        // UNKNOWN word of some length, never displacing a real completion.
        var closest: String? = null
        if (w.length >= 3 && !autocorrect.wordSet().contains(w) && !autocorrect.secondLanguageWords.contains(w)) {
            closest = autocorrect.fatFingerFix(w)
        }
        val inputs = NativeSuggest.Inputs(
            userWords = userWordsList,
            pairLeads = pairLeads,
            promoted = promotedMatches,
            lang2 = lang2Words,   // typing-4/item B — the second consumer [syncLang2] feeds
            closest = closest,
            rest = false,
            bigramLeads = modelLeads,
            modelComplete = model != null && modelLeads.size < 12,
        )
        return NativeSuggest.suggest(ctx, w, 12, inputs)
    }

    /**
     * The text before the caret ends a sentence (or the field is empty): the next word starts one. This is the
     * board's own auto-capitalisation rule ([WordPrefixRules.sentenceStartArmed]: terminal punctuation FOLLOWED BY
     * whitespace, or a line break) plus the two cases [NgramModel.contextOf] also reads as a sentence start: an
     * empty field that holds only blanks, and a line break followed by blanks. The strip and the model must agree,
     * or a sentence-start list comes out in the wrong case.
     */
    private fun isSentenceStart(ctxText: String, atFieldStart: Boolean): Boolean =
        (atFieldStart && ctxText.isBlank()) ||
            (ctxText.isNotEmpty() && WordPrefixRules.sentenceStartArmed(ctxText)) ||
            ctxText.takeLastWhile { it.isWhitespace() }.any { it == '\n' || it == '\r' }

    /**
     * round 19 — [NgramModel.rank] turned into display strings: a word the training text mostly writes with a
     * capital (I, I'm, Monday, Tom) and the acronyms and brands of casing_en.txt ("usa" -> "USA") get their
     * canonical spelling, everything else stays as the dictionary has it.
     */
    private fun modelWords(model: NgramModel, context: IntArray, prefix: String, max: Int): List<String> =
        model.rank(context, prefix, max).map { code ->
            val word = model.text(code)
            val canonical = casingRules.casingFixFor(word, false)
            when {
                // a canonical form that changes the letters themselves (wifi -> Wi-Fi) is only offered while
                // what is typed still leads to it: "wi" shows Wi-Fi, "wif" keeps wifi, which the strip's
                // prefix filter would otherwise drop
                canonical != null && canonical.lowercase().startsWith(prefix) -> canonical
                canonical != null -> word
                code >= 0 && model.caseKind(code) == 1 -> word.replaceFirstChar { it.uppercaseChar() }
                else -> word
            }
        }

    /** [before] without the half-typed word [prefix] at its end (the board tracks it lower-cased and the field
     *  may hold a curly apostrophe or capitals), or, if the field does not end in it, without its last run of
     *  letters and apostrophes. */
    private fun stripTypedPrefix(before: String, prefix: String): String {
        if (prefix.isEmpty()) return before
        val n = prefix.length
        if (before.length >= n) {
            val tail = before.substring(before.length - n).replace('\u2019', '\'').replace('\u2018', '\'')
            if (tail.equals(prefix, ignoreCase = true)) return before.substring(0, before.length - n)
        }
        var end = before.length
        while (end > 0 && (before[end - 1].isLetter() || before[end - 1] == '\'' || before[end - 1] == '\u2019')) end--
        return before.substring(0, end)
    }

    /**
     * round7/item1 — the last run of ASCII letters in [before] (real field
     * text up to the caret), lower-cased: the previous WORD for pair/bigram
     * prediction, trimming off whatever breaker/space/punctuation sits
     * between it and the caret (exactly what's there right after a
     * committed word + space). Empty when there's no letter run at all
     * (start of a field, or the caret sits right after punctuation/digits
     * only within the read window).
     */
    private fun prevWordFromField(before: String): String {
        fun isAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'
        fun isApos(c: Char) = c == '\'' || c == '\u2019' || c == '\u2018'
        var end = before.length
        while (end > 0 && !isAsciiLetter(before[end - 1])) end--
        var start = end
        // round 19 — an apostrophe between letters belongs to the word (don't, it's, I'm): the learned word
        // pairs are keyed on those spellings, and splitting at the apostrophe read "don't" as "t"
        while (start > 0 && (isAsciiLetter(before[start - 1]) ||
                (isApos(before[start - 1]) && start > 1 && isAsciiLetter(before[start - 2])))) start--
        return if (end > start) before.substring(start, end).lowercase().replace('\u2019', '\'').replace('\u2018', '\'') else ""
    }

    // ─────────────────────────────────────────────────────────────────────
    // stage3/item C — glide typing, keyboard.html:14638-14865 (decode itself
    // already ported byte-for-byte as GlideDecoder.kt).
    // ─────────────────────────────────────────────────────────────────────

    /** keyboard.html's `lastGlideOut` (:14636) — the last word this engine
     *  actually committed via a glide (auto-typed OR a later alternative
     *  swap), so [onGlideAlternativeTap] knows exactly what to delete before
     *  swapping in a different candidate. */
    private var lastGlideOut: String = ""

    /** The auto-space [commitGlide] put after [lastGlideOut] ("" when whitespace or a closer already followed). */
    private var lastGlideTrail: String = " "

    /** [epoch] range in which only glide commits have happened: [glideChainStart] is the epoch the first glide of
     *  the run was committed at, [glideChainEnd] the epoch right after the latest one. */
    private var glideChainStart: Int = 0
    private var glideChainEnd: Int = -1

    /** The word the latest glide committed with its auto-space, and the [epoch] right after; [onBackspaceIntercept]
     *  uses it to take the whole word back in one press. Null once anything else edits the field. */
    private class GlideUndo(val word: String, val lead: String, val epoch: Int)
    private var glideUndo: GlideUndo? = null

    /** True while the glided word has been taken back by backspace and its alternatives row is still up: a tap then
     *  types the chosen word instead of swapping it. */
    private var glideDeleted: Boolean = false
    private var glideDeletedEpoch: Int = 0

    /**
     * A glide stroke finished (the view has already applied its own
     * deliberateness gate — visited.size>=2 and length/key-width checks —
     * keyboard.html:14843). Decodes on [EngineHost.background] with
     * [Autocorrect.activeWords] (the SAME shared, frequency-ordered list
     * [candidates]/[onWordFinalised] already use — never a second copy) and
     * commits the best candidate on [EngineHost.main], epoch-guarded exactly
     * like [applyCorrection]. When the decoder found more than one
     * candidate, [commitGlide] also arms [glideAlternatives] — the ported
     * `glideChoice` ribbon (renderPendingChoice's glide branch, 7237-7262) —
     * so the user can tap a different word in without it ever touching
     * [Autocorrect.sessionNoCorrect]/[EngineHost.addNeverCorrectWord] (a
     * glide alternative was never "wrong" the way a reverted autocorrect
     * chip was, so it must never poison the dictionary shield).
     */
    fun onGlide(
        visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean = false,
        capsLocked: Boolean = false,
    ) = onGlideStroke(GlideStroke(visited, path, null, centers, keyWidth), capsOn, capsLocked)

    /**
     * glide-wire — main thread. The production decode: [GlideBeamDecoder] over the shared [GlideLexicon] (built
     * once per dictionary identity, off the main thread, see [glideLexicon]) with the n-gram context of the text
     * before the caret, read here on the main thread like [candidates] does. The legacy [GlideDecoder] runs
     * instead when `glide_legacy_decoder` is set, when the lexicon is not ready within [glideLexiconWaitMs]
     * (cold start or a dictionary change), and as the fallback when the beam decoder throws or finds nothing
     * ([GlideDecodeRouter]).
     */
    fun onGlideStroke(stroke: GlideStroke, capsOn: Boolean = false, capsLocked: Boolean = false) {
        val myEpoch = epoch
        val legacyOnly = glideLegacyDecoder
        val before = if (legacyOnly) "" else host.textBeforeCursor(CONTEXT_READ)
        val atFieldStart = before.length < CONTEXT_READ
        host.background {
            ensureEngine()
            val active = autocorrect.activeWords()
            val lexicon = if (legacyOnly) null else runCatching { glideLexicon() }.getOrNull()
            val ctxIds = lexicon?.model?.let { m -> runCatching { m.contextOf(before, atFieldStart) }.getOrNull() }
            val cands = glideRouter.decode(stroke, lexicon, ctxIds, legacyOnly) { st -> legacyGlideDecode(st, active) }
            val best = cands.firstOrNull() ?: return@background
            host.main { commitGlide(myEpoch, best, capsOn, cands, capsLocked) }
        }
    }

    /** The legacy [GlideDecoder], configured as it always was (fresh per stroke, cached tables, no context). */
    private fun legacyGlideDecode(stroke: GlideStroke, active: List<String>): List<String> {
        val tables = glideTablesFor(active)
        val centers = stroke.centers
        val decoder = GlideDecoder(GlideKeyCenters { centers })
        decoder.keyWidth = stroke.keyWidth
        decoder.activeWords = active
        decoder.baseWords = active
        decoder.wordIndex = tables.index
        decoder.wordRank = tables.rank
        return decoder.decode(stroke.visited, stroke.path)
    }

    private val glideRouter = GlideDecodeRouter()

    /** glide-wire — which decoder produced the last glide's words ("beam", "legacy" or "none"). Tests only. */
    internal fun lastGlideSourceForTest(): String = glideRouter.lastSource

    /**
     * glide-wire — background thread only. The [GlideLexicon] for the current [Autocorrect.activeWords] (base
     * dictionary first, then user words, vernacular and packs, which the lexicon treats as personal) and the
     * shipped n-gram model, or null when it is not ready. [GlideLexicon] caches it by the list's identity, so
     * this is a field read on every stroke after the first. When it is not built yet (cold start, or right
     * after the dictionary changed), this waits AT MOST [glideLexiconWaitMs] for the build, which runs on the
     * lexicon's own thread, raised to normal priority while we wait ([GlideLexicon.awaitFor]). It never waits
     * longer: this runs on the single suggestion executor, so every keystroke's suggestion task queued behind
     * the glide would wait too. A null answer makes [GlideDecodeRouter] decode this stroke with the legacy
     * decoder.
     */
    private fun glideLexicon(): GlideLexicon? {
        val active = autocorrect.activeWords()
        return GlideLexicon.awaitFor(active, autocorrect.baseWords.size.coerceAtMost(active.size), NativeSuggest.ngramModel(ctx), glideLexiconWaitMs)
    }

    /** glide-wire — the longest a glide waits on the suggestion executor for a lexicon still being built, ms.
     *  Tests may change it. */
    @Volatile internal var glideLexiconWaitMs: Long = GLIDE_LEXICON_WAIT_MS

    /** glide-wire — tests and the bench only: blocks (no bound) until the glide lexicon for the current
     *  dictionary is built, so a test's first stroke decodes with the beam decoder rather than the cold-start
     *  legacy fallback. Never call this on the suggestion executor. */
    internal fun awaitGlideLexiconForTest(): GlideLexicon {
        ensureEngine()
        val active = autocorrect.activeWords()
        return GlideLexicon.forList(active, autocorrect.baseWords.size.coerceAtMost(active.size), NativeSuggest.ngramModel(ctx))
    }

    /** glide-fix — background thread. KICKS OFF the glide lexicon build ahead of the first glide and returns at
     *  once: the build itself runs on [GlideLexicon]'s own low-priority thread, not on the suggestion executor,
     *  so neither this suggestion task nor the keystrokes queued behind it wait for it (a field read once it is
     *  built). Called at the end of each suggestion task, after its words were posted. Glide only. */
    private fun warmGlideLexicon() {
        if (swipeAcross != "glide" || glideLegacyDecoder) return
        runCatching {
            val active = autocorrect.activeWords()
            GlideLexicon.prewarm(active, autocorrect.baseWords.size.coerceAtMost(active.size), NativeSuggest.ngramModel(ctx))
        }
    }

    /** glide-candidate-hygiene — the two whole-dictionary tables
     *  [GlideDecoder] needs: `firstChar+lastChar` buckets ([GlideGeometry.
     *  buildEndFirstLastIndex]) and the corpus frequency rank
     *  ([GlideGeometry.buildWordRank]). */
    private class GlideTables(val index: Map<String, List<String>>, val rank: Map<String, Int>)

    /** The [GlideTables] built for [glideTablesForList], or null. */
    @Volatile private var glideTables: GlideTables? = null

    /** Identity of the word list [glideTables] was built from. Reference
     *  identity, not equality: [Autocorrect.rebuildActive] hands out a NEW
     *  list object whenever the dictionary actually changes (user words,
     *  vernacular), and comparing 118k strings for equality on every stroke
     *  would cost more than the rebuild it is meant to avoid. */
    @Volatile private var glideTablesForList: List<String>? = null

    /**
     * Background thread. Both tables are one full pass over ~118,708 words —
     * tens of milliseconds and ~10 MB of transient allocation — and the old
     * code rebuilt the bucket index on EVERY stroke, so a user swiping a
     * sentence paid it once per word. Cached against the dictionary's own
     * identity and rebuilt only when [Autocorrect] actually replaces the list.
     */
    private fun glideTablesFor(active: List<String>): GlideTables {
        val cached = glideTables
        if (cached != null && glideTablesForList === active) return cached
        val built = GlideTables(
            GlideGeometry.buildEndFirstLastIndex(active),
            GlideGeometry.buildWordRank(active),
        )
        glideTables = built
        glideTablesForList = active
        return built
    }

    /** Main thread. keyboard.html:14856/14638-14647's own cap+commit rule,
     *  re-derived from one fresh read (this engine has no `typedBuffer` of
     *  its own) — the field's own capitalisation request ([FieldCaps.wants]:
     *  the SAME rule the keys use, so a search / URL / e-mail box's first
     *  glided word stays lower-case, a sentence field capitalises at an
     *  empty field or after terminal punctuation + whitespace, and the
     *  `autocap_on` pref can switch it off but never force it on).
     *  [capsOn] ORs in keyboard.html's `shiftOn||capsLock` half of the SAME
     *  `cap` expression (glide-commit-cap-and-feedback) — this engine only
     *  ever derives cap from the FIELD text otherwise, so tapping SHIFT then
     *  gliding a word mid-sentence used to commit it lowercase. [allCands]
     *  is the decoder's own best-first list; when it holds more than one
     *  candidate this also arms [glideAlternatives] with the SAME [cap]
     *  decision, reused verbatim (never re-derived) by
     *  [onGlideAlternativeTap] later — matches keyboard.html storing `cap`
     *  once into `glideChoice` and commitGlideWord reusing that same closure
     *  value on either call site. */
    private fun commitGlide(myEpoch: Int, word: String, capsOn: Boolean, allCands: List<String> = listOf(word), capsLocked: Boolean = false) {
        // Glide commits must not invalidate each other: a decode captured before an earlier glide landed is still good
        // while nothing BUT glide commits has touched the field since (epoch == glideChainEnd). Any other edit has
        // bumped epoch past it, so only a result captured at the current epoch survives.
        val chained = epoch == glideChainEnd && myEpoch >= glideChainStart && myEpoch <= glideChainEnd
        if (myEpoch != epoch && !chained) return
        if (epoch != glideChainEnd) glideChainStart = epoch
        val before = host.textBeforeCursor(POST_EDIT_TAIL_READ)
        // The user's own "My corrections" rules apply to a glided word like a typed one; the raw decode stays a chip.
        // Gated exactly like a typed word's correction: autocorrect on and not a verbatim (code / raw text) field.
        val cands = if (autocorrectOn && !verbatimField) {
            GlideCommitText.withUserRule(allCands, autocorrect.userRules) { autocorrect.isProtected(it) }
        } else {
            allCands
        }
        val best = cands.firstOrNull() ?: word
        val cap = capsOn || FieldCaps.wants(autocap, fieldCapsRequest, before)
        // Round 22 — a CAP_CHARACTERS field wants EVERY letter a capital (the keys re-arm the one-shot mid-word,
        // [FieldCaps.rearmsMidWord], so typing "hello" there gives "HELLO"); a glided word used to come out "Hello". So does
        // a caps LOCK (round 22 fix-up): the keys type "HELLO" under it, a one-shot shift only the "H".
        val allCaps = capsLocked || FieldCaps.capitalisesEveryLetter(autocap, fieldCapsRequest)
        val out = FieldCaps.glideCase(best, cap, allCaps)
        // A half-typed word (or a previous word with no space) before the caret gets a space first; the auto-space
        // after is left out when whitespace or a closing mark already follows the caret.
        val lead = if (GlideCommitText.needsLeadSpace(before)) " " else ""
        val trail = if (GlideCommitText.needsTrailSpace(host.textAfterCursor(1))) " " else ""
        // glide-wipes-recovery-ledger — a glide-typed word is
        // keyboard-authored; see EditOp.Commit's own doc.
        host.apply(listOf(EditOp.Commit("$lead$out$trail", authored = "$lead$out$trail")))
        analyticsWord(out.lowercase())
        // keyboard.html's own distinct 'swipe' haptic (commitGlideWord,
        // :14647) — this used to fire 'suggest', which feels like a
        // suggestion-strip tap rather than a completed glide.
        host.feedback("swipe")
        host.setWordState("", "$out$trail")
        dblSpaceMark = null
        lastGlideOut = out
        lastGlideTrail = trail
        glideDeleted = false
        epoch++
        glideChainEnd = epoch
        glideUndo = if (trail.isNotEmpty()) GlideUndo(out, lead, epoch) else null
        // typing-1/item G glide twin — a fresh glide always replaces
        // whatever alternatives row a PRIOR glide (or nothing) left showing;
        // an autocorrect pendingChoice, if one was somehow still up, is
        // cleared the same way (defensive — these two ribbon states are
        // meant to be mutually exclusive, see [GlideAlternatives]' own doc).
        clearPendingChoice(notify = true)
        val alts = if (cands.size > 1) {
            NativeKeyboardView.GlideAlternatives(cands.take(4), cap, allCaps)
        } else {
            null
        }
        glideAlternatives = alts
        host.setGlideAlternatives(alts)
    }

    /** keyboard.html's `glideChoice` (:4198), as far as this engine is
     *  concerned. */
    var glideAlternatives: NativeKeyboardView.GlideAlternatives? = null
        private set

    private fun clearGlideAlternatives(notify: Boolean) {
        glideDeleted = false
        if (glideAlternatives == null) return
        glideAlternatives = null
        if (notify) host.setGlideAlternatives(null)
    }

    /**
     * Port of renderPendingChoice's glide-alternative tap handler
     * (keyboard.html:7237-7262's onClick body). [word] is the candidate the
     * VIEW showed on the tapped chip — already resolved through its own
     * display order (see [NativeKeyboardView.GlideAlternatives]'s own doc
     * for why a rendered chip's word isn't always `cands[0]`/`cands[1]`/etc
     * by plain index). Tapping the candidate that's ALREADY committed
     * (`alts.cands[0]`) just dismisses the row — no field edit, no
     * dictionary side effect. Tapping any OTHER candidate re-reads the
     * field (the JS's own `typedBuffer.endsWith(lastGlideOut+' ')` guard,
     * reproduced here as a fresh [EngineHost.textBeforeCursor] probe) and,
     * only if the text hasn't moved on since, swaps the committed word for
     * [word] in ONE batch edit (this port's `Replace`, rather than the JS's
     * own per-char `deleteBack` loop followed by a separate commit — same
     * net effect, one InputConnection round trip instead of several).
     */
    fun onGlideAlternativeTap(word: String) {
        val alts = glideAlternatives ?: return
        val wasDeleted = glideDeleted
        val deletedEpoch = glideDeletedEpoch
        clearGlideAlternatives(notify = true)
        if (wasDeleted) {
            // The word was taken back by backspace: whatever is tapped is typed afresh, if nothing has edited since.
            if (epoch != deletedEpoch) return
            val typed = alts.cased(word)
            // The undo also took the lead space back, so a word that still follows a letter gets it again.
            val lead = if (GlideCommitText.needsLeadSpace(host.textBeforeCursor(POST_EDIT_TAIL_READ))) " " else ""
            host.apply(listOf(EditOp.Commit("$lead$typed$lastGlideTrail", authored = "$lead$typed$lastGlideTrail")))
            host.feedback("swipe")
            host.setWordState("", "$typed$lastGlideTrail")
            dblSpaceMark = null
            lastGlideOut = typed
            epoch++
            return
        }
        if (word == alts.cands.firstOrNull()) {
            host.feedback("suggest")
            return
        }
        val out = lastGlideOut
        if (out.isEmpty()) return
        val trail = lastGlideTrail
        val probe = host.textBeforeCursor(out.length + trail.length)
        if (probe != "$out$trail") return   // text moved on since — no-op past closing the row
        val newOut = alts.cased(word)
        // glide-wipes-recovery-ledger — the previously-committed glide word
        // ("$out ") is a loss, the swapped-in candidate is the newly
        // keyboard-authored text; see EditOp.Replace's own doc.
        host.apply(listOf(EditOp.Replace(out.length + trail.length, "$newOut$trail", authored = "$newOut$trail", lossBefore = out.length + trail.length)))
        host.feedback("swipe")
        host.setWordState("", "$newOut$trail")
        dblSpaceMark = null
        lastGlideOut = newOut
        epoch++
    }

    /** typing-2/item C — onFinishInputView flushes the debounced vernacular
     *  write immediately rather than letting it lapse mid-teardown. No-op
     *  (and safe) if nothing was ever learned this session — see
     *  [NativeVernacular.flushAndSave]'s own doc on why an un-loaded [vern]
     *  must never write. */
    fun flushAndSave() {
        if (baseWordsLoaded) vern.flushAndSave()
    }

    /** onDestroy, beside the existing NativeSuggest.release(). */
    fun release() {
        packCache.clear()
    }
}

/** EditOp — see the interfaces section: everything the engine needs to ask
 *  the host to do, so the engine holds no InputConnection and stays drivable
 *  from a plain Robolectric test with a fake [EngineHost]. */
sealed interface EditOp {
    /** ONE beginBatchEdit: deleteSurroundingText(before,0) then commitText(text,1).
     *
     *  glide-wipes-recovery-ledger — [lossBefore] and [authored] are P8.1
     *  recovery-ledger provenance, opted into per call site: when set,
     *  [HorizKeebService.applyEngineOps] calls `noteBackwardLoss(lossBefore)`
     *  then `noteAuthored(authored)` (same delete-then-commit order the edit
     *  itself just applied) INSTEAD of wiping the ledger with
     *  `clearAuthored()`. [NativeTypingEngine.applyCorrection] is the one
     *  `Replace` user today: [lossBefore] is the typo-plus-breaker text this
     *  op deletes (itself keyboard-authored a moment ago), [authored] is the
     *  corrected word the op commits in its place — mirrors
     *  [HorizKeebService.nativeListener]'s own `onSuggestionPicked` doc
     *  ("the replaced prefix is a loss, the picked word is authored").
     *  Defaulting both to "no provenance" keeps every OTHER `Replace` caller
     *  (auto-pair-both-halves-delete via [DeleteAround], chip-revert via
     *  [onPendingChoiceTap]/[onBackspaceIntercept]) on the old clearAuthored()
     *  behaviour unchanged — those ops still don't carry lengths this funnel
     *  needs; see [HorizKeebService.applyEngineOps]'s own doc header. */
    data class Replace(val before: Int, val text: String, val authored: String? = null, val lossBefore: Int = 0) : EditOp
    /** glide-wipes-recovery-ledger — [authored], when set, is this commit's
     *  own text, fed to `noteAuthored` instead of `clearAuthored()`. A pure
     *  Commit never deletes anything, so there is no matching loss field.
     *  [NativeTypingEngine.commitGlide] is the one caller that sets it (a
     *  glide-typed word is keyboard-authored, same as [HorizKeebService.
     *  nativeListener]'s own `onSuggestionPicked` committed word); every
     *  other `Commit` caller defaults to null and keeps clearing. */
    data class Commit(val text: String, val authored: String? = null) : EditOp
    data class DeleteAround(val before: Int, val after: Int) : EditOp
    data class MoveCursor(val by: Int) : EditOp
}

/** Everything the engine needs from the host. See [NativeTypingEngine]'s own
 *  threading-contract doc for which of these run on which thread. */
interface EngineHost {
    /** Main thread only — an IPC call to the real InputConnection. */
    fun textBeforeCursor(n: Int): String
    fun textAfterCursor(n: Int): String
    /** One batch (`beginBatchEdit`/`endBatchEdit`), applied through
     *  `currentInputConnection` DIRECTLY — never `doCommitText`/
     *  `doCommitPastedText` (P8.1 ledger risk) — then `clearAuthored()`. */
    fun apply(ops: List<EditOp>)
    fun setPendingChoice(c: NativeKeyboardView.PendingChoice?)
    /** typing-1/item G glide twin of [setPendingChoice] — see
     *  [NativeTypingEngine.glideAlternatives]'s own doc. Default no-op so a
     *  host/fake compiled before this method existed keeps working
     *  unchanged (same convention as [clipboardTop]). */
    fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) {}
    fun setWordState(prefix: String, tail: String)
    fun setSuggestions(words: List<String>)
    fun flash(msg: String)
    /** "autocorrect" | "del" | "suggest" | "action" — the same vocabulary
     *  `HorizKeebService.doVibrate` already understands. */
    fun feedback(type: String)
    fun speak(text: String)
    fun addNeverCorrectWord(w: String)
    /** stage3/item E — the top clip-history entry's text, for a snippet's
     *  `{clipboard}` marker (expandSnippetValue, keyboard.html:9337-9342).
     *  Default null: a host with no clipboard history need not implement
     *  this to keep compiling. */
    fun clipboardTop(): String? = null
    /**
     * 5a — CFG.aiPredict's own "AI next-word augmentation (when available)"
     * (keyboard.html:4457's own comment; see [NativeTypingEngine.candidates]'
     * doc for why there's no JS call site to port byte-for-byte). [prefix]
     * is the same lowercase word-so-far [NativeTypingEngine.candidates]
     * received (empty for the REST/next-word state this is scoped to);
     * [onResult] is called with the predicted word (or null/blank for "no
     * prediction") from WHATEVER thread the host's AI backend calls back
     * on — [NativeTypingEngine] hops back onto [main] itself before touching
     * the suggestion list, so a host may call this synchronously, from a
     * background thread, or asynchronously from its own callback with no
     * extra ceremony. Default no-op (never predicts) so a host/fake
     * compiled before this method existed keeps working unchanged.
     */
    fun aiPredict(prefix: String, onResult: (String?) -> Unit) { onResult(null) }
    /**
     * round 20 — the tail of the field the engine just read for prediction ([recent], the half-typed word
     * already removed; [atFieldStart] true when the field is shorter than the read window), offered to the host
     * so it can decide whether the strip's "Fix typos" chip has anything to fix
     * ([VernacularGuard.proofreadWouldChange]) WITHOUT a second InputConnection read per keystroke. Main thread,
     * called once per [NativeTypingEngine.candidates]. Default no-op so a host/fake compiled before this existed
     * keeps working unchanged.
     */
    fun onProofreadProbe(recent: String, atFieldStart: Boolean) {}
    /** Runs [block] on the engine's background executor
     *  (`nativeSuggestExecutor()`). */
    fun background(block: () -> Unit)
    /** Runs [block] on the main thread (`handler.post`). */
    fun main(block: () -> Unit)
}

/**
 * A minimal recursive-descent arithmetic evaluator over `+ - * / ( )` and
 * decimal literals — the Kotlin replacement for `Function('"use strict";
 * return ('+expr+')')()` (keyboard.html:8913). Standard JS operator
 * precedence (unary +/-, then * and / left-to-right, then + and - left-to-
 * right, parens innermost); arithmetic itself runs on [Double], so division
 * semantics (x/0.0 == Infinity, 0.0/0.0 == NaN) already match JS's IEEE-754
 * doubles without any special-casing. Never touches an interpreter/eval —
 * malformed input simply fails to parse and returns null, exactly like a
 * `Function()` SyntaxError would be caught and turned into `null` by
 * `tryMathEval`'s own try/catch.
 */
private object SafeMathEval {
    fun eval(expr: String): Double? = runCatching {
        val p = Parser(expr)
        val v = p.parseExpr()
        p.skipWs()
        if (p.pos != expr.length) null else v
    }.getOrNull()

    private class Parser(val s: String) {
        var pos = 0
        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        fun peek(): Char? { skipWs(); return s.getOrNull(pos) }
        fun parseExpr(): Double {
            var v = parseTerm()
            while (true) {
                when (peek()) {
                    '+' -> { pos++; v += parseTerm() }
                    '-' -> { pos++; v -= parseTerm() }
                    else -> return v
                }
            }
        }
        fun parseTerm(): Double {
            var v = parseUnary()
            while (true) {
                when (peek()) {
                    '*' -> { pos++; v *= parseUnary() }
                    '/' -> { pos++; v /= parseUnary() }
                    else -> return v
                }
            }
        }
        fun parseUnary(): Double {
            when (peek()) {
                '-' -> { pos++; return -parseUnary() }
                '+' -> { pos++; return parseUnary() }
                else -> return parseAtom()
            }
        }
        fun parseAtom(): Double {
            if (peek() == '(') {
                pos++
                val v = parseExpr()
                skipWs()
                require(peek() == ')') { "expected )" }
                pos++
                return v
            }
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            require(pos > start) { "expected number" }
            return s.substring(start, pos).toDouble()
        }
    }
}
