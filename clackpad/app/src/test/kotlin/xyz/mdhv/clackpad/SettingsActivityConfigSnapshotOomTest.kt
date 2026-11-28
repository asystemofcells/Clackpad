package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * crash-oom1 — a real on-device `OutOfMemoryError` inside [SettingsActivity.configJson],
 * thrown from [SettingsActivity.maybeSnapshotHistory]'s call in `onCreate`, made
 * Settings crash on every single launch from then on (a crash report: `Arrays.copyOf`
 * ← `StringBuilder.append` ← `JSONStringer.value` ← `JSONObject.writeTo`, requesting a
 * single ~144 MB `char[]`).
 *
 * Root cause: `configJson()` serialized `prefs.all` unscoped, which swept up its OWN
 * `cfg_hist_1`/`cfg_hist_2` bookkeeping keys — each already holding a full PRIOR
 * `configJson()` dump as a plain String preference. Every subsequent snapshot therefore
 * embedded the last one or two snapshots inside itself as an escaped JSON string:
 * exponential self-inclusion, roughly doubling on every single Settings open, with no
 * bound.
 *
 * These tests reach SettingsActivity's private methods via reflection (same seam as
 * [SettingsSliderReadoutAndHoldCalibratorTest]) instead of driving `onCreate()`'s full
 * settings UI.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsActivityConfigSnapshotOomTest {

    private lateinit var activity: SettingsActivity
    private lateinit var prefs: android.content.SharedPreferences

    private val configJsonMethod = SettingsActivity::class.java.getDeclaredMethod(
        "configJson", Set::class.java,
    ).apply { isAccessible = true }

    private val snapshotMethod = SettingsActivity::class.java.getDeclaredMethod(
        "maybeSnapshotHistory",
    ).apply { isAccessible = true }

    private fun configJson(): String = configJsonMethod.invoke(activity, emptySet<String>()) as String
    private fun snapshot() { snapshotMethod.invoke(activity) }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        prefs = context.getSharedPreferences("clackpad_oom_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        // No .create() — SettingsActivity.onCreate() builds the whole settings UI
        // (billing, WebView preview, ...) which these tests don't need; configJson()/
        // maybeSnapshotHistory() only ever touch the injected `prefs`.
        activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
    }

    @Test
    fun `configJson never embeds its own history bookkeeping keys`() {
        prefs.edit()
            .putString("cfg_hist_1", "{\"clackpad_config\":1,\"prefs\":{}}")
            .putLong("cfg_hist_1_ts", 123L)
            .putString("cfg_hist_2", "{\"clackpad_config\":1,\"prefs\":{}}")
            .putLong("cfg_hist_2_ts", 456L)
            .putBoolean("some_real_setting", true)
            .apply()

        val json = configJson()

        assertFalse("cfg_hist_1 must never be embedded in a snapshot", json.contains("cfg_hist_1"))
        assertFalse("cfg_hist_2 must never be embedded in a snapshot", json.contains("cfg_hist_2"))
        assertTrue("a genuine setting must still be exported", json.contains("some_real_setting"))
    }

    @Test
    fun `repeated snapshots across many settings changes never grow unbounded`() {
        // Before the fix this loop would double cfg_hist_1's size on every
        // iteration (each snapshot embeds the last one or two), reaching
        // megabytes within a couple dozen iterations. After the fix, every
        // snapshot is a fresh, small dump of the live settings only.
        var firstLen = -1
        for (i in 0 until 40) {
            prefs.edit().putInt("some_int_setting", i).apply()
            snapshot()
            val len = prefs.getString("cfg_hist_1", "")!!.length
            if (firstLen < 0) firstLen = len
            assertTrue(
                "cfg_hist_1 grew from $firstLen to $len bytes after $i snapshots — exponential self-inclusion regression",
                len < firstLen * 3 + 500,
            )
        }
    }

    @Test
    fun `an already-corrupted oversized cfg_hist entry is healed away, not reused`() {
        val corrupted = "x".repeat(2_000_000) // past MAX_HISTORY_JSON_LEN
        prefs.edit()
            .putString("cfg_hist_1", corrupted)
            .putLong("cfg_hist_1_ts", 999L)
            .putBoolean("a_setting", true)
            .apply()

        snapshot()

        val after = prefs.getString("cfg_hist_1", null)
        assertTrue(
            "the oversized cfg_hist_1 must be healed away (removed or replaced with a small snapshot), not left at ${after?.length} chars",
            after == null || after.length < 100_000,
        )
    }

    @Test
    fun `an outsized live config skips the history write instead of crashing`() {
        // Not reachable via cfg_hist_* anymore (excluded from configJson()),
        // but a defensive ceiling should still hold for any other future
        // cause of an outsized dump — skip the checkpoint, don't try to
        // persist an ever-growing blob to SharedPreferences.
        prefs.edit().putString("some_huge_unrelated_setting", "y".repeat(2_000_000)).apply()

        snapshot()

        assertNull(
            "an outsized config must not be written as a history checkpoint",
            prefs.getString("cfg_hist_1", null),
        )
    }

    @Test
    fun `an unchanged config does not duplicate the checkpoint`() {
        prefs.edit().putBoolean("a_setting", true).apply()
        snapshot()
        val first = prefs.getString("cfg_hist_1", null)
        val firstTs = prefs.getLong("cfg_hist_1_ts", 0L)

        snapshot() // nothing changed since — must be a no-op

        assertEquals(first, prefs.getString("cfg_hist_1", null))
        assertEquals(firstTs, prefs.getLong("cfg_hist_1_ts", 0L))
        assertNull("no second checkpoint should exist yet", prefs.getString("cfg_hist_2", null))
    }
}
