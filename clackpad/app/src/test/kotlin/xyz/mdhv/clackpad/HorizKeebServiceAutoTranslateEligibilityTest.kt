package xyz.mdhv.clackpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * migration/auto-translate — [HorizKeebService.autoTranslateEligible] is the
 * pref/privacy gate [HorizKeebService.computeAutoTranslateSegment] checks
 * BEFORE ever making the `getTextBeforeCursor` IPC round trip, mirroring
 * `maybeAutoTranslate()`'s own early-out order (keyboard.html:9190-9192).
 * Same style as [HorizKeebServiceSmartChipEligibilityTest]'s coverage of the
 * analogous smart-chip probe gate.
 */
class HorizKeebServiceAutoTranslateEligibilityTest {

    @Test
    fun `off mode disqualifies even a Pro, non-private field`() {
        assertFalse(HorizKeebService.autoTranslateEligible(proUnlocked = true, mode = "off", privateOrSensitive = false))
    }

    @Test
    fun `not being Pro disqualifies even with sentence mode configured`() {
        assertFalse(HorizKeebService.autoTranslateEligible(proUnlocked = false, mode = "sentence", privateOrSensitive = false))
    }

    @Test
    fun `a private or sensitive field disqualifies even a Pro user with a mode set`() {
        assertFalse(HorizKeebService.autoTranslateEligible(proUnlocked = true, mode = "sentence", privateOrSensitive = true))
        assertFalse(HorizKeebService.autoTranslateEligible(proUnlocked = true, mode = "paragraph", privateOrSensitive = true))
    }

    @Test
    fun `pro, a real mode, and an ordinary field are eligible`() {
        assertTrue(HorizKeebService.autoTranslateEligible(proUnlocked = true, mode = "sentence", privateOrSensitive = false))
        assertTrue(HorizKeebService.autoTranslateEligible(proUnlocked = true, mode = "paragraph", privateOrSensitive = false))
    }
}
