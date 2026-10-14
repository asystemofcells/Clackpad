package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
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
 * labelled segmented track, tapping anywhere in an option's row band applies
 * it at once, and nothing stays selected. Laid out at the phone-like 1215px
 * body.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransformTabRowsTest {

    private val committed = mutableListOf<String>()
    private var deletes = 0
    private lateinit var view: TransformTabView

    private fun fakeHost(): ToolsHost = Proxy.newProxyInstance(
        ToolsHost::class.java.classLoader,
        arrayOf(ToolsHost::class.java),
    ) { _, m, args ->
        when (m.name) {
            "commitText" -> committed += args!![0] as String
            "deleteBack" -> deletes++
            "textBeforeCursor" -> return@newProxyInstance SAMPLE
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

    @Before
    fun setUp() {
        val host = fakeHost()
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = W / PortraitLayout.KBW.toFloat()
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        view = TransformTabView(RuntimeEnvironment.getApplication(), host, env)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, W, H)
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

    private fun render(): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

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
    fun `tapping each option applies its transform to the text before the cursor`() {
        for ((gi, group) in TextTransforms.GROUPS.withIndex()) {
            view.selectGroup(gi)
            for (key in group.second) {
                committed.clear(); deletes = 0
                val r = view.optionBounds(key) ?: error("$key not laid out")
                tap(r.centerX(), r.centerY())
                assertEquals(key, listOf(TextTransforms.apply(key, SAMPLE.trim())), committed)
                assertEquals(key, SAMPLE.trim().length, deletes)
            }
        }
    }

    @Test
    fun `an option's whole row band is its touch target, but not the label column`() {
        val r = view.optionBounds("lower")!!
        val (top, bottom) = view.rowBand(0)
        assertTrue("band $top..$bottom should contain the track ${r.top}..${r.bottom}", top <= r.top && bottom >= r.bottom)
        tap(r.centerX(), top + 1f)
        tap(r.centerX(), bottom - 1f)
        assertEquals(List(2) { TextTransforms.apply("lower", SAMPLE.trim()) }, committed)
        committed.clear()
        tap(view.optionBounds("upper")!!.left - 30f, r.centerY())
        assertTrue("a tap on the row label applied something: $committed", committed.isEmpty())
    }

    @Test
    fun `options are equal width and the Case row lines up with the Code row`() {
        val case = listOf("upper", "lower", "title").map { view.optionBounds(it)!! }
        val code = listOf("camel", "pascal", "snake", "kebab", "constant").map { view.optionBounds(it)!! }
        (case + code).forEach { assertEquals(case[0].width(), it.width(), 0.5f) }
        case.indices.forEach { assertEquals(code[it].left, case[it].left, 0.5f) }
        assertTrue("Code row overruns the body", code.last().right <= W)
        assertTrue(case[0].top > view.categoryBounds(0).bottom)
    }

    @Test
    fun `row bands clear 48dp on a 1215px xxhdpi phone`() {
        for (gi in 0 until 2) {
            view.selectGroup(gi)
            for (i in ToolsTabTransform.ROWS.getValue(TextTransforms.GROUPS[gi].first).indices) {
                val (top, bottom) = view.rowBand(i)
                assertTrue("${TextTransforms.GROUPS[gi].first} row $i: ${(bottom - top) / 3f}dp", (bottom - top) / 3f >= 48f)
            }
        }
        // Three rows split everything below the strip evenly.
        view.selectGroup(2)
        val bands = (0 until 3).map { view.rowBand(it) }
        assertEquals(view.categoryBounds(0).bottom, bands[0].first, 0.5f)
        assertEquals(H.toFloat(), bands[2].second, 0.5f)
        bands.forEach { assertEquals((H - view.categoryBounds(0).bottom) / 3f, it.second - it.first, 0.5f) }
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

    @Test
    fun `accessibility exposes each option by its full transform name and clicks it`() {
        val provider = view.accessibilityNodeProvider
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        val names = (0 until 300).mapNotNull { id ->
            provider.createAccessibilityNodeInfo(id)?.let { id to it.contentDescription.toString() }
        }
        assertEquals(root.childCount, names.size)
        val labels = names.map { it.second }
        assertTrue(labels.containsAll(listOf("Case", "Lines", "Encode / Decode")))
        assertTrue(labels.containsAll(TextTransforms.GROUPS[0].second.map { TextTransforms.TRANSFORMS.getValue(it).label }))
        val upperId = names.first { it.second == "UPPERCASE" }.first
        assertTrue(provider.performAction(upperId, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf(SAMPLE.trim().uppercase()), committed)
    }

    companion object {
        private const val W = 1215
        private const val H = 482
        private const val SAMPLE = "  helloWorld foo_bar\nhello world  "
        private val TRACK = Color.parseColor("#15161A")
        private val PRESSED = Color.parseColor("#2A2B31")
        private val T0 = SystemClock.uptimeMillis()
    }
}
