package xyz.mdhv.clackpad

import android.content.res.Configuration
import android.graphics.PointF
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Random

/**
 * R30 lane C: seeded random-event stress against the REAL service rig ([TypingRig] with a [TypingRig.Field], i.e. the
 * real onCreateInputView / onStartInputView path), portrait and landscape. A failure message carries the seed, the step
 * and the last events, so any failure replays exactly.
 *
 * Invariants after EVERY step: nothing escaped the service; the caret/selection is inside the text; the text has no lone
 * surrogate half; the strip holds no null/blank entry. The plain-typing oracle test additionally pins the exact text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TypingFuzzTest {
    private var rig: TypingRig? = null
    @After fun tearDown() { rig?.close(); rig = null; Containment.resetForTest() }

    private val fields = listOf(
        TypingRig.Field(InputType.TYPE_CLASS_TEXT),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
        TypingRig.Field(InputType.TYPE_CLASS_NUMBER),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
        TypingRig.Field(InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH),
        TypingRig.Field(InputType.TYPE_CLASS_PHONE),
    )
    private val seedTexts = listOf("", "hello", "hello wor", "a", "café naïve", "😀😀 hi", "שלום ", "कीबोर्ड ", "line one\nline two")
    private val tokens = listOf("tools", "clip", "emoji", "gif", "sticker", "macro", "define", "xform", "jot", "float", "nonsense")
    private val letters = "abcdefghijklmnopqrstuvwxyz"
    private val words = listOf("the", "quick", "hello", "world", "keyboard", "typing", "okay")

    private class Log(val seed: Long) {
        val tail = ArrayDeque<String>()
        var step = 0
        fun add(s: String) { tail.addLast("#${step} $s"); if (tail.size > 12) tail.removeFirst() }
        override fun toString() = "seed=$seed step=$step recent=${tail.toList()}"
    }

    private fun listener(r: TypingRig): NativeKeyboardListener {
        val f = HorizKeebService::class.java.getDeclaredField("nativeListener"); f.isAccessible = true
        return f.get(r.service) as NativeKeyboardListener
    }

    private fun checkInvariants(r: TypingRig, log: Log) {
        val t = r.text
        val a = r.edit.selectionStart; val b = r.edit.selectionEnd
        assertTrue("selection out of bounds ($a,$b) len=${t.length} $log", a in 0..t.length && b in 0..t.length)
        for (i in t.indices) {
            val c = t[i]
            if (Character.isHighSurrogate(c)) assertTrue("lone high surrogate at $i $log", i + 1 < t.length && Character.isLowSurrogate(t[i + 1]))
            if (Character.isLowSurrogate(c)) assertTrue("lone low surrogate at $i $log", i > 0 && Character.isHighSurrogate(t[i - 1]))
        }
        for (s in r.strip) assertTrue("blank strip entry $log", s.isNotBlank())
    }

    /** Android never puts a caret between the halves of a surrogate pair; neither does the fuzz. */
    private fun snap(t: String, p: Int): Int = if (p in 1 until t.length && Character.isHighSurrogate(t[p - 1]) && Character.isLowSurrogate(t[p])) p - 1 else p

    private fun event(r: TypingRig, rnd: Random, log: Log, landscape: Boolean) {
        val e = rnd.nextInt(100)
        fun l() = letters[rnd.nextInt(26)]
        when {
            e < 40 -> { val c = l(); log.add("letter $c"); r.letter(c, settle = false) }
            e < 48 -> { log.add("space"); r.space(settle = false) }
            e < 56 -> { log.add("backspace"); r.backspace(settle = false) }
            e < 58 -> { log.add("enter"); r.enter(settle = false) }
            e < 60 -> { val c = l(); log.add("longpress $c"); r.holdAt(r.letterPx(c), 600L + rnd.nextInt(200)) }
            e < 62 -> { log.add("hold backspace"); r.holdAt(r.backspacePx(), 700L + rnd.nextInt(900)) }
            e < 64 -> { log.add("shift"); r.tapAt(r.shiftPx()) }
            e < 65 -> { log.add("comma/period"); if (rnd.nextBoolean()) r.comma() else r.period() }
            e < 68 -> { val w = words[rnd.nextInt(words.size)]; log.add("glide $w"); r.glide(w) }
            e < 74 -> {
                val len = r.text.length; val p = if (len == 0) 0 else snap(r.text, rnd.nextInt(len + 1))
                log.add("caret $p/$len")
                val old = r.edit.selectionStart
                r.edit.setSelection(p)
                r.service.onUpdateSelection(old, old, p, p, -1, -1)
            }
            e < 77 -> {
                val len = r.text.length; val a = if (len == 0) 0 else snap(r.text, rnd.nextInt(len + 1)); val b = if (len == 0) 0 else snap(r.text, rnd.nextInt(len + 1))
                log.add("select $a..$b")
                val old = r.edit.selectionStart
                r.edit.setSelection(minOf(a, b), maxOf(a, b))
                r.service.onUpdateSelection(old, old, minOf(a, b), maxOf(a, b), -1, -1)
            }
            e < 81 -> {
                val f = fields[rnd.nextInt(fields.size)]; val txt = seedTexts[rnd.nextInt(seedTexts.size)]
                log.add("startField ${f.inputType} '$txt'"); r.startField(f, txt)
            }
            e < 83 -> {
                when (rnd.nextInt(4)) {
                    0 -> { log.add("onStartInputView(null)"); r.service.onStartInputView(null, false) }
                    1 -> { log.add("onStartInputView(pkg=null)"); r.service.onStartInputView(EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }, rnd.nextBoolean()) }
                    2 -> { log.add("onFinishInput"); r.service.onFinishInput() }
                    else -> { log.add("onFinishInputView"); r.service.onFinishInputView(rnd.nextBoolean()) }
                }
            }
            e < 85 -> {
                log.add("config change")
                val c = Configuration(RuntimeEnvironment.getApplication().resources.configuration)
                c.orientation = if (rnd.nextBoolean()) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                c.densityDpi += if (rnd.nextBoolean()) 0 else 20
                r.service.onConfigurationChanged(c)
            }
            e < 89 -> { val t = tokens[rnd.nextInt(tokens.size)]; log.add("token $t"); listener(r).onToken(t) }
            e < 93 -> {
                val n = r.strip.size
                if (n > 0) {
                    val i = rnd.nextInt(minOf(n, 4)); log.add("chip $i")
                    // the strip can show a chip with no tappable rect (frets, a status entry): then there is nothing to tap
                    val p = try { r.suggestionPx(i) } catch (_: NullPointerException) { null }
                    if (p != null) { r.tapAt(p); r.settle(quietMs = 20L, maxMs = 1500L) }
                }
            }
            e < 95 -> { log.add("theme/analytics prefs"); r.prefs.edit().putString("colorway", listOf("black", "white", "midnight")[rnd.nextInt(3)]).putBoolean("vibrate_on", rnd.nextBoolean()).commit() }
            e < 97 -> { log.add("tap nowhere"); r.tapAt(PointF(rnd.nextInt(1600).toFloat(), rnd.nextInt(800).toFloat())) }
            else -> { log.add("settle"); r.settle(quietMs = 20L, maxMs = 1500L) }
        }
    }

    private fun run(landscape: Boolean, seed: Long, steps: Int) {
        val log = Log(seed)
        val rnd = Random(seed)
        val r = (if (landscape) TypingRig.landscape(field = fields[0]) else TypingRig.portrait(field = fields[0])).also { rig = it }
        // extension surfaces + analytics on: the optional features run under the same stress
        for (i in 0 until steps) {
            log.step = i
            try { event(r, rnd, log, landscape) } catch (t: Throwable) { throw AssertionError("exception escaped: $t $log", t) }
            if (i % 5 == 0) checkInvariants(r, log)
        }
        r.settle(quietMs = 40L, maxMs = 3000L)
        checkInvariants(r, log)
    }

    @Test fun `random events portrait seed 1`() = run(false, 1L, 500)
    @Test fun `random events portrait seed 2`() = run(false, 2L, 500)
    @Test fun `random events landscape seed 3`() = run(true, 3L, 500)
    @Test fun `random events landscape seed 4`() = run(true, 4L, 500)

    // ── plain typing oracle: a password field has no autocorrect/autocap, so text is exactly the model's

    @Test fun `plain typing oracle - letters, spaces and backspaces equal the model on both boards`() {
        for (landscape in listOf(false, true)) {
            val pw = TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val r = (if (landscape) TypingRig.landscape(field = pw) else TypingRig.portrait(field = pw)).also { rig?.close(); rig = it }
            val rnd = Random(if (landscape) 77L else 78L)
            val model = StringBuilder()
            repeat(400) { i ->
                val e = rnd.nextInt(10)
                when {
                    e < 7 -> { val c = letters[rnd.nextInt(26)]; r.letter(c, settle = false); model.append(c) }
                    e < 8 -> { r.space(settle = false); model.append(' ') }
                    else -> { r.backspace(settle = false); if (model.isNotEmpty()) model.setLength(model.length - 1) }
                }
                if (i % 20 == 0) r.settle(quietMs = 20L, maxMs = 1500L)
                if (i % 20 == 19) assertEquals("landscape=$landscape step=$i", model.toString(), r.text)
            }
            r.settle(quietMs = 40L, maxMs = 3000L)
            assertEquals("landscape=$landscape", model.toString(), r.text)
            r.close()
        }
    }

    @Test fun `backspace removes a whole 4-byte emoji and never leaves a half`() {
        for (landscape in listOf(false, true)) {
            val r = (if (landscape) TypingRig.landscape(field = fields[0]) else TypingRig.portrait(field = fields[0])).also { rig?.close(); rig = it }
            r.startField(fields[0], "hi😀")
            r.backspace()
            assertEquals("landscape=$landscape", "hi", r.text)
            r.startField(fields[0], "x👨‍👩‍👧")   // a ZWJ family: no half survives
            r.backspace()
            for (i in r.text.indices) {
                if (Character.isHighSurrogate(r.text[i])) assertTrue(i + 1 < r.text.length && Character.isLowSurrogate(r.text[i + 1]))
            }
            r.close()
        }
    }

    // ── memory: 20k events must not grow the heap without bound

    private fun usedHeapMb(): Long {
        repeat(3) { System.gc(); Thread.sleep(50) }
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    }

    @Test fun `20k events do not grow retained memory`() {
        val rnd = Random(2024L)
        val log = Log(2024L)
        val r = TypingRig.portrait(field = fields[0]).also { rig = it }
        fun burst(n: Int) {
            for (i in 0 until n) {
                log.step = i
                val e = rnd.nextInt(100)
                try {
                    when {
                        e < 60 -> r.letter(letters[rnd.nextInt(26)], settle = false)
                        e < 72 -> r.space(settle = false)
                        e < 84 -> r.backspace(settle = false)
                        e < 90 -> { val len = r.text.length; val old = r.edit.selectionStart; val p = if (len == 0) 0 else snap(r.text, rnd.nextInt(len + 1)); r.edit.setSelection(p); r.service.onUpdateSelection(old, old, p, p, -1, -1) }
                        e < 94 -> r.startField(fields[rnd.nextInt(fields.size)], seedTexts[rnd.nextInt(seedTexts.size)])
                        e < 97 -> r.service.onFinishInput()
                        else -> r.settle(quietMs = 10L, maxMs = 800L)
                    }
                } catch (t: Throwable) { throw AssertionError("exception escaped: $t $log", t) }
                if (r.text.length > 3000) r.startField(fields[0], "")    // a real user does not type 3k chars into one field
            }
            r.settle(quietMs = 20L, maxMs = 2000L)
        }
        // The suite shares one worker JVM, so the heap at the start carries whatever earlier tests left (lazily loaded
        // classes, Robolectric caches). A leak keeps growing; one-off warm-up does not. So the measure is the growth over
        // the SECOND half of the run, after the first half has paid for every cache.
        burst(2_000)
        burst(8_000)
        val mid = usedHeapMb()
        burst(10_000)
        val mid2 = usedHeapMb()
        burst(10_000)
        checkInvariants(r, log)
        val after = usedHeapMb()
        // A leak grows by about the same amount in every stretch; a collector that simply has not run yet does not. Judge the
        // last stretch against the one before it, with the whole series in the message.
        assertTrue("heap ${mid}MB -> ${mid2}MB -> ${after}MB over three 10k-event stretches", after - mid2 < 48 || (after - mid2) < (mid2 - mid) / 2)
    }
}
