package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure coverage for [SmartActionApps.filter] — "it's the share sheet but
 *  made intelligent and searchable." No Robolectric needed: this is a plain
 *  case-insensitive substring filter over a fixed [SmartActionApps.Entry]
 *  list, same shape as [SmartActionDetectorTest]'s own Android-free tests.
 *  [SmartActionApps.availableFor] (the PackageManager-dependent half) has
 *  its own Robolectric coverage in [SmartActionAppsAvailableForTest]. */
class SmartActionAppsFilterTest {

    private val all = listOf(
        SmartActionApps.Entry("Call", "tel:5551234567"),
        SmartActionApps.Entry("WhatsApp", "https://wa.me/15551234567"),
        SmartActionApps.Entry("Messages", "sms:5551234567"),
    )

    @Test
    fun `a blank query returns the full list unfiltered`() {
        assertEquals(all, SmartActionApps.filter(all, ""))
        assertEquals(all, SmartActionApps.filter(all, "   "))
    }

    @Test
    fun `a matching query narrows to entries whose label contains it`() {
        assertEquals(listOf(all[0]), SmartActionApps.filter(all, "Call"))
        assertEquals(listOf(all[1]), SmartActionApps.filter(all, "whats"))
    }

    @Test
    fun `the match is case-insensitive`() {
        assertEquals(listOf(all[1]), SmartActionApps.filter(all, "WHATS"))
    }

    @Test
    fun `surrounding whitespace in the query is trimmed before matching`() {
        assertEquals(listOf(all[0]), SmartActionApps.filter(all, "  call  "))
    }

    @Test
    fun `a query matching nothing returns an empty list`() {
        assertEquals(emptyList<SmartActionApps.Entry>(), SmartActionApps.filter(all, "telegram"))
    }

    @Test
    fun `an empty source list stays empty regardless of query`() {
        assertEquals(emptyList<SmartActionApps.Entry>(), SmartActionApps.filter(emptyList(), "call"))
        assertEquals(emptyList<SmartActionApps.Entry>(), SmartActionApps.filter(emptyList(), ""))
    }
}
