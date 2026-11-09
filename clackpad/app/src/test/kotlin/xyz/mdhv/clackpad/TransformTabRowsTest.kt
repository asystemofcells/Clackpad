package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Transform's Figma-style rows: every transform reachable as one option of a
 * labelled segmented track, tapping an option's row band applies it at once
 * to a fake field, blank space around the rows applies nothing, and nothing
 * stays selected. Laid out at the phone-like 1215px body, plus the narrower
 * body beside the vertical nav column.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransformTabRowsTest {

    /** The text field: everything before the cursor. */
    private val field = StringBuilder()
    private val committed = mutableListOf<String>()
    private lateinit var view: TransformTabView

    private fun fakeHost(): ToolsHost = Proxy.newProxyInstance(
        ToolsHost::class.java.classLoader,
        arrayOf(ToolsHost::class.java),
    ) { _, m, args ->
        when (m.name) {
            "commitText" -> (args!![0] as String).let { committed += it; field.append(it) }
            "deleteBack" -> if (field.isNotEmpty()) field.setLength(field.length - 1)
            "textBeforeCursor" -> return@newProxyInstance field.takeLast(args!![0] as Int).toString()
        }
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Float.TYPE -> 0f
            java.lang.Long.TYPE -> 0L
            String::class.java -> ""
            else -> null
        }
    } as ToolsHost

    private fun makeView(w: Int, h: Int): TransformTabView {
        val host = fakeHost()
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = SCALE
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        return TransformTabView(RuntimeEnvironment.getApplication(), host, env).apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, w, h)
        }
    }

    @Before
    fun setUp() {
        field.append(SAMPLE)
        view = makeView(W, H)
    }

    private fun resetField(text: String = SAMPLE) {
        field.setLength(0)
        field.append(text)
        committed.clear()
    }

    private fun touch(action: Int, x: Float, y: Float, t: Long) {
        val ev = MotionEvent.obtain(T0, T0 + t, action, x, y, 0)
        view.onTouchEvent(ev)
        ev.recycle()
    }

    private fun tap(x: Float, y: Float) {
        touch(MotionEvent.ACTION_DOWN, x, y, 0)
        touch(MotionEvent.ACTION_UP, x, y, 50)
    }

    private fun render(v: View = view): Bitmap =
        Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    private fun rowsOf(gi: Int) = ToolsTabTransform.ROWS.getValue(TextTransforms.GROUPS[gi].first)

    @Test
    fun `every transform of each category is exactly one option of its rows`() {
        for ((group, keys) in TextTransforms.GROUPS) {
            val optionKeys = ToolsTabTransform.ROWS.getValue(group).flatMap { row -> row.options.map { it.first } }
            assertEquals(group, keys.sorted(), optionKeys.sorted())
        }
        assertEquals(TextTransforms.GROUPS.map { it.first }.toSet(), ToolsTabTransform.ROWS.keys)
    }

    @Test
    fun `the approved Case rows use the short glyph labels`() {
        val (case, code) = ToolsTabTransform.ROWS.getValue("Case")
        assertEquals("Case", case.label)
        assertEquals(listOf("upper" to "AB", "lower" to "ab", "title" to "Ab"), case.options)
        assertEquals("Code", code.label)
        assertEquals(listOf("camel", "Pascal", "snake", "kebab", "CONST"), code.options.map { it.second })
    }

    @Test
    fun `every category has two rows of real segmented choices`() {
        for ((gi, group) in TextTransforms.GROUPS.withIndex()) {
            val rows = rowsOf(gi)
            assertEquals(group.first, 2, rows.size)
            rows.forEach { assertTrue("${it.label} is a lone segment", it.options.size >= 2) }
            // Only the user-approved Case row repeats its tab's name.
            if (group.first != "Case") rows.forEach { assertNotEquals(group.first, it.label) }
        }
    }

    @Test
    fun `tapping each option replaces the context with its transform, keeping the whitespace around it`() {
        val lead = SAMPLE.takeWhile { it.isWhitespace() }
        val tail = SAMPLE.takeLastWhile { it.isWhitespace() }
        for ((gi, group) in TextTransforms.GROUPS.withIndex()) {
            view.selectGroup(gi)
            for (key in group.second) {
                resetField()
                val r = view.optionBounds(key) ?: error("$key not laid out")
                tap(r.centerX(), r.centerY())
                assertEquals(key, lead + TextTransforms.apply(key, SAMPLE.trim()) + tail, field.toString())
            }
        }
    }

    @Test
    fun `a space typed after the last word survives the transform`() {
        resetField("hello world ")
        val r = view.optionBounds("upper")!!
        tap(r.centerX(), r.centerY())
        assertEquals("HELLO WORLD ", field.toString())

        resetField("say helloWorld\n\t")
        val c = view.optionBounds("snake")!!
        tap(c.centerX(), c.centerY())
        assertEquals("say_hello_world\n\t", field.toString())
    }

    @Test
    fun `an option's row band is its touch target, but not the label column`() {
        val r = view.optionBounds("lower")!!
        val (top, bottom) = view.rowBand(0)
        assertTrue("band $top..$bottom should contain the track ${r.top}..${r.bottom}", top <= r.top && bottom >= r.bottom)
        resetField()
        tap(r.centerX(), top + 1f)
        assertEquals(SAMPLE.lowercase(), field.toString())
        resetField()
        tap(r.centerX(), bottom - 1f)
        assertEquals(SAMPLE.lowercase(), field.toString())
        resetField()
        tap(view.optionBounds("upper")!!.left - 30f, r.centerY())
        assertTrue("a tap on the row label applied something: $committed", committed.isEmpty())
    }

    @Test
    fun `taps on blank space around the rows apply nothing`() {
        val du = SCALE
        for ((gi, group) in TextTransforms.GROUPS.withIndex()) {
            view.selectGroup(gi)
            val rows = rowsOf(gi)
            val first = rows.first().options.map { view.optionBounds(it.first)!! }
            val last = rows.last().options.map { view.optionBounds(it.first)!! }
            resetField()
            // Below the last track.
            for (o in last) tap(o.centerX(), o.bottom + 40 * du)
            // Right of a shorter row's track.
            val firstRight = first.last().right
            if (W - firstRight > 60 * du) tap(firstRight + 30 * du, first.last().centerY())
            // Just under the category labels (this may switch category, which is harmless).
            for (o in first) tap(o.centerX(), view.categoryBounds(0).bottom + 4 * du)
            assertTrue("${group.first}: blank-space taps applied $committed", committed.isEmpty())
            assertEquals(SAMPLE, field.toString())
        }
    }

    @Test
    fun `a low tap under a category label selects it without applying anything`() {
        val b = view.categoryBounds(2)
        tap(b.centerX(), b.bottom + 4 * SCALE)
        assertEquals(2, view.activeGroupIndex)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `row bands clear 48dp on a 1215px xxhdpi phone, and rows sit at the same height in every category`() {
        val firstTops = mutableListOf<Float>()
        for (gi in TextTransforms.GROUPS.indices) {
            view.selectGroup(gi)
            val rows = rowsOf(gi)
            val bands = rows.indices.map { view.rowBand(it) }
            for ((i, band) in bands.withIndex()) {
                val dp = (band.second - band.first) / 3f
                assertTrue("${TextTransforms.GROUPS[gi].first} row $i: ${dp}dp", dp >= 48f)
            }
            // Contiguous between rows, starting where the strip's zone ends.
            for (i in 1 until bands.size) assertEquals(bands[i - 1].second, bands[i].first, 0.01f)
            assertTrue(bands.first().first > view.categoryBounds(0).bottom + 4 * SCALE)
            // The last band stops just under its track, well clear of the panel's bottom.
            val lastTrack = view.optionBounds(rows.last().options.first().first)!!
            assertTrue(bands.last().second - lastTrack.bottom < 40 * SCALE)
            assertTrue(bands.last().second < H - 60 * SCALE)
            firstTops += view.optionBounds(rows.first().options.first().first)!!.top
        }
        firstTops.forEach { assertEquals(firstTops[0], it, 0.01f) }
    }

    @Test
    fun `options are equal width and the Case row lines up with the Code row`() {
        val case = listOf("upper", "lower", "title").map { view.optionBounds(it)!! }
        val code = listOf("camel", "pascal", "snake", "kebab", "constant").map { view.optionBounds(it)!! }
        (case + code).forEach { assertEquals(case[0].width(), it.width(), 0.5f) }
        case.indices.forEach { assertEquals(code[it].left, case[it].left, 0.5f) }
        assertTrue("Code row overruns the body", code.last().right <= W)
        assertTrue(case[0].top > view.categoryBounds(0).bottom)
        for (gi in 1 until TextTransforms.GROUPS.size) {
            view.selectGroup(gi)
            rowsOf(gi).flatMap { it.options }.forEach { assertEquals(case[0].width(), view.optionBounds(it.first)!!.width(), 0.5f) }
        }
    }

    @Test
    fun `beside the vertical nav every option keeps at least 24du either side of its text`() {
        val narrow = makeView(NARROW_W, NARROW_H)
        val minPad = 24 * SCALE
        for (gi in TextTransforms.GROUPS.indices) {
            narrow.selectGroup(gi)
            val bmp = render(narrow)
            val opts = rowsOf(gi).flatMap { it.options }
            val widths = opts.map { narrow.optionBounds(it.first)!!.width() }
            widths.forEach { assertEquals(widths[0], it, 0.5f) }
            for ((key, short) in opts) {
                val r = narrow.optionBounds(key)!!
                assertTrue("$short overruns the body", r.right <= NARROW_W)
                val ink = (r.left.toInt() until r.right.toInt()).filter { x ->
                    (r.top.toInt() until r.bottom.toInt()).any { y -> Color.red(bmp.getPixel(x, y)) > 110 }
                }
                assertTrue("$short drew no text", ink.isNotEmpty())
                val left = ink.first() - r.left
                val right = r.right - (ink.last() + 1)
                assertTrue("$short: ${left}px | ${right}px either side, want >= ${minPad}px", left >= minPad && right >= minPad)
            }
        }
    }

    @Test
    fun `tapping a category label shows its rows without applying anything`() {
        val b = view.categoryBounds(2)
        tap(b.centerX(), b.centerY())
        assertEquals(2, view.activeGroupIndex)
        assertNotNull(view.optionBounds("urldec"))
        assertNull(view.optionBounds("upper"))
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `a drag across an option applies nothing`() {
        val r = view.optionBounds("snake")!!
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0)
        touch(MotionEvent.ACTION_MOVE, r.centerX() + 120f, r.centerY(), 100)
        touch(MotionEvent.ACTION_UP, r.centerX() + 120f, r.centerY(), 150)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `a held option shows the inset segment, released it is plain track again`() {
        val r = view.optionBounds("pascal")!!
        val probeX = (r.left + 15f).toInt()
        val probeY = r.centerY().toInt()
        assertEquals(TRACK, render().getPixel(probeX, probeY))
        touch(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0)
        assertEquals(PRESSED, render().getPixel(probeX, probeY))
        touch(MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 50)
        assertEquals(TRACK, render().getPixel(probeX, probeY))
    }

    /** Virtual node id -> content description, for every node the provider serves. */
    private fun a11yNames(): List<Pair<Int, String>> {
        val provider = view.accessibilityNodeProvider
        return (0 until 300).mapNotNull { id -> provider.createAccessibilityNodeInfo(id)?.let { id to it.contentDescription.toString() } }
    }

    @Test
    fun `accessibility exposes each option by its full transform name and clicks it`() {
        val provider = view.accessibilityNodeProvider
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        val names = a11yNames()
        assertEquals(root.childCount, names.size)
        val labels = names.map { it.second }
        assertTrue(labels.containsAll(listOf("Case", "Lines", "Encode / Decode")))
        assertTrue(labels.containsAll(TextTransforms.GROUPS[0].second.map { TextTransforms.TRANSFORMS.getValue(it).label }))
        val upperId = names.first { it.second == "UPPERCASE" }.first
        assertTrue(provider.performAction(upperId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(SAMPLE.uppercase(), field.toString())
    }

    @Test
    fun `accessibility focus lands on one option node at a time`() {
        val provider = view.accessibilityNodeProvider
        val names = a11yNames()
        val camel = names.first { it.second == "camelCase" }.first
        val snake = names.first { it.second == "snake_case" }.first
        val first = provider.createAccessibilityNodeInfo(camel)!!
        assertFalse(first.isAccessibilityFocused)
        assertTrue(AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS in first.actionList)

        assertTrue(provider.performAction(camel, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        val focused = provider.createAccessibilityNodeInfo(camel)!!
        assertTrue(focused.isAccessibilityFocused)
        assertTrue(AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS in focused.actionList)
        assertFalse(provider.performAction(camel, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))

        assertTrue(provider.performAction(snake, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        assertFalse(provider.createAccessibilityNodeInfo(camel)!!.isAccessibilityFocused)
        assertTrue(provider.createAccessibilityNodeInfo(snake)!!.isAccessibilityFocused)

        assertTrue(provider.performAction(snake, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))
        assertFalse(provider.createAccessibilityNodeInfo(snake)!!.isAccessibilityFocused)
        assertTrue(committed.isEmpty())
    }

    private fun hover(action: Int, x: Float, y: Float) {
        val ev = MotionEvent.obtain(T0, T0, action, x, y, 0)
        view.onHoverEvent(ev)
        ev.recycle()
    }

    @Test
    fun `explore-by-touch hovers map onto the option and category nodes`() {
        val names = a11yNames().associate { it.second to it.first }
        val kebab = view.optionBounds("kebab")!!
        hover(MotionEvent.ACTION_HOVER_ENTER, kebab.centerX(), kebab.centerY())
        assertEquals(names.getValue("kebab-case"), view.hoveredVirtualId)
        val lines = view.categoryBounds(1)
        hover(MotionEvent.ACTION_HOVER_MOVE, lines.centerX(), lines.centerY())
        assertEquals(names.getValue("Lines"), view.hoveredVirtualId)
        hover(MotionEvent.ACTION_HOVER_MOVE, kebab.centerX(), kebab.bottom + 60 * SCALE)
        assertNull(view.hoveredVirtualId)
        hover(MotionEvent.ACTION_HOVER_MOVE, kebab.centerX(), kebab.centerY())
        hover(MotionEvent.ACTION_HOVER_EXIT, kebab.centerX(), kebab.centerY())
        assertNull(view.hoveredVirtualId)
        assertTrue(committed.isEmpty())
    }

    companion object {
        private const val W = 1215
        private const val H = 482
        /** The Tools body beside the `vscroll` nav column on the same phone. */
        private const val NARROW_W = 1040
        private const val NARROW_H = 641
        private val SCALE = W / PortraitLayout.KBW.toFloat()
        private const val SAMPLE = "  helloWorld foo_bar\nhello world  "
        private val TRACK = Color.parseColor("#15161A")
        private val PRESSED = Color.parseColor("#2A2B31")
        private val T0 = SystemClock.uptimeMillis()
    }
}
