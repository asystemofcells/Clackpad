package xyz.mdhv.clackpad

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * adaptive-row-punctuation-preset — [HorizKeebService.computeAdaptiveInputMode]
 * is the pure decision [HorizKeebService.onStartInputView] uses to pick
 * [NativeKeyboardView.setInputMode]'s mode string every field focus, mirroring
 * keyboard.html's `adaptiveChars()` precedence (`CFG.inputMode==='num'` first,
 * then `CFG.codeMode`, else the punctuation fallback). [InputType]'s own
 * class/variation bitmask constants are exactly what a real
 * `EditorInfo.inputType` carries — same values [HorizKeebService.
 * computeAdaptiveInputMode]'s `inputType` param reads — so this drives the
 * function with the identical numbers a numeric/phone `EditorInfo` would
 * report, same discipline [HorizKeebServiceSmartChipEligibilityTest] already
 * uses for a companion pure predicate.
 */
class HorizKeebServiceAdaptiveInputModeTest {

    @Test
    fun `a number-class field maps to numeric even in a code app`() {
        val numberField = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_NORMAL
        assertEquals("numeric", HorizKeebService.computeAdaptiveInputMode(numberField, isCodeApp = false))
        // A number/phone field always wins "numeric" — keyboard.html's own
        // `adaptiveChars()` checks `CFG.inputMode==='num'` before `CFG.codeMode`.
        assertEquals("numeric", HorizKeebService.computeAdaptiveInputMode(numberField, isCodeApp = true))
    }

    @Test
    fun `a phone-class field also maps to numeric`() {
        val phoneField = InputType.TYPE_CLASS_PHONE
        assertEquals("numeric", HorizKeebService.computeAdaptiveInputMode(phoneField, isCodeApp = false))
    }

    @Test
    fun `a code app's ordinary text field maps to code`() {
        val textField = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        assertEquals("code", HorizKeebService.computeAdaptiveInputMode(textField, isCodeApp = true))
    }

    @Test
    fun `an ordinary text field outside a code app maps to letters`() {
        val textField = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        assertEquals("letters", HorizKeebService.computeAdaptiveInputMode(textField, isCodeApp = false))
    }

    @Test
    fun `no focused field (inputType 0) maps to letters outside a code app`() {
        assertEquals("letters", HorizKeebService.computeAdaptiveInputMode(0, isCodeApp = false))
    }
}
