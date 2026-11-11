package xyz.mdhv.clackpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * round-10/item13-14 — pure-decision coverage for
 * [HorizKeebService.wantsNumericKeypad] and [HorizKeebService.
 * numericBoardNeedsRebuild], the same style [HorizKeebServiceAdaptiveInputModeTest]
 * already uses for the companion [HorizKeebService.computeAdaptiveInputMode]
 * these two build on — no Android runtime needed, so no [org.robolectric.
 * RobolectricTestRunner]/`@Config` here either.
 */
class HorizKeebServiceNumericKeypadDecisionTest {

    @Test
    fun `wants the numeric keypad for a numeric adaptive mode in portrait`() {
        assertTrue(HorizKeebService.wantsNumericKeypad("numeric", isLandscape = false))
    }

    @Test
    fun `does not want the numeric keypad in landscape, even for a numeric field`() {
        // Landscape is out of scope for this item — NativeLandscapeKeyboardView
        // keeps its existing R9-2 adaptive-row-only handling.
        assertFalse(HorizKeebService.wantsNumericKeypad("numeric", isLandscape = true))
    }

    @Test
    fun `does not want the numeric keypad for letters or code mode`() {
        assertFalse(HorizKeebService.wantsNumericKeypad("letters", isLandscape = false))
        assertFalse(HorizKeebService.wantsNumericKeypad("code", isLandscape = false))
    }

    @Test
    fun `same numeric-ness across a restart never demands a rebuild`() {
        // The exact repro this item's task doc describes: restarting=true,
        // same inputType, so wantsNumericNow recomputes to the SAME value
        // every time — must NOT flag a rebuild, or the pad flickers back to
        // the QWERTY board on every digit.
        assertFalse(HorizKeebService.numericBoardNeedsRebuild(wantsNumericNow = true, currentlyShowingNumericKeypad = true))
        assertFalse(HorizKeebService.numericBoardNeedsRebuild(wantsNumericNow = false, currentlyShowingNumericKeypad = false))
    }

    @Test
    fun `a genuine numeric-ness change demands a rebuild`() {
        assertTrue(HorizKeebService.numericBoardNeedsRebuild(wantsNumericNow = true, currentlyShowingNumericKeypad = false))
        assertTrue(HorizKeebService.numericBoardNeedsRebuild(wantsNumericNow = false, currentlyShowingNumericKeypad = true))
    }
}
