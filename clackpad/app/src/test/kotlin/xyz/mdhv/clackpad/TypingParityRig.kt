package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.PointF
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import java.util.concurrent.TimeUnit
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLooper

/**
 * One keyboard (portrait [NativeKeyboardView] or landscape
 * [NativeLandscapeKeyboardView]) wired through the REAL [HorizKeebService]
 * `nativeListener` into a REAL EditText-backed InputConnection, driven only by
 * real [MotionEvent]s at the board's own key rects — the same typing script can
 * therefore be run through both boards and the committed text and suggestion
 * strip compared (see [LandscapePortraitTypingParityTest]).
 *
 * Both boards are laid out at design scale 1 (portrait at 1637 px wide,
 * landscape at 3200 px wide) so a key's design-unit rect IS its pixel rect; the
 * test config must be a density-1 qualifier ("w1637dp-h3000dp-mdpi").
 *
 * By default a field is started the way the unit tests of the boards do it, by calling the
 * board's `onFieldStart(realBefore)` directly. Pass a [Field] and the rig instead goes through the
 * REAL service start path — `onCreateInputView()` builds the board, `onStartInputView(info)` seeds it
 * from the field's `inputType` / `imeOptions` (cap flags, password, search ...) exactly as the phone
 * does, and every [fieldStart] is a real field (re)start. That is the path the "search box types
 * capitals" and "password echoed on the strip" bugs lived on, and the direct call cannot see it.
 *
 * The suggestion/autocorrect pipeline is asynchronous (a background executor
 * that posts back to the main looper), so [settle] pumps real time until
 * the text AND strip stop changing.
 */
class TypingRig private constructor(
    val landscape: Boolean,
    seed: (SharedPreferences.Editor) -> Unit,
    private var field: Field? = null,
) {

    /** A focused field as the host app declares it: `EditorInfo.inputType` / `imeOptions`. */
    data class Field(val inputType: Int, val imeOptions: Int = 0, val packageName: String = "com.example.typingparity")

    val service: HorizKeebService
    val edit: EditText
    val prefs: SharedPreferences
    private lateinit var fieldInfo: EditorInfo
    private val portraitView: NativeKeyboardView?
    private val landView: NativeLandscapeKeyboardView?

    /** The [NativeKeyboardView]/[NativeLandscapeKeyboardView] under test, as a View. */
    val view: View get() = (portraitView ?: landView)!!

    /** Everything the HOST pushed to the strip, in the board's own order. */
    val strip: List<String> get() = portraitView?.suggestionsForTest ?: landView!!.suggestionsForTest

    val text: String get() = edit.text.toString()

    /** Whether the board's next letter would come out capital (shift ON or LOCKED): portrait's
     *  [NativeKeyboardView.shiftArmedForTest], landscape's [NativeLandscapeKeyboardView.shiftOnForTest]. */
    val shiftArmed: Boolean get() = portraitView?.shiftArmedForTest ?: landView!!.shiftOnForTest

    /** Every ctrl+letter the board asked the host for, and every non-typing token it raised. */
    val ctrlCombos = mutableListOf<String>()
    val tokens = mutableListOf<String>()

    init {
        // The service decides which board is "live" from its display metrics, so the rig
        // makes them say so (the test class's own qualifiers are the portrait ones).
        RuntimeEnvironment.setQualifiers(if (landscape) "w3200dp-h1500dp-land-mdpi" else "w1637dp-h3000dp-port-mdpi")
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also(seed).commit()
        service = Robolectric.buildService(HorizKeebService::class.java).create().get()

        edit = EditText(service)
        field?.let { edit.inputType = it.inputType }
        edit.setText("")
        edit.setSelection(0)
        val info = EditorInfo().apply { packageName = field?.packageName ?: "com.example.typingparity" }
        val ic = requireNotNull(edit.onCreateInputConnection(info))
        // The EditText describes itself in `info`; the declared field wins (a real app's EditorInfo).
        field?.let { info.inputType = it.inputType; info.imeOptions = it.imeOptions }
        fieldInfo = info
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, ic)
        if (field != null) {
            val g = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
            g.isAccessible = true
            g.set(service, info)
            service.onCreateInputView()
            service.onStartInputView(info, false)
        }

        val host = hostField("nativeListener") as NativeKeyboardListener
        // The real host listener, with the two intents that leave no trace in the field recorded.
        val listener = object : NativeKeyboardListener by host {
            override fun onCtrlCombo(letter: String) { ctrlCombos.add(letter); host.onCtrlCombo(letter) }
            override fun onToken(token: String) { tokens.add(token); host.onToken(token) }
        }
        if (landscape) {
            val v = if (field != null) hostField("nativeLandscapeView") as NativeLandscapeKeyboardView
                else NativeLandscapeKeyboardView(service)
            v.applyPrefs(prefs)
            v.listener = listener
            v.measure(
                View.MeasureSpec.makeMeasureSpec(3200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            if (field == null) setHostField("nativeLandscapeView", v)
            landView = v; portraitView = null
        } else {
            val v = if (field != null) hostField("nativeView") as NativeKeyboardView else NativeKeyboardView(service)
            v.applyPrefs(prefs)
            v.listener = listener
            v.measure(
                View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            if (field == null) setHostField("nativeView", v)
            portraitView = v; landView = null
        }
        if (field == null) {
            setHostField("usingNative", true)
            fieldStart("")
        }
    }

    private fun hostField(name: String): Any? {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(service)
    }

    private fun setHostField(name: String, value: Any?) {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(service, value)
    }

    private fun viewField(name: String): Any? {
        val f = view.javaClass.getDeclaredField(name)
        f.isAccessible = true
        return f.get(view)
    }

    /**
     * Focuses a DIFFERENT field ([f]: its `inputType` / `imeOptions`) in this same service, holding [before]
     * as its text — the host's own `onStartInputView`. One rig can then run many field types in a row, which
     * matters: every rig builds a whole service and engine (dictionary included), and a test that needed a
     * fresh one per case ran the test JVM out of heap. A [Field] rig only.
     */
    fun startField(f: Field, before: String = "") {
        check(field != null) { "startField needs a rig built with a Field" }
        field = f
        fieldInfo.inputType = f.inputType
        fieldInfo.imeOptions = f.imeOptions
        fieldInfo.packageName = f.packageName
        edit.inputType = f.inputType
        fieldStart(before)
    }

    /** Releases what a finished test's rig holds on to: the suggest executor's worker thread. */
    fun close() {
        runCatching {
            val f = HorizKeebService::class.java.getDeclaredField("nativeSuggestExec")
            f.isAccessible = true
            (f.get(service) as? java.util.concurrent.ExecutorService)?.shutdownNow()
        }
    }

    /** What the host does on every field focus: re-seed the board from the
     *  real text before the caret. With a [Field] this IS the host's own
     *  `onStartInputView` (which also reads the field's cap flags and privacy). */
    fun fieldStart(before: String = "") {
        edit.setText(before)
        edit.setSelection(before.length)
        if (field != null) { service.onStartInputView(fieldInfo, false); return }
        portraitView?.onFieldStart(before)
        landView?.onFieldStart(before)
    }

    // ── geometry (px) ────────────────────────────────────────────────────
    private fun portraitPx(r: RectF): RectF {
        val scale = viewField("scale") as Float
        val xo = viewField("xOffset") as Float
        return RectF(r.left * scale + xo, r.top * scale, r.right * scale + xo, r.bottom * scale)
    }

    fun letterPx(c: Char): PointF {
        portraitView?.let { v ->
            val r = portraitPx(v.letterKeyRectForTest(c)!!)
            return PointF(r.centerX(), r.centerY())
        }
        return landView!!.letterKeyCenterPxForTest(c)!!
    }

    fun spacePx(): PointF {
        portraitView?.let { v ->
            val r = portraitPx(v.keyRectOfKindForTest(PortraitKeyPlan.Kind.SPACE)!!)
            return PointF(r.centerX(), r.centerY())
        }
        val r = landView!!.spaceKeyRectPxForTest()!!
        return PointF(r.centerX(), r.centerY())
    }

    fun backspacePx(): PointF {
        portraitView?.let { v ->
            val r = portraitPx(v.keyRectOfKindForTest(PortraitKeyPlan.Kind.BKSP)!!)
            return PointF(r.centerX(), r.centerY())
        }
        val r = landView!!.keyRectPxForTest(LandportKey.Kind.BKSP)!!
        return PointF(r.centerX(), r.centerY())
    }

    fun enterPx(): PointF {
        portraitView?.let { v ->
            val r = portraitPx(v.keyRectOfKindForTest(PortraitKeyPlan.Kind.ENTER)!!)
            return PointF(r.centerX(), r.centerY())
        }
        val r = landView!!.keyRectPxForTest(LandportKey.Kind.ENTER)!!
        return PointF(r.centerX(), r.centerY())
    }

    /** The shift key: portrait's function-row tile, landscape's console chip. */
    fun shiftPx(): PointF {
        portraitView?.let { v ->
            val r = v.functionRowTileRectPxForTest("shift")!!
            return PointF(r.centerX(), r.centerY())
        }
        val r = landView!!.shiftRectPxForTest()
        return PointF(r.centerX(), r.centerY())
    }

    /** The ctrl / alt chip: portrait's function-row tile, landscape's console chip. */
    fun modifierPx(token: String): PointF {
        portraitView?.let { v ->
            val r = v.functionRowTileRectPxForTest(token)!!
            return PointF(r.centerX(), r.centerY())
        }
        val r = if (token == "ctrl") landView!!.ctrlRectPxForTest() else landView!!.altRectPxForTest()
        return PointF(r.centerX(), r.centerY())
    }

    /** Suggestion [i]'s tap point. */
    fun suggestionPx(i: Int): PointF {
        portraitView?.let { v ->
            val scale = viewField("scale") as Float
            val xo = viewField("xOffset") as Float
            val x = v.suggestionCenterXForTest(i)!! * scale + xo
            return PointF(x, v.ribbonHeightPx() / 2f)
        }
        return landView!!.suggestionCenterPxForTest(i)!!
    }

    // ── input ────────────────────────────────────────────────────────────
    fun advance(ms: Long) { ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS) }

    private fun send(action: Int, p: PointF, down: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, p.x, p.y, 0))
    }

    fun tapAt(p: PointF, holdMs: Long = 30L) {
        val t = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, p, t)
        advance(holdMs)
        send(MotionEvent.ACTION_UP, p, t)
        advance(10L)
    }

    /**
     * The user taps the caret to [pos] in the field's existing text: the field moves it and the framework tells
     * the service (Robolectric never calls `onUpdateSelection` by itself). The short sleep takes the call out of
     * the service's 250 ms self-edit window, i.e. makes it what it is on the phone: not an echo of our own edit.
     */
    fun caretTo(pos: Int) {
        val old = edit.selectionStart
        edit.setSelection(pos)
        Thread.sleep(300)
        service.onUpdateSelection(old, old, pos, pos, -1, -1)
        settle()
    }

    /** One key tap, then wait for the async pipeline if [settle]. */
    fun letter(c: Char, settle: Boolean = true) { tapAt(letterPx(c)); if (settle) settle() }
    fun space(settle: Boolean = true) { tapAt(spacePx()); if (settle) settle() }
    fun backspace(settle: Boolean = true) { tapAt(backspacePx()); if (settle) settle() }
    fun enter(settle: Boolean = true) { tapAt(enterPx()); if (settle) settle() }
    fun tapSuggestion(i: Int) { tapAt(suggestionPx(i)); settle() }

    /** Type [s] with real gestures: letters by their key, ' ' by space, '\n' by enter,
     *  ',' / '.' by the space bar's pull, and '!' '?' "'" by the long press of the key
     *  carrying them as its alt (v, m, c on both boards). */
    fun typeKeys(s: String) {
        for (c in s) when {
            c == ' ' -> space()
            c == '\n' -> enter()
            c == ',' -> comma()
            c == '.' -> period()
            c == '!' -> longPressLetter('v')
            c == '?' -> longPressLetter('m')
            c == '\'' -> longPressLetter('c')
            else -> letter(c)
        }
    }

    /** Hold [p] for [ms] (long press / auto-repeat), then release. */
    fun holdAt(p: PointF, ms: Long) {
        val t = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, p, t)
        advance(ms)
        send(MotionEvent.ACTION_UP, p, t)
        advance(10L)
        settle()
    }

    fun longPressLetter(c: Char) = holdAt(letterPx(c), 700L)

    /** The space bar's sideways pull: [dx] design units right (comma) / left (period). */
    fun pullSpace(dx: Float) {
        val p0 = spacePx()
        val t = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, p0, t)
        advance(20L)
        send(MotionEvent.ACTION_MOVE, PointF(p0.x + dx / 2f, p0.y), t)
        advance(20L)
        val p1 = PointF(p0.x + dx, p0.y)
        send(MotionEvent.ACTION_MOVE, p1, t)
        advance(20L)
        send(MotionEvent.ACTION_UP, p1, t)
        advance(10L)
        settle()
    }

    /** ',' and '.' have no key on either board — only the space bar's pull types them. */
    fun comma() = pullSpace(60f)
    fun period() = pullSpace(-60f)

    /** A glide stroke through [word]'s letter keys, DOWN on the first and UP on the last. */
    fun glide(word: String) {
        val pts = word.map { letterPx(it) }.fold(mutableListOf<PointF>()) { acc, p ->
            if (acc.isEmpty() || acc.last().x != p.x || acc.last().y != p.y) acc.add(p); acc
        }
        val before = text
        val t = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, pts.first(), t)
        for (p in pts.drop(1)) { advance(15L); send(MotionEvent.ACTION_MOVE, p, t) }
        advance(15L)
        send(MotionEvent.ACTION_UP, pts.last(), t)
        advance(10L)
        // The decode runs on the background executor (and loads the dictionary on first use):
        // wait for its commit rather than for a quiet moment that may come before it.
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
        while (text == before && System.nanoTime() < end) { ShadowLooper.idleMainLooper(); Thread.sleep(8) }
        settle()
    }

    /** Wait for every task already queued on the host's single suggest/autocorrect executor
     *  (a no-op submitted behind them), then run what they posted back to the main looper —
     *  twice, since a result can queue the next step (autocorrect -> re-seed -> suggestions). */
    private fun drainExecutor() {
        val m = HorizKeebService::class.java.getDeclaredMethod("nativeSuggestExecutor")
        m.isAccessible = true
        val ex = m.invoke(service) as java.util.concurrent.ExecutorService
        repeat(2) {
            ex.submit {}.get(30, TimeUnit.SECONDS)
            ShadowLooper.idleMainLooper()
        }
    }

    /** Wait for the async suggestion/autocorrect pipeline to land, then pump real time until
     *  the field text AND the strip are both unchanged for [quietMs] (belt and braces: the
     *  drain above cannot see work that is only posted later by the main looper). */
    fun settle(quietMs: Long = 120L, maxMs: Long = 5_000L) {
        drainExecutor()
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs)
        var last = text to strip
        var stableSince = System.nanoTime()
        while (System.nanoTime() < end) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(8)
            val now = text to strip
            if (now != last) { last = now; stableSince = System.nanoTime() }
            else if (System.nanoTime() - stableSince > TimeUnit.MILLISECONDS.toNanos(quietMs)) return
        }
    }

    companion object {
        fun portrait(seed: (SharedPreferences.Editor) -> Unit = {}, field: Field? = null) = TypingRig(false, seed, field)
        fun landscape(seed: (SharedPreferences.Editor) -> Unit = {}, field: Field? = null) = TypingRig(true, seed, field)
    }
}
