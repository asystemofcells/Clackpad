package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * The prediction benchmark's typing surface: the PRODUCTION [NativeKeyboardView]
 * (its commit path, [WordPrefixRules], fixLoneI, auto-capitalisation, strip
 * building) driving the PRODUCTION [NativeTypingEngine] ([NativeSuggest],
 * [Autocorrect], [ContractionPolicy], [CasingRules], the real bundled assets),
 * exactly as [HorizKeebService]'s `nativeListener` wires them per keystroke.
 *
 * What is NOT production here, and why (this is the whole list):
 *  - the InputConnection: [field] is a StringBuilder and the listener below applies
 *    commitText / deleteSurroundingText to it. HorizKeebService's listener bodies for
 *    onChar / onBackspace / onFixLoneI / onSuggestionPicked / [EngineHost.apply] do
 *    exactly that plus P8.1 recovery-ledger and macro bookkeeping that has no effect
 *    on text;
 *  - the executors: [EngineHost.background] / [EngineHost.main] queue their blocks
 *    and [drain] runs them (background first, then main, until both are empty) after
 *    every key. In production the suggest thread and the main looper run the same
 *    blocks within a few milliseconds, long before the next human keystroke, so the
 *    settled state after each key is identical; the queues keep production's ORDER
 *    (a correction lands after the key that triggered it, via the main looper, and
 *    the stale-result guard `gen` is the same one HorizKeebService uses);
 *  - features unrelated to prediction/autocorrect are switched off through the same
 *    prefs the app reads: auto-pair, double-space period, inline calc, list
 *    continue, auto indent, vernacular learning, AI next-word. Vernacular learning is
 *    off so that the run measures the SHIPPED static data (a fresh install) and does
 *    not adapt to the held-out text while it is being scored.
 * Private view state that production code reads is read here by reflection
 * (`shiftState`, `suggestions`) so nothing is re-implemented; a missing field fails
 * loudly instead of silently measuring something else.
 */
class PredictionBenchKeyboard(private val ctx: Context) : PredictionBenchMetrics.Surface {

    /** One word-boundary the engine saw, and what (if anything) it did to it. */
    class Event(val word: String, val breaker: String, val idx: Int) {
        var from: String? = null
        var to: String? = null
    }

    val field = StringBuilder()
    val events = ArrayList<Event>()
    /** What [NativeTypingEngine.candidates] last produced (before the view prepends the typed word). */
    var engineList: List<String> = emptyList()
        private set
    /** Index into the unit text of the key being pressed; recorded on every [Event]. */
    var cursorIdx = 0

    /** Per-key wall time in nanoseconds (commit + everything drained), split by key class. */
    val latLetter = LongList()
    val latBoundary = LongList()
    var recordLatency = false

    class LongList {
        private var a = LongArray(1024)
        var size = 0
            private set
        fun add(v: Long) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray(): LongArray = a.copyOf(size)
        fun clear() { size = 0 }
    }

    private val bg = ArrayDeque<() -> Unit>()
    private val mainQ = ArrayDeque<() -> Unit>()
    private var gen = 0

    private val host = object : EngineHost {
        override fun textBeforeCursor(n: Int): String = field.toString().takeLast(n)
        override fun textAfterCursor(n: Int): String = ""
        override fun apply(ops: List<EditOp>) {
            for (op in ops) when (op) {
                is EditOp.Replace -> {
                    if (op.before > 0) field.setLength((field.length - op.before).coerceAtLeast(0))
                    field.append(op.text)
                }
                is EditOp.Commit -> field.append(op.text)
                is EditOp.DeleteAround -> field.setLength((field.length - op.before).coerceAtLeast(0))
                is EditOp.MoveCursor -> {}
            }
        }
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {
            if (c != null && !c.picked) events.lastOrNull()?.let { it.from = c.from; it.to = c.to }
        }
        override fun setWordState(prefix: String, tail: String) { view.setWordState(prefix, tail) }
        override fun setSuggestions(words: List<String>) { view.setSuggestions(words) }
        override fun flash(msg: String) {}
        override fun feedback(type: String) {}
        override fun speak(text: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun background(block: () -> Unit) { bg.addLast(block) }
        override fun main(block: () -> Unit) { mainQ.addLast(block) }
    }

    val prefs: SharedPreferences = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).also { p ->
        p.edit().clear()
            .putBoolean("auto_pair", false).putBoolean("dblspace_on", false)
            .putBoolean("inline_calc", false).putBoolean("list_continue", false).putBoolean("auto_indent", false)
            .putBoolean("vernacular_on", false).putBoolean("vernacular_pairs_on", false)
            .putBoolean("ai_predict", false)
            .putBoolean("microslop", true)   // off by default; the benchmark's recorded settings have it on
            .commit()
    }

    val engine = NativeTypingEngine(ctx, host)
    val view = NativeKeyboardView(ctx)

    private val shiftField = NativeKeyboardView::class.java.getDeclaredField("shiftState").apply { isAccessible = true }
    private val suggestionsField = NativeKeyboardView::class.java.getDeclaredField("suggestions").apply { isAccessible = true }

    /** The strip the user actually sees, as the view built it (typed word prepended, etc.). */
    @Suppress("UNCHECKED_CAST")
    fun displayed(): List<String> = suggestionsField.get(view) as List<String>

    /** True when the next typed letter would come out capitalised (autocap or shift). */
    fun shiftActive(): Boolean = shiftField.getInt(view) != 0

    private val listener = object : NativeKeyboardListener {
        override fun onChar(ch: String) { field.append(ch); engine.onCharTyped(ch) }
        override fun onBackspace() {
            if (field.isNotEmpty()) field.setLength(field.length - 1)
            engine.bumpEpoch(); engine.onOrdinaryBackspace()
        }
        override fun onFixLoneI() {
            if (field.isNotEmpty()) field.setLength(field.length - 1)
            field.append("I")
            engine.bumpEpoch()
        }
        override fun onEnter() { field.append('\n'); engine.bumpEpoch() }
        override fun onSuggestionPicked(word: String, replacing: String) {
            if (replacing.isNotEmpty()) field.setLength((field.length - replacing.length).coerceAtLeast(0))
            field.append(word).append(' ')
            engine.bumpEpoch()
        }
        override fun onWordFinalised(word: String, breaker: String) {
            events.add(Event(word, breaker, cursorIdx))
            engine.onWordFinalised(word, breaker)
        }
        override fun onBackspaceIntercept(): Boolean = engine.onBackspaceIntercept()
        override fun onPendingChoiceTap(keepTyped: Boolean) = engine.onPendingChoiceTap(keepTyped)
        override fun onPrefixChanged(prefix: String) {
            val g = ++gen
            val leadCap = view.prefixLeadCap()
            engine.candidates(prefix, leadCap) { out ->
                if (g == gen) { engineList = out; view.setSuggestions(out) }
            }
        }
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    init {
        engine.applyPrefs(prefs)
        view.applyPrefs(prefs)
        view.listener = listener
    }

    /** Run everything the engine queued for the key just pressed. */
    fun drain() {
        var guard = 0
        while (bg.isNotEmpty() || mainQ.isNotEmpty()) {
            while (bg.isNotEmpty()) bg.removeFirst()()
            while (mainQ.isNotEmpty()) mainQ.removeFirst()()
            check(++guard < 10_000) { "engine task queue did not settle" }
        }
    }

    /** A new field with [before] already in it (the caret is at its end). */
    fun reset(before: String = "") {
        field.setLength(0); field.append(before)
        engine.autocorrect.sessionNoCorrect.clear()
        events.clear()
        engineList = emptyList()
        engine.onFieldStart("com.bench.field", false, false)
        view.onFieldStart(before)
        drain()
    }

    /** Press the key for [c] exactly as the board's fireKey does (letter/punctuation: commit with the
     *  same breaksWord/digit rule; space: commit as a word breaker). [c] is already cased. */
    private fun press(c: Char) {
        val breaks = !c.isLetter() && c != '\''
        val t0 = if (recordLatency) System.nanoTime() else 0L
        view.commitForTest(c.toString(), breaksWord = breaks, digit = c.isDigit())
        drain()
        if (recordLatency) (if (breaks) latBoundary else latLetter).add(System.nanoTime() - t0)
    }

    override fun typeChar(c: Char, idx: Int) { cursorIdx = idx; press(c) }

    /** A lazy typist: letters are typed without shift, so the board's own auto-capitalisation (and
     *  nothing else) decides which come out as capitals. */
    fun typeLazy(c: Char, idx: Int) {
        cursorIdx = idx
        press(if (c.isLetter()) (if (shiftActive()) c.uppercaseChar() else c.lowercaseChar()) else c)
    }

    override fun strip(): List<String> = displayed()

    override fun tap(index: Int) {
        val word = displayed()[index]
        view.acceptSuggestionForTest(word)
        drain()
    }

    override fun backspace() {
        if (!listener.onBackspaceIntercept()) view.backspaceForTest()
        drain()
    }

    override fun text(): String = field.toString()
}
