package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 20 / A — the landscape ("landport") console strip's twin of the portrait "Fix typos" chip: the bare ✓ is
 * gone there too. The strip is a small centred block, so the chip is a pill along its bottom edge and the suggestion
 * lines leave room for it instead of running underneath it. Tap routing is covered by [LandscapeChipParityTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeFixTyposChipTest {

    private fun build(): NativeLandscapeKeyboardView {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val view = NativeLandscapeKeyboardView(app)
        view.applyPrefs(prefs)
        val w = app.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    @Test
    fun `no chip unless asked for`() {
        val v = build()
        v.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        assertNull(v.proofreadChipRectPxForTest())
    }

    @Test
    fun `the chip sits inside the strip, below every suggestion line it left room for`() {
        val v = build()
        v.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        val without = v.suggestionRectsPxForTest().size
        v.setProofreadAvailable(true)
        val chip = v.proofreadChipRectPxForTest()
        assertNotNull(chip)
        val strip = v.stripRectPxForTest()
        assertTrue("inside the strip ($chip vs $strip)",
            chip!!.left >= strip.left && chip.right <= strip.right && chip.top >= strip.top && chip.bottom <= strip.bottom)
        val rects = v.suggestionRectsPxForTest()
        assertTrue("there is still something to pick from", rects.isNotEmpty())
        rects.forEach { assertTrue("a suggestion must not run under the chip (${it.bottom} vs chip top ${chip.top})", it.bottom <= chip.top + 0.5f) }
        assertTrue("never MORE suggestions than before", rects.size <= without)
        v.setProofreadAvailable(false)
        assertEquals("the lines are handed back", without, v.suggestionRectsPxForTest().size)
    }

    @Test
    fun `the chip is a real, padded chip that holds its label at the ordinary suggestion size`() {
        val v = build()
        v.setProofreadAvailable(true)
        val chip = requireNotNull(v.proofreadChipRectForTest())
        val paint = android.graphics.Paint().apply {
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            textSize = v.chipFontPxForTest()
        }
        val label = paint.measureText(StripChipMath.PROOFREAD_LABEL)
        val pad = v.chipPadXForTest()
        assertTrue("padded on both sides (${chip.width()} vs label $label + 2 x $pad)", chip.width() >= label + 2 * pad - 0.5f)
        assertTrue("type is not smaller than the ordinary suggestions' ${v.suggestionFontPxForTest()} du", v.chipFontPxForTest() >= v.suggestionFontPxForTest())
        // 14 dp in real pixels, whatever the board's scale
        assertTrue("padding ${pad * v.scaleForTest()} px must be >= 14 dp", pad * v.scaleForTest() >= 14f * v.resources.displayMetrics.density - 0.01f)
    }

    @Test
    fun `the chip yields to every mode that owns the whole strip`() {
        val v = build()
        v.setProofreadAvailable(true)
        assertNotNull(v.proofreadChipRectPxForTest())
        v.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        assertNull(v.proofreadChipRectPxForTest())
        v.setPendingChoice(null)
        v.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        assertNull(v.proofreadChipRectPxForTest())
        v.setSmartChip(null)
        v.setPrimaryChip("Complete")
        assertNull(v.proofreadChipRectPxForTest())
        v.setPrimaryChip(null)
        assertNotNull(v.proofreadChipRectPxForTest())
        assertFalse(v.searchActive)
    }
}
