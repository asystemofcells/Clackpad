package xyz.mdhv.clackpad

import android.content.ClipData
import android.os.PersistableBundle

/**
 * Heuristic "does this clipboard text look like a secret?" classifier —
 * CLACKPAD_BUILD_PLAN.md P2.2, step 3.
 *
 * This is a SEPARATE, lesser protection from the P2.2 capture gate in
 * `HorizKeebService.pushClip()` (which skips capturing anything at all while
 * the currently-focused field is private/incognito, per P2.1's
 * `currentPrivateMode`). This classifier instead runs on content that WAS
 * captured — because the copy happened somewhere the IME's own field-focus
 * state couldn't see, e.g. another app entirely, or a field this device
 * doesn't flag as a password field but the user (or the copying app) still
 * considers secret — and decides whether Clackpad's OWN on-device clipboard
 * history should mask it in the UI until the user explicitly taps to reveal.
 *
 * "Copied from a password field" is deliberately NOT one of these heuristics:
 * `HorizKeebService.registerClipListener()`'s
 * `ClipboardManager.OnPrimaryClipChangedListener` fires globally for ANY
 * clipboard change on the device, completely decoupled from which field (if
 * any) currently has IME focus — the copy that triggered it may have
 * happened in a totally different app than whatever Clackpad is currently
 * docked against, or with no on-screen keyboard involved at all (e.g. a
 * long-press "Copy" from a notification, or another IME entirely).
 * There is no reliable way to attribute a clipboard-change event to "the
 * field it came from" at capture time — so we don't try, and lean on these
 * content-shape heuristics plus the P2.1-gated capture skip instead, per the
 * task's own explicit framing.
 *
 * None of this is (or claims to be) cryptographically rigorous — it is a
 * best-effort "hide this by default" nudge, not a guarantee.
 */
object ClipSensitivity {

    /** `ClipDescription.EXTRA_IS_SENSITIVE`, by value: the constant is API 33, apps set the same extra on older phones too. */
    private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /** True when the app that made [clip] marked it as sensitive, as password managers do. Such a copy is never stored. */
    fun isMarkedSensitive(clip: ClipData?): Boolean =
        runCatching { clip?.description?.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true }.getOrDefault(false)

    /** Marks [clip], a secret Clackpad itself copies, the same way. */
    fun mark(clip: ClipData): ClipData = clip.apply {
        description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
    }

    /** Standard Luhn (mod 10) checksum, used for card-number-shaped digit runs. */
    private fun luhnValid(digits: String): Boolean {
        if (digits.isEmpty()) return false
        var sum = 0
        var alternate = false
        for (i in digits.length - 1 downTo 0) {
            var n = digits[i] - '0'
            if (alternate) { n *= 2; if (n > 9) n -= 9 }
            sum += n
            alternate = !alternate
        }
        return sum % 10 == 0
    }

    /**
     * Card numbers: digits only, optionally grouped with spaces/dashes
     * (e.g. "4111 1111 1111 1111" or "4111-1111-1111-1111"), 13–19 digits
     * after stripping separators (covers the real-world PAN length range —
     * 13 for some legacy Visa cards, up to 19 for some cards/networks), and
     * the digit run passes a Luhn checksum. Anything with other characters
     * mixed in (letters, punctuation beyond spaces/dashes) is deliberately
     * NOT treated as a card number — that's more likely an address, a
     * reference code, or ordinary prose that happens to contain digits.
     */
    private fun looksLikeCardNumber(text: String): Boolean {
        if (!Regex("^[0-9][0-9 -]*[0-9]$|^[0-9]$").matches(text)) return false
        val digits = text.filter { it.isDigit() }
        if (digits.length !in 13..19) return false
        return luhnValid(digits)
    }

    /**
     * OTP-shaped: a BARE digit run, nothing else, 4–8 digits long.
     * Reasoning for the bounds: 4 digits is the shortest OTP/PIN style code
     * seen in practice (some banks use 4-digit SMS codes); most SMS/email/
     * authenticator OTPs are 6 digits; 8 is a generous upper bound before a
     * bare digit run starts looking like something else (an amount, a partial
     * phone number, a reference id) rather than a one-time code — anything
     * 13+ digits is instead covered by the card-number check above, and
     * plain 9–12 digit runs are left unflagged rather than guessed at either
     * way. Any separators (spaces, dashes) disqualify it here — those are
     * far more often phone numbers or formatted codes with letters mixed in,
     * which this heuristic isn't trying to cover.
     */
    private fun looksLikeOtp(text: String): Boolean =
        text.length in 4..8 && text.all { it.isDigit() }

    /**
     * Long high-entropy "token-shaped" strings — a simple, deliberately
     * non-rigorous stand-in for "looks like an API key / access token /
     * session secret". All of the following must hold:
     *   - length > 20 (short mixed-case+digit strings are too common to flag,
     *     e.g. license plates, short IDs)
     *   - no whitespace at all (rules out sentences, addresses, multi-word
     *     copy-paste)
     *   - not a URL (starting with "http://", "https://", or "www.") — long
     *     URLs are common, legitimate, non-secret clipboard content
     *   - at least two of {has an uppercase letter, has a lowercase letter,
     *     has a digit} — a single-case run of letters (e.g. a long lowercase
     *     word/slug) or a run of only digits (already covered by the OTP/card
     *     checks above at their own length bounds) isn't flagged here
     *   - restricted to the character set real tokens actually use:
     *     letters, digits, and the handful of punctuation marks common in
     *     base64url/API-key-style tokens (+ / _ . = -). Anything with other
     *     punctuation is more likely a code snippet, path, or sentence
     *     fragment than a bare secret token.
     */
    private fun looksLikeHighEntropyToken(text: String): Boolean {
        if (text.length <= 20) return false
        if (text.any { it.isWhitespace() }) return false
        val lower = text.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("www.")) return false
        val hasUpper = text.any { it.isUpperCase() }
        val hasLower = text.any { it.isLowerCase() }
        val hasDigit = text.any { it.isDigit() }
        if (listOf(hasUpper, hasLower, hasDigit).count { it } < 2) return false
        return Regex("^[A-Za-z0-9+/_.=-]+$").matches(text)
    }

    /** True if [text] (already trimmed by the caller) matches any of the
     *  above shapes and should be masked-by-default in Clackpad's own
     *  on-device clipboard history. */
    fun isSensitive(text: String): Boolean {
        if (text.isEmpty()) return false
        return looksLikeCardNumber(text) || looksLikeOtp(text) || looksLikeHighEntropyToken(text)
    }
}
