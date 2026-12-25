package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * A Pro-locked control in the tools panel (the AI tab's tone cards) must
 * land on Settings' Clackpad Pro card itself, not the top of Advanced with
 * the card several screens down: [ToolsHost.openProSettings] sends the
 * section, the "Clackpad Pro" header anchor and the perk's name, and
 * Settings turns the first two into its anchor scroll — also when a
 * keyboard-launched Settings is already alive, via onNewIntent.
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

    private val reuseFlags = Intent.FLAG_ACTIVITY_SINGLE_TOP

    @Test
    fun `a section or anchor deep link reuses a live Settings instance`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val host = toolsHostOf(service)

        host.openProSettings("AI rewriting")
        val pro = shadowOf(service).nextStartedActivity!!
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, pro.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(reuseFlags, pro.flags and reuseFlags)
        assertEquals("never CLEAR_TOP: it would finish Dictionary or the typing game opened from Settings",
            0, pro.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP)

        host.openSettingsSection("ai")
        val section = shadowOf(service).nextStartedActivity!!
        assertEquals(reuseFlags, section.flags and reuseFlags)
    }

    @Test
    fun `plain openSettings keeps its NEW_TASK-only launch`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        toolsHostOf(service).openSettings()

        val started = shadowOf(service).nextStartedActivity!!
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, started.flags)
        assertNull(started.getStringExtra("section"))
    }

    /** A Settings task the keyboard opened earlier (gear, then Home): live,
     *  on its home screen, and stopped. */
    private fun liveSettings(pro: Boolean): ActivityController<SettingsActivity> {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear()
            .putBoolean("tutorial_seen", true)
            .putBoolean("preview_enabled", false)
            .putBoolean("pro_unlocked", pro)
            .commit()
        val controller = Robolectric.buildActivity(
            SettingsActivity::class.java,
            Intent(app, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(currentSection(controller.get()))
        return controller.pause().stop()
    }

    private fun proLink() = Intent(RuntimeEnvironment.getApplication(), SettingsActivity::class.java)
        .putExtra("section", "advanced")
        .putExtra("anchor", "Clackpad Pro")
        .putExtra("pro_feature", "AI rewriting")

    /** What the platform does for a SINGLE_TOP launch into it (Settings on top of its task). */
    private fun deliver(controller: ActivityController<SettingsActivity>, link: Intent) {
        controller.newIntent(link).restart().resume()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun currentSection(activity: SettingsActivity): String? {
        val f = SettingsActivity::class.java.getDeclaredField("currentSection")
        f.isAccessible = true
        return f.get(activity) as String?
    }

    private fun findText(v: View, text: String): TextView? {
        if (v is TextView && v.text?.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { return it }
        return null
    }

    @Test
    fun `a deep link into a live Settings shows the Pro card and the Pro toast`() {
        val controller = liveSettings(pro = false)
        deliver(controller, proLink())
        val activity = controller.get()

        assertEquals("advanced", currentSection(activity))
        assertEquals("AI rewriting is part of Clackpad Pro", ShadowToast.getTextOfLatestToast())
        val header = findText(activity.window.decorView, "CLACKPAD PRO")
        assertNotNull("the Advanced section must be built", header)
        val scroll = header!!.parent.parent as ScrollView
        val d = activity.resources.displayMetrics.density
        assertTrue("the anchor must scroll down to the Pro card", scroll.scrollY > 0)
        assertEquals("scrolled to the Clackpad Pro header",
            (header.top - 12 * d).toInt(), scroll.scrollY)
        assertNull("the link is consumed once acted on", activity.intent.getStringExtra("pro_feature"))
    }

    @Test
    fun `a recreate after a deep link does not fire it again`() {
        val controller = liveSettings(pro = false)
        deliver(controller, proLink())
        ShadowToast.reset()

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("rotation must not re-toast", ShadowToast.getLatestToast())
        assertNull(controller.get().intent.getStringExtra("section"))
    }

    @Test
    fun `a config file opened from a file manager is imported once, not on every recreate`() {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear()
            .putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
        val uri = android.net.Uri.parse("content://xyz.mdhv.clackpad.test/config.json")
        val json = "{\"prefs\":{\"key_click\":{\"t\":\"b\",\"v\":true}}}"
        shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(json.toByteArray()))
        val controller = Robolectric.buildActivity(SettingsActivity::class.java,
            Intent(Intent.ACTION_VIEW, uri, app, SettingsActivity::class.java)).setup()
        shadowOf(Looper.getMainLooper()).idle()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        assertFalse("nothing is applied before the user says so", prefs.contains("key_click"))
        assertEquals(0, ShadowToast.shownToastCount())
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.getBoolean("key_click", false))
        assertEquals("Settings restored.", ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())

        controller.recreate()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("the import must not run again on recreate", 1, ShadowToast.shownToastCount())
    }

    private fun openFile(name: String, json: String): SharedPreferences {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false)
            .putString("snippets", "/mine=kept").commit()
        val uri = android.net.Uri.parse("content://xyz.mdhv.clackpad.test/$name")
        shadowOf(app.contentResolver).registerInputStream(uri, java.io.ByteArrayInputStream(json.toByteArray()))
        Robolectric.buildActivity(SettingsActivity::class.java,
            Intent(Intent.ACTION_VIEW, uri, app, SettingsActivity::class.java)).setup()
        shadowOf(Looper.getMainLooper()).idle()
        return prefs
    }

    @Test
    fun `an opened settings file says what it holds and Cancel keeps everything as it was`() {
        val prefs = openFile("other.json",
            "{\"prefs\":{\"snippets\":{\"t\":\"s\",\"v\":\"/x=y\"},\"key_click\":{\"t\":\"b\",\"v\":true}}}")
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val message = dialog.findViewById<TextView>(android.R.id.message).text.toString()
        assertTrue(message, message.contains("Settings in this file: 2") && message.contains("Snippets"))

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("/mine=kept", prefs.getString("snippets", null))
        assertFalse(prefs.contains("key_click"))
    }

    @Test
    fun `an opened layers file waits for Replace too`() {
        val prefs = openFile("layers.cpkeymap.json",
            "{\"schema\":\"clackpad-keymap/1\",\"layers\":[{\"id\":\"base\"},{\"id\":\"fn\",\"rows\":[[\"1\",\"tg:fn\"]]}]}")
        assertFalse(prefs.contains("keymap_v1"))
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(prefs.contains("keymap_v1"))
        assertTrue(prefs.getBoolean("keymap_on", false))
    }

    @Test
    fun `a deep link into a live Settings shows no Pro toast for a Pro user`() {
        val controller = liveSettings(pro = true)
        deliver(controller, proLink())

        assertEquals("advanced", currentSection(controller.get()))
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun `a bare section deep link into a live Settings opens that section`() {
        val controller = liveSettings(pro = false)
        deliver(controller, Intent(RuntimeEnvironment.getApplication(), SettingsActivity::class.java)
            .putExtra("section", "keys"))

        assertEquals("keys", currentSection(controller.get()))
        assertNull(ShadowToast.getLatestToast())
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
