package xyz.mdhv.clackpad

import android.text.InputType

/**
 * Which focused fields get the payment keypad (the WebView-based [KeypadWebView]) instead of the plain native numeric
 * keypad. Pure, so it is unit-tested like [HorizKeebService.computeAdaptiveInputMode]. Only ever consulted for a
 * field that already wants a numeric keypad; the scope setting is [NumpadOptions.KEY_SCOPE].
 */
object NumpadPolicy {
    /** True while crash-loop safe mode is applied: the payment keypad stays off then. Kept here so the typing-path files never name the recovery code. */
    fun safeModeOn(context: android.content.Context): Boolean = SafeMode.lastResult(context) != null

    /** Payment, wallet and banking apps, by package (exact match, or a `.debug`/`.beta`-style suffix of one). */
    val PAYMENT_PACKAGES: Set<String> = linkedSetOf(
        "com.google.android.apps.nbu.paisa.user",   // Google Pay (India)
        "com.google.android.apps.walletnfcrel",     // Google Wallet
        "com.google.android.apps.pay",
        "com.paypal.android.p2pmobile",             // PayPal
        "com.venmo",                                // Venmo
        "com.squareup.cash",                        // Cash App
        "net.one97.paytm",                          // Paytm
        "com.phonepe.app",                          // PhonePe
        "in.org.npci.upiapp",                       // BHIM
        "com.samsung.android.spay",                 // Samsung Wallet
        "com.revolut.revolut", "com.transferwise.android", "co.uk.getmondo",
        "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile", "com.usaa.mobile.android.usaa",
        "com.sbi.SBIFreedomPlus", "com.snapwork.hdfc", "com.csam.icici.bank.imobile", "com.axis.mobile",
    )

    /** Words in a field's hint or label that say it takes an amount, a PIN, a one-time code or a card number. */
    private val HINT_WORDS = Regex(
        "\\b(amount|pin|upi pin|otp|one[- ]time|passcode|card|cvv|cvc|expiry|expiration|security code|verification code|payment|pay|balance|iban)\\b",
        RegexOption.IGNORE_CASE,
    )

    fun isPaymentPackage(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        if (pkg in PAYMENT_PACKAGES) return true
        return PAYMENT_PACKAGES.any { pkg.startsWith("$it.") }
    }

    fun hintLooksPayment(vararg texts: CharSequence?): Boolean =
        texts.any { t -> t != null && t.length <= 200 && HINT_WORDS.containsMatchIn(t) }

    /** A numeric field: the number or phone class (number-decimal and number-password are variations of the number class). */
    fun isNumericField(inputType: Int): Boolean {
        val cls = inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    /** A number-password field is a PIN box whatever the app is. */
    fun isPinField(inputType: Int): Boolean =
        (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER &&
            (inputType and InputType.TYPE_MASK_VARIATION) == InputType.TYPE_NUMBER_VARIATION_PASSWORD

    /**
     * Should THIS field get the payment keypad? [scope] is the stored setting (anything unknown reads as payment only);
     * [hint] and [label] are the field's `EditorInfo.hintText` and `label`. Portrait only, like the native numeric keypad:
     * the page is a near-square pad that does not fit a landscape keyboard height.
     */
    fun wantsPaymentKeypad(
        scope: String?, inputType: Int, pkg: String?, hint: CharSequence?, label: CharSequence?, landscape: Boolean,
    ): Boolean {
        if (landscape || !isNumericField(inputType)) return false
        return when (NumpadOptions.scopeOf(scope)) {
            NumpadOptions.SCOPE_OFF -> false
            NumpadOptions.SCOPE_ALL -> true
            else -> isPaymentPackage(pkg) || isPinField(inputType) || hintLooksPayment(hint, label)
        }
    }
}
