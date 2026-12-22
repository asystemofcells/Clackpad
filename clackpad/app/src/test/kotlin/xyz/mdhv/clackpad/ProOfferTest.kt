package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProOfferTest {
    @Test
    fun `the price shown is only ever the one Play returned`() {
        assertEquals("Unlock Clackpad Pro (₹449.00, one-time)", ProOffer.button(ProOffer.State.READY, "₹449.00"))
        for (st in listOf(ProOffer.State.CONNECTING, ProOffer.State.UNAVAILABLE)) {
            val b = ProOffer.button(st, null)
            assertFalse("no price and no Unlock without an answer from Play: $b", b.contains("Unlock") || b.any(Char::isDigit) || b.contains("null"))
        }
        val settings = File("src/main/kotlin/xyz/mdhv/clackpad/SettingsActivity.kt").readText()
        assertFalse("a hard-coded price crept back in", settings.contains("$" + "4.99"))
    }

    @Test
    fun `state follows the price and the failure`() {
        assertEquals(ProOffer.State.CONNECTING, ProOffer.stateFor(null, failed = false))
        assertEquals(ProOffer.State.UNAVAILABLE, ProOffer.stateFor(null, failed = true))
        assertEquals(ProOffer.State.UNAVAILABLE, ProOffer.stateFor("", failed = true))
        assertEquals(ProOffer.State.READY, ProOffer.stateFor("$" + "1", failed = true))
    }

    @Test
    fun `unavailable says so and restore always answers`() {
        assertTrue(ProOffer.note(ProOffer.State.UNAVAILABLE).isNotEmpty())
        assertEquals("", ProOffer.note(ProOffer.State.READY))
        assertEquals(3, setOf(ProOffer.restoreMessage(false, false), ProOffer.restoreMessage(true, false), ProOffer.restoreMessage(true, true)).size)
    }
}
