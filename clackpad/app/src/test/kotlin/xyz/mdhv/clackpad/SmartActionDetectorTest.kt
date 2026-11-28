package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Port coverage for [SmartActionDetector] — keyboard.html's
 *  SMART_PATTERNS/detectSmartAction/smartActionUri (~5175-5198). */
class SmartActionDetectorTest {

    @Test
    fun `off by config gate`() {
        assertNull(SmartActionDetector.detect("call me at 555-123-4567", smartChipsOn = false, dismissed = ""))
    }

    @Test
    fun `blank text is never a match`() {
        assertNull(SmartActionDetector.detect("   ", smartChipsOn = true, dismissed = ""))
    }

    @Test
    fun `phone number is detected and labelled Call`() {
        val m = SmartActionDetector.detect("call me at (555) 123-4567 ok", true, "")
        assertEquals("phone", m?.type)
        assertEquals("Call", m?.label)
        assertEquals("(555) 123-4567", m?.text)
        assertEquals("tel:5551234567", SmartActionDetector.uri(m!!))
    }

    @Test
    fun `email is detected and labelled Email`() {
        val m = SmartActionDetector.detect("reach me at jane.doe@example.com thanks", true, "")
        assertEquals("email", m?.type)
        assertEquals("jane.doe@example.com", m?.text)
        assertEquals("mailto:jane.doe@example.com", SmartActionDetector.uri(m!!))
    }

    @Test
    fun `slash date is detected and labelled Calendar`() {
        val m = SmartActionDetector.detect("see you 3/4/2026 at noon", true, "")
        assertEquals("date", m?.type)
        assertEquals("3/4/2026", m?.text)
        assertEquals("content://com.android.calendar/time/", SmartActionDetector.uri(m!!))
    }

    @Test
    fun `month-name date is case-insensitive`() {
        val m = SmartActionDetector.detect("let's meet Jan 5th, 2027", true, "")
        assertEquals("date", m?.type)
        assertEquals("Jan 5th, 2027", m?.text)
    }

    @Test
    fun `street address is detected and labelled Maps`() {
        val m = SmartActionDetector.detect("come to 221 Baker Street please", true, "")
        assertEquals("address", m?.type)
        assertEquals("221 Baker Street", m?.text)
        assertEquals("geo:0,0?q=221%20Baker%20Street", SmartActionDetector.uri(m!!))
    }

    @Test
    fun `no pattern matches plain text`() {
        assertNull(SmartActionDetector.detect("just some ordinary words here", true, ""))
    }

    @Test
    fun `a dismissed match is not offered again`() {
        assertNull(SmartActionDetector.detect("call 555-123-4567", true, dismissed = "555-123-4567"))
    }

    @Test
    fun `dismissing one match does not suppress a different one`() {
        val m = SmartActionDetector.detect("call 555-123-4567", true, dismissed = "555-999-0000")
        assertEquals("555-123-4567", m?.text)
    }

    @Test
    fun `earlier-priority pattern wins even when a later pattern would also match`() {
        // Phone is checked before address; a run of digits that could read as
        // either resolves to whichever pattern list order finds first — here
        // there's no address shape at all, just confirming phone still leads.
        val m = SmartActionDetector.detect("ring 555-123-4567 re: the meeting", true, "")
        assertEquals("phone", m?.type)
    }

    @Test
    fun `dismissing the earlier-priority pattern falls through to a still-live later pattern`() {
        // smartchip-dismiss-suppresses-all-patterns — keyboard.html's loop
        // (~5186-5189) puts the `return` INSIDE the inequality test, so a
        // dismissed match for an EARLIER pattern (phone) must fall through
        // to a LATER, still-live one (email) in the SAME call, not abort
        // detection entirely. Both patterns co-present in one string.
        val text = "call 555-123-4567 or email me@x.com"
        val m = SmartActionDetector.detect(text, true, dismissed = "555-123-4567")
        assertEquals("email", m?.type)
        assertEquals("me@x.com", m?.text)
    }

    // ── R10-11 — floating app-launch icons for a SELECTED phone number ────

    @Test
    fun `matchSelectedPhone accepts a selection that IS the whole phone number`() {
        // The request's own worked example.
        assertEquals("+91-8817837644", SmartActionDetector.matchSelectedPhone("+91-8817837644"))
    }

    @Test
    fun `matchSelectedPhone tolerates surrounding whitespace from the selection`() {
        assertEquals("(555) 123-4567", SmartActionDetector.matchSelectedPhone("  (555) 123-4567  "))
    }

    @Test
    fun `matchSelectedPhone rejects a selection that only CONTAINS a phone number`() {
        // Selecting a whole sentence that happens to have a phone-shaped run
        // of digits in it must NOT surface the overlay — only selecting the
        // number itself does (see the method's own doc).
        assertNull(SmartActionDetector.matchSelectedPhone("call me at 555-123-4567 ok?"))
    }

    @Test
    fun `matchSelectedPhone rejects blank or non-phone selections`() {
        assertNull(SmartActionDetector.matchSelectedPhone(""))
        assertNull(SmartActionDetector.matchSelectedPhone("   "))
        assertNull(SmartActionDetector.matchSelectedPhone("just some words"))
    }

    @Test
    fun `matchSelectedPhone reuses the SAME regex detect() uses (short runs rejected)`() {
        // Fewer than the 10 digits SMART_PATTERNS' own phone regex requires.
        assertNull(SmartActionDetector.matchSelectedPhone("12345"))
    }

    @Test
    fun `appLaunchChips reuses the existing tel URI builder for Call`() {
        val chips = SmartActionDetector.appLaunchChips("+91-8817837644")
        val call = chips.first { it.key == 'p' }
        assertEquals("tel:+918817837644", call.uri)
        // Exactly what uri(Match("phone",...)) already returns for this text.
        assertEquals(SmartActionDetector.uri(SmartActionDetector.Match("phone", "Call", "+91-8817837644")), call.uri)
    }

    @Test
    fun `appLaunchChips builds WhatsApp with bare digits, no plus or punctuation`() {
        val wa = SmartActionDetector.appLaunchChips("+91-8817837644").first { it.key == 'w' }
        assertEquals("https://wa.me/918817837644", wa.uri)
    }

    @Test
    fun `appLaunchChips builds SMS with the number AS TYPED`() {
        val sms = SmartActionDetector.appLaunchChips("+91-8817837644").first { it.key == 'm' }
        assertEquals("sms:+91-8817837644", sms.uri)
    }

    @Test
    fun `appLaunchChips builds Telegram with a literal leading plus over bare digits`() {
        val tg = SmartActionDetector.appLaunchChips("+91-8817837644").first { it.key == 't' }
        assertEquals("https://t.me/+918817837644", tg.uri)
    }

    @Test
    fun `appLaunchChips builds Signal with a literal leading plus over bare digits`() {
        val sig = SmartActionDetector.appLaunchChips("+91-8817837644").first { it.key == 's' }
        assertEquals("https://signal.me/#p/+918817837644", sig.uri)
    }

    @Test
    fun `appLaunchChips strips spaces dashes and parens for the digits-only schemes`() {
        val chips = SmartActionDetector.appLaunchChips("(555) 123-4567")
        assertEquals("https://wa.me/5551234567", chips.first { it.key == 'w' }.uri)
        assertEquals("https://t.me/+5551234567", chips.first { it.key == 't' }.uri)
        assertEquals("https://signal.me/#p/+5551234567", chips.first { it.key == 's' }.uri)
        // SMS keeps the original punctuation untouched.
        assertEquals("sms:(555) 123-4567", chips.first { it.key == 'm' }.uri)
    }

    @Test
    fun `appLaunchChips returns exactly the five P W M T S keys`() {
        val keys = SmartActionDetector.appLaunchChips("555-123-4567").map { it.key }
        assertEquals(listOf('p', 'w', 'm', 't', 's'), keys)
    }
}
