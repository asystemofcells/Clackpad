package xyz.mdhv.clackpad

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A Pro-locked control in the tools panel (the AI tab's tone cards) must
 * land on Settings' Clackpad Pro card itself, not the top of Advanced with
 * the card several screens down: [ToolsHost.openProSettings] sends the
 * section, the "Clackpad Pro" header anchor and the perk's name, and
 * Settings turns the first two into its anchor scroll.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProSettingsDeepLinkTest {

    private fun toolsHostOf(service: HorizKeebService): ToolsHost {
        val field = HorizKeebService::class.java.getDeclaredField("toolsHost")
        field.isAccessible = true
        return field.get(service) as ToolsHost
    }

    @Test
    fun `openProSettings launches Settings anchored at the Clackpad Pro card`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        toolsHostOf(service).openProSettings("AI rewriting")

        val started = shadowOf(service).nextStartedActivity
        assertNotNull(started)
        assertEquals(SettingsActivity::class.java.name, started!!.component?.className)
        assertEquals("advanced", started.getStringExtra("section"))
        assertEquals("Clackpad Pro", started.getStringExtra("anchor"))
        assertEquals("AI rewriting", started.getStringExtra("pro_feature"))
    }

    @Test
    fun `openSettingsSection still sends a bare section`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        toolsHostOf(service).openSettingsSection("ai")

        val started = shadowOf(service).nextStartedActivity!!
        assertEquals("ai", started.getStringExtra("section"))
        assertNull(started.getStringExtra("anchor"))
        assertNull(started.getStringExtra("pro_feature"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun deepLinkTarget(intent: Intent): Pair<String, String?>? {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val m = SettingsActivity::class.java.getDeclaredMethod("deepLinkTarget", Intent::class.java)
        m.isAccessible = true
        return m.invoke(activity, intent) as Pair<String, String?>?
    }

    @Test
    fun `Settings reads the section and its header anchor from the intent`() {
        val pro = Intent().putExtra("section", "advanced").putExtra("anchor", "Clackpad Pro")
        assertEquals("advanced" to "Clackpad Pro", deepLinkTarget(pro))
        assertEquals("ai" to null, deepLinkTarget(Intent().putExtra("section", "ai")))
        assertNull(deepLinkTarget(Intent().putExtra("section", "nope").putExtra("anchor", "Clackpad Pro")))
    }
}
