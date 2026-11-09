package xyz.mdhv.clackpad

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [NumpadPolicy.wantsPaymentKeypad]: which focused fields get the payment keypad, per the "Use for" scope. */
class NumpadPolicyTest {
    private val number = InputType.TYPE_CLASS_NUMBER
    private val phone = InputType.TYPE_CLASS_PHONE
    private val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    private val pin = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
    private val text = InputType.TYPE_CLASS_TEXT
    private val gpay = "com.google.android.apps.nbu.paisa.user"

    private fun wants(scope: String?, type: Int, pkg: String? = "com.example.app", hint: CharSequence? = null, label: CharSequence? = null, landscape: Boolean = false) =
        NumpadPolicy.wantsPaymentKeypad(scope, type, pkg, hint, label, landscape)

    @Test fun `payment apps only, the default, takes a number field in a payment app`() {
        for (pkg in listOf(gpay, "com.google.android.apps.walletnfcrel", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash",
            "net.one97.paytm", "com.phonepe.app", "in.org.npci.upiapp")) {
            assertTrue(pkg, wants(NumpadOptions.SCOPE_PAYMENT, number, pkg))
            assertTrue(pkg, wants(NumpadOptions.SCOPE_PAYMENT, phone, pkg))
            assertTrue(pkg, wants(NumpadOptions.SCOPE_PAYMENT, decimal, pkg))
        }
    }

    @Test fun `an unknown or missing scope reads as payment apps only`() {
        assertTrue(wants(null, number, gpay))
        assertTrue(wants("bogus", number, gpay))
        assertFalse(wants(null, number, "com.example.app"))
    }

    @Test fun `a plain number field in an ordinary app keeps the native numeric keypad`() {
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, number))
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, phone))
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, decimal, hint = "Weight in kg"))
    }

    @Test fun `a hint or label that says amount, PIN, OTP or card qualifies in any app`() {
        for (h in listOf("Enter amount", "UPI PIN", "6-digit OTP", "Card number", "CVV", "Expiry date", "One-time code", "Pay now"))
            assertTrue(h, wants(NumpadOptions.SCOPE_PAYMENT, number, hint = h))
        assertTrue(wants(NumpadOptions.SCOPE_PAYMENT, number, label = "Amount"))
    }

    @Test fun `hint words match whole words only`() {
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, number, hint = "Pinterest id"))
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, number, hint = "Shipping address number"))
        assertFalse(wants(NumpadOptions.SCOPE_PAYMENT, number, hint = "Discard"))
    }

    @Test fun `a number-password field is a PIN box in any app`() {
        assertTrue(wants(NumpadOptions.SCOPE_PAYMENT, pin))
    }

    @Test fun `all number fields takes every number and phone field`() {
        assertTrue(wants(NumpadOptions.SCOPE_ALL, number))
        assertTrue(wants(NumpadOptions.SCOPE_ALL, phone))
        assertTrue(wants(NumpadOptions.SCOPE_ALL, decimal))
        assertTrue(wants(NumpadOptions.SCOPE_ALL, pin))
    }

    @Test fun `off never uses it, even in a payment app`() {
        assertFalse(wants(NumpadOptions.SCOPE_OFF, number, gpay))
        assertFalse(wants(NumpadOptions.SCOPE_OFF, pin, gpay, hint = "PIN"))
    }

    @Test fun `a text field never gets it, whatever the app or hint`() {
        for (scope in NumpadOptions.SCOPES) {
            assertFalse(wants(scope, text, gpay, hint = "Amount"))
            assertFalse(wants(scope, 0, gpay))
        }
    }

    @Test fun `landscape never gets it, like the native numeric keypad`() {
        for (scope in NumpadOptions.SCOPES) assertFalse(wants(scope, number, gpay, landscape = true))
    }

    @Test fun `a debug or beta build of a payment app counts, a lookalike package does not`() {
        assertTrue(NumpadPolicy.isPaymentPackage("com.venmo.debug"))
        assertFalse(NumpadPolicy.isPaymentPackage("com.venmo2"))
        assertFalse(NumpadPolicy.isPaymentPackage("com.example.com.venmo"))
        assertFalse(NumpadPolicy.isPaymentPackage(""))
        assertFalse(NumpadPolicy.isPaymentPackage(null))
    }

    @Test fun `an overlong hint is ignored`() {
        assertFalse(NumpadPolicy.hintLooksPayment("amount ".repeat(100)))
        assertEquals(true, NumpadPolicy.hintLooksPayment("Amount"))
    }
}
