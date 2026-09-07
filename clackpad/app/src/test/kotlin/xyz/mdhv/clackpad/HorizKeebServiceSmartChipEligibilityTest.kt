package xyz.mdhv.clackpad

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * smartchip-missing-codemode-gate — [HorizKeebService.smartChipEligible] is
 * the exact guard `nativeListener.onPrefixChanged` uses before letting
 * [SmartActionDetector] take over the suggestion strip. keyboard.html wraps
 * the whole detectSmartAction() block in `if(!CFG.codeMode)` (:5073-5076);
 * the native port originally omitted that check, so a phone/address-shaped
 * run of digits or words in a terminal/IDE field (an IP+port, a path) would
 * hijack the strip with a Call/Maps chip the JS never shows there.
 */
class HorizKeebServiceSmartChipEligibilityTest {

    @Test
    fun `code mode always disqualifies smart chips regardless of the other two gates`() {
        assertFalse(HorizKeebService.smartChipEligible(codeMode = true, pendingChoiceActive = false, glideAlternativesActive = false))
        assertFalse(HorizKeebService.smartChipEligible(codeMode = true, pendingChoiceActive = true, glideAlternativesActive = false))
        assertFalse(HorizKeebService.smartChipEligible(codeMode = true, pendingChoiceActive = false, glideAlternativesActive = true))
    }

    @Test
    fun `a pending autocorrect choice still disqualifies smart chips outside code mode`() {
        assertFalse(HorizKeebService.smartChipEligible(codeMode = false, pendingChoiceActive = true, glideAlternativesActive = false))
    }

    @Test
    fun `glide alternatives still disqualify smart chips outside code mode`() {
        assertFalse(HorizKeebService.smartChipEligible(codeMode = false, pendingChoiceActive = false, glideAlternativesActive = true))
    }

    @Test
    fun `an ordinary non-code field with nothing else showing is eligible`() {
        assertTrue(HorizKeebService.smartChipEligible(codeMode = false, pendingChoiceActive = false, glideAlternativesActive = false))
    }

    // ── per-keystroke-ipc-smart-chip-probe ──────────────────────────────────
    // detectSmartAction() (keyboard.html:5182-5192) checks
    // `CFG.smartChips===false` and bails out BEFORE ever reading
    // `realBefore(200)` — the native port must skip its own
    // getTextBeforeCursor IPC call the same way, regardless of eligibility.

    @Test
    fun `the smart-chip pref being off skips the probe even when otherwise eligible`() {
        assertFalse(HorizKeebService.shouldProbeSmartChips(smartChipsOn = false, eligible = true))
    }

    @Test
    fun `ineligibility skips the probe even when the pref is on`() {
        assertFalse(HorizKeebService.shouldProbeSmartChips(smartChipsOn = true, eligible = false))
    }

    @Test
    fun `the probe only runs when the pref is on AND the field is eligible`() {
        assertTrue(HorizKeebService.shouldProbeSmartChips(smartChipsOn = true, eligible = true))
    }

    @Test
    fun `pref off and ineligible both fail still skips the probe`() {
        assertFalse(HorizKeebService.shouldProbeSmartChips(smartChipsOn = false, eligible = false))
    }
}
