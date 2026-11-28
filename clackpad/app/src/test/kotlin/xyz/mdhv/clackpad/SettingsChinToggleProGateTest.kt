package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pro-gate for the "Show bottom chin" toggle (`chin_on`) in [SettingsActivity.buildAppearance].
 *
 * Root cause this covers: the engine-level formula duplicated in
 * [KbConfig.portraitCanvasHeight], `HorizKeebService`'s own height calc and
 * keyboard.html's `chinShown()` is `chinOn || !pro` — for any non-Pro user
 * `!pro` is already true, so the chin is shown no matter what `chin_on` is
 * set to. Before this fix, Settings rendered `chin_on` as a fully live,
 * interactive [boolCar] for every user, silently letting free users flip a
 * control that could never actually hide the chin. It must render the same
 * dimmed, PRO-badged [proLockedRow] treatment already used for
 * `trackball_lively` and `chin_text` right next to it, and only become the
 * live toggle once Pro is unlocked.
 *
 * Reaches `buildAppearance` via reflection, same seam as
 * [SettingsTrackpadShapePickerTest] / [SettingsSliderReadoutAndHoldCalibratorTest],
 * since `onCreate()`'s full settings UI (billing, WebView preview, ...)
 * isn't needed here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsChinToggleProGateTest {

    private fun buildActivityWithPrefs(pro: Boolean): Pair<SettingsActivity, android.content.SharedPreferences> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_chingate_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("pro_unlocked", pro).apply()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        return activity to prefs
    }

    private fun buildAppearanceSection(activity: SettingsActivity): LinearLayout {
        val method = SettingsActivity::class.java.getDeclaredMethod("buildAppearance", Float::class.javaPrimitiveType)
        method.isAccessible = true
        method.invoke(activity, 1f)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        return contentField.get(activity) as LinearLayout
    }

    private fun findTextByLabel(view: View, text: String): TextView? {
        if (view is TextView && view.text.toString() == text) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findTextByLabel(view.getChildAt(i), text)?.let { return it }
            }
        }
        return null
    }

    /** Every TextView's text within [view], in tree order — used to inspect
     *  just the "Show bottom chin" row's own children, not the whole section. */
    private fun textsIn(view: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out.add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return out
    }

    private fun clickableAncestor(v: View): View {
        var cur: View = v
        while (!cur.isClickable) cur = (cur.parent as View)
        return cur
    }

    @Test
    fun `free user sees a PRO-locked row instead of a live toggle`() {
        val (activity, _) = buildActivityWithPrefs(pro = false)
        val root = buildAppearanceSection(activity)

        val label = findTextByLabel(root, "Show bottom chin")
            ?: error("expected a 'Show bottom chin' row even when locked")
        val row = label.parent as ViewGroup

        assertTrue("the locked row itself must be clickable (drives the upsell)", row.isClickable)
        assertTrue("expected the PRO badge next to the label", textsIn(row).contains("PRO"))
        assertFalse(
            "a free user must not see the live On/Off segmented control — it cannot actually hide the chin",
            textsIn(row).any { it == "On" || it == "Off" },
        )
    }

    @Test
    fun `pro user sees the live On slash Off toggle, not the PRO-locked row`() {
        val (activity, prefs) = buildActivityWithPrefs(pro = true)
        val root = buildAppearanceSection(activity)

        val label = findTextByLabel(root, "Show bottom chin")
            ?: error("expected a 'Show bottom chin' row for Pro users")
        val row = label.parent as ViewGroup

        assertFalse("a Pro user must not see the PRO badge on this row", textsIn(row).contains("PRO"))
        assertTrue("expected the live On/Off segmented control", textsIn(row).containsAll(listOf("Off", "On")))

        // And it's genuinely live: tapping "On" writes chin_on, same as any
        // other boolCar (mirrors SettingsTrackpadShapePickerTest's tap assertion).
        val onCell = findTextByLabel(row, "On") ?: error("no 'On' cell found")
        clickableAncestor(onCell).performClick()
        assertTrue("tapping 'On' must write chin_on=true", prefs.getBoolean("chin_on", false))
    }
}
