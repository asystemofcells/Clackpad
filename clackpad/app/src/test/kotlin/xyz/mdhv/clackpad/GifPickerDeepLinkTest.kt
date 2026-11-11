package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.os.Looper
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
import org.robolectric.annotation.GraphicsMode

/**
 * The GIF tab's Add tile is one tap into the system picker: [ToolsHost.openGifPicker] (HorizKeebService) starts Settings
 * at the "gifs" section with pick_gif=true, and SettingsActivity turns those extras into exactly one
 * ACTION_OPEN_DOCUMENT for image/gif (request code REQ_GIF), then clears them so a recreate (rotation, theme toggle)
 * or a later plain Settings open never reopens the picker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GifPickerDeepLinkTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val reqGif = 4805 // SettingsActivity.REQ_GIF

    private fun toolsHostOf(service: HorizKeebService): ToolsHost = DeviceParityHarness.field(service, "toolsHost") as ToolsHost

    private fun settings(vararg extras: Pair<String, Any>): ActivityController<SettingsActivity> {
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
        val i = Intent(app, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        for ((k, v) in extras) when (v) {
            is Boolean -> i.putExtra(k, v)
            is String -> i.putExtra(k, v)
        }
        return Robolectric.buildActivity(SettingsActivity::class.java, i).setup().also { shadowOf(Looper.getMainLooper()).idle() }
    }

    // ── the service side ─────────────────────────────────────────────────

    @Test
    fun `openGifPicker starts Settings at the gifs section with pick_gif`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        toolsHostOf(service).openGifPicker()

        val started = shadowOf(service).nextStartedActivity
        assertNotNull(started)
        assertEquals(SettingsActivity::class.java.name, started!!.component?.className)
        assertEquals("gifs", started.getStringExtra("section"))
        assertTrue(started.getBooleanExtra("pick_gif", false))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, started.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNull(shadowOf(service).nextStartedActivity)
    }

    @Test
    fun `openSettingsSection gifs alone never asks for the picker`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        toolsHostOf(service).openSettingsSection("gifs")

        val started = shadowOf(service).nextStartedActivity!!
        assertEquals("gifs", started.getStringExtra("section"))
        assertFalse(started.hasExtra("pick_gif"))
    }

    // ── the Settings side ────────────────────────────────────────────────

    @Test
    fun `Settings opened with section gifs and pick_gif opens the image gif document picker once`() {
        val ctl = settings("section" to "gifs", "pick_gif" to true)
        val shadow = shadowOf(ctl.get())

        val req = shadow.nextStartedActivityForResult
        assertNotNull("the picker was started for result", req)
        assertEquals(reqGif, req!!.requestCode)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, req.intent.action)
        assertEquals("image/gif", req.intent.type)
        assertTrue(req.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        assertNull("exactly one picker", shadow.nextStartedActivityForResult)
    }

    @Test
    fun `the extras are cleared, so a recreate does not reopen the picker`() {
        val ctl = settings("section" to "gifs", "pick_gif" to true)
        assertNotNull(shadowOf(ctl.get()).nextStartedActivityForResult)

        val live = ctl.get().intent
        assertFalse("pick_gif is consumed", live.hasExtra("pick_gif"))
        assertFalse("section is consumed", live.hasExtra("section"))

        // rotation / the live-preview toggle: recreate() re-runs onCreate with getIntent()
        ctl.recreate()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("no second picker after the recreate", shadowOf(ctl.get()).nextStartedActivityForResult)
    }

    @Test
    fun `pick_gif without the gifs section is ignored`() {
        val ctl = settings("section" to "keys", "pick_gif" to true)
        assertNull(shadowOf(ctl.get()).nextStartedActivityForResult)
        val plain = settings()
        assertNull(shadowOf(plain.get()).nextStartedActivityForResult)
    }

    @Test
    fun `a gifs deep link without pick_gif opens the section but not the picker`() {
        val ctl = settings("section" to "gifs")
        assertNull(shadowOf(ctl.get()).nextStartedActivityForResult)
    }

    @Test
    fun `a live Settings reached through onNewIntent also opens the picker once`() {
        val ctl = settings()
        assertNull(shadowOf(ctl.get()).nextStartedActivityForResult)

        ctl.newIntent(Intent(app, SettingsActivity::class.java).putExtra("section", "gifs").putExtra("pick_gif", true))
        shadowOf(Looper.getMainLooper()).idle()

        val shadow = shadowOf(ctl.get())
        val req = shadow.nextStartedActivityForResult
        assertNotNull(req)
        assertEquals(reqGif, req!!.requestCode)
        assertEquals("image/gif", req.intent.type)
        assertNull(shadow.nextStartedActivityForResult)
        assertFalse(ctl.get().intent.hasExtra("pick_gif"))
    }
}
