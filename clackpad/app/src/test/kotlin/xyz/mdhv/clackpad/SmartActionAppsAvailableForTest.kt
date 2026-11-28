package xyz.mdhv.clackpad

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [SmartActionApps.availableFor] — the PackageManager-dependent half
 * [SmartActionApps]'s own class doc describes: Call and Messages are always
 * offered; WhatsApp/Telegram/Signal are only offered once
 * [android.content.pm.PackageManager.resolveActivity] actually resolves
 * their `https://wa.me/`/`https://t.me/`/`https://signal.me/` URI, exactly
 * the check this test drives via Robolectric's shadow PackageManager rather
 * than a real device. [SmartActionApps.filter]'s own pure logic has its own,
 * Robolectric-free coverage in [SmartActionAppsFilterTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmartActionAppsAvailableForTest {

    private val phone = "+918817837644"

    /** Registers a resolvable activity for `ACTION_VIEW` + [uri] — mirrors
     *  [SmartActionApps]'s own `resolvable()`, which builds exactly this
     *  Intent shape before asking the PackageManager about it. */
    private fun markInstalled(uri: String) {
        val pm = RuntimeEnvironment.getApplication().packageManager
        val resolveInfo = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.example.installed"
                name = "MainActivity"
            }
        }
        shadowOf(pm).addResolveInfoForIntent(Intent(Intent.ACTION_VIEW, Uri.parse(uri)), resolveInfo)
    }

    @Test
    fun `with nothing else installed, only Call and Messages are offered`() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        val entries = SmartActionApps.availableFor(phone, pm)
        assertEquals(listOf("Call", "Messages"), entries.map { it.label })
    }

    @Test
    fun `an installed WhatsApp is inserted in appLaunchChips' own order`() {
        markInstalled("https://wa.me/918817837644")
        val pm = RuntimeEnvironment.getApplication().packageManager
        val entries = SmartActionApps.availableFor(phone, pm)
        assertEquals(listOf("Call", "WhatsApp", "Messages"), entries.map { it.label })
    }

    @Test
    fun `every app installed offers the full five, in Call-WhatsApp-Messages-Telegram-Signal order`() {
        markInstalled("https://wa.me/918817837644")
        markInstalled("https://t.me/+918817837644")
        markInstalled("https://signal.me/#p/+918817837644")
        val pm = RuntimeEnvironment.getApplication().packageManager
        val entries = SmartActionApps.availableFor(phone, pm)
        assertEquals(listOf("Call", "WhatsApp", "Messages", "Telegram", "Signal"), entries.map { it.label })
    }

    @Test
    fun `Call's entry carries the exact tel URI appLaunchChips already builds`() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        val entries = SmartActionApps.availableFor(phone, pm)
        assertEquals("tel:+918817837644", entries.first { it.label == "Call" }.uri)
    }
}
