package xyz.mdhv.clackpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What the real service keeps of the system clipboard: not a copy marked as sensitive, and nothing once history is off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClipHistoryPrivacyTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun copy(clip: ClipData) {
        (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun history(f: DeviceParityHarness.Fixture): List<String> {
        val arr = JSONArray(DeviceParityHarness.call(f.service, "doClipHistory") as String)
        return (0 until arr.length()).map { arr.getJSONObject(it).getString("text") }
    }

    @Test
    fun `a copy marked as sensitive is never stored`() {
        val f = DeviceParityHarness.build()
        copy(ClipData.newPlainText("note", "see you at nine"))
        copy(ClipSensitivity.mark(ClipData.newPlainText("password", "correct horse")))
        assertEquals(listOf("see you at nine"), history(f))
        assertFalse(SecretPrefs.get(prefs, "clip_history").contains("correct horse"))
    }

    @Test
    fun `a marked copy already on the clipboard is not picked up when the keyboard starts`() {
        copy(ClipSensitivity.mark(ClipData.newPlainText("password", "correct horse")))
        assertTrue(history(DeviceParityHarness.build()).isEmpty())
    }

    @Test
    fun `with history off nothing new is kept and only pinned clips stay`() {
        val f = DeviceParityHarness.build()
        copy(ClipData.newPlainText("a", "my address"))
        copy(ClipData.newPlainText("b", "a passing note"))
        val id = JSONArray(DeviceParityHarness.call(f.service, "doClipHistory") as String).getJSONObject(1).getString("id")
        DeviceParityHarness.call(f.service, "doClipPin", String::class.java to id,
            Boolean::class.javaPrimitiveType!! to true, Boolean::class.javaPrimitiveType!! to true)

        prefs.edit().putString("clip_expiry", "none").commit()
        copy(ClipData.newPlainText("c", "after the switch"))

        assertEquals(listOf("my address"), history(f))
        assertFalse(SecretPrefs.get(prefs, "clip_history").contains("passing"))
    }

    @Test
    fun `keep until cleared still keeps`() {
        val f = DeviceParityHarness.build { it.putString("clip_expiry", "off") }
        copy(ClipData.newPlainText("a", "kept"))
        assertEquals(listOf("kept"), history(f))
    }
}
