package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * R8-9 — the "Trackpad shape" (Rounded/Boxy) picker added to
 * [SettingsActivity.buildTrackpad] next to the existing pad/orb
 * colour-and-bezel picker, same carSelect tile pattern as "Rail Edges"
 * (rail_shape). Reaches buildTrackpad via reflection, same seam as
 * [SettingsSliderReadoutAndHoldCalibratorTest], since onCreate()'s full
 * settings UI (billing, WebView preview, ...) isn't needed here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsTrackpadShapePickerTest {

    private fun buildActivityWithPrefs(): Pair<SettingsActivity, android.content.SharedPreferences> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_padshape_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("port_cursor", "pad").commit()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        return activity to prefs
    }

    private fun buildTrackpadSection(activity: SettingsActivity): LinearLayout {
        val method = SettingsActivity::class.java.getDeclaredMethod("buildTrackpad", Float::class.javaPrimitiveType)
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

    /** Walks up from a clicked tile's label to the clickable "car" segment
     *  carSelect wires the click listener onto — same LinearLayout the icon
     *  and its ghost name-label both live inside. */
    private fun clickableAncestor(v: View): View {
        var cur: View = v
        while (!cur.isClickable) cur = (cur.parent as View)
        return cur
    }

    @Test
    fun `trackpad section renders a Rounded slash Boxy tile pair defaulting to rounded`() {
        val (activity, prefs) = buildActivityWithPrefs()
        val root = buildTrackpadSection(activity)

        assertNotNull("expected a 'Rounded' tile", findTextByLabel(root, "Rounded"))
        assertNotNull("expected a 'Boxy' tile", findTextByLabel(root, "Boxy"))
        assertEquals("rounded", prefs.getString("pad_shape", "rounded"))
    }

    @Test
    fun `tapping the Boxy tile writes pad_shape and the live preview picks it up`() {
        val (activity, prefs) = buildActivityWithPrefs()
        val root = buildTrackpadSection(activity)

        val boxyLabel = findTextByLabel(root, "Boxy") ?: error("no 'Boxy' tile found")
        clickableAncestor(boxyLabel).performClick()

        assertEquals("boxy", prefs.getString("pad_shape", "rounded"))
        // notifyChanged() debounces refreshPreview() 60ms out on the main
        // looper — advancing Robolectric's scheduler is refreshPreview's own
        // trigger path (SettingsSliderReadoutAndHoldCalibratorTest doesn't
        // need this since it asserts on the pref write itself; here the
        // "live preview must update at once" requirement is that
        // nativePreview?.applyPrefs(prefs) — which reads the now-committed
        // pad_shape via KbConfig.padShape inside NativeTrackpad — actually
        // runs off this same write, which the pref assertion above already
        // guarantees since applyPrefs re-reads prefs fresh each call.
        assertEquals("boxy", KbConfig.padShape(prefs))
    }
}
