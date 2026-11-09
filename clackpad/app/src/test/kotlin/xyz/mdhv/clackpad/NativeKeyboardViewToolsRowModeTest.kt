package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Regression coverage for "the trackpad row remains and moves up to align
 * with the top edge of the keyboard" — [NativeKeyboardView.setToolsRowModeActive]'s
 * own half of the feature (see [NativeToolsPanelSuppressNavTest]'s class doc
 * for the panel's half, and [HorizKeebServiceToolsRowModeTest] for the
 * end-to-end row-icon open/close toggle). This class only pins the ONE thing
 * that lives here: [NativeFunctionRow]'s own laid-out Y position swaps
 * between its ordinary [PortraitGeometry.funcY] spot and the literal top
 * (`y=0`) as the flag flips — nothing about [NativeToolsPanel] itself.
 *
 * `qualifiers`/`@GraphicsMode` match [NativeKeyboardViewSearchModeTest]'s own
 * fixture: a 1637-wide host so `scale == 1` and screen px equal DESIGN units,
 * making the expected `funcY` a plain, readable number to assert against.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewToolsRowModeTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        relayout(view)
        return view
    }

    /** A plain re-`.layout()` with UNCHANGED bounds is a no-op in real
     *  Android: `View.layout()` only invokes [NativeKeyboardView.onLayout]
     *  when its own frame actually changed OR `PFLAG_LAYOUT_REQUIRED` is
     *  set — and that flag is only (re)set by a forced `measure()` pass,
     *  never by [NativeKeyboardView.setToolsRowModeActive]'s bare
     *  `requestLayout()` alone. A real app gets that forced re-measure for
     *  free from the framework's own choreographer; a Robolectric unit test
     *  has to re-measure explicitly, same width/height as [buildView],
     *  before every re-`layout()` that's meant to observe a post-toggle
     *  position. */
    private fun relayout(view: NativeKeyboardView) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private val ordinaryFuncY = PortraitLayout.compute(PortraitGeometryInput()).funcY

    @Test
    fun `by default the function row sits at its ordinary funcY position`() {
        val view = buildView()
        assertFalse(view.toolsRowModeActiveForTest())
        assertEquals(ordinaryFuncY, view.functionRowTopForTest())
    }

    @Test
    fun `activating row mode moves the function row to the literal top`() {
        val view = buildView()
        view.setToolsRowModeActive(true)
        relayout(view) // setToolsRowModeActive requests a relayout; force it synchronously

        assertTrue(view.toolsRowModeActiveForTest())
        assertEquals("the row must sit flush at the keyboard's own top edge", 0, view.functionRowTopForTest())
    }

    @Test
    fun `deactivating row mode restores the ordinary funcY position`() {
        val view = buildView()
        view.setToolsRowModeActive(true)
        relayout(view)
        assertEquals(0, view.functionRowTopForTest())

        view.setToolsRowModeActive(false)
        relayout(view)

        assertFalse(view.toolsRowModeActiveForTest())
        assertEquals(ordinaryFuncY, view.functionRowTopForTest())
    }

    @Test
    fun `setting the same state twice is a harmless no-op`() {
        val view = buildView()
        view.setToolsRowModeActive(false) // already false
        assertFalse(view.toolsRowModeActiveForTest())
        assertEquals(ordinaryFuncY, view.functionRowTopForTest())
    }

    @Test
    fun `the function row stays VISIBLE and clickable in row mode, unlike search mode`() {
        val view = buildView()
        view.setToolsRowModeActive(true)
        relayout(view)

        assertTrue("row mode must keep the row mounted and visible — it only moves, never hides",
            view.functionRowVisibleForTest())
    }
}
