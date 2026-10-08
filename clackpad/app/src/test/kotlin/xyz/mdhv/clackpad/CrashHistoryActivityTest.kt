package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.aarso.crashrecovery.CrashRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

/**
 * CrashHistoryActivity — Settings → Advanced → "View crash history". This app has no
 * instrumentation/Espresso tests anywhere, so this follows DictionaryLandingTest's own
 * approach to testing a list-Activity under Robolectric: build the real Activity, seed
 * state through the actual public API it reads from ([CrashRecovery]) exactly as a real
 * crash would populate it, and assert on the rendered view tree and on the Intents handed
 * to `startActivity`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashHistoryActivityTest {

    private fun findAll(root: View): List<View> {
        val out = mutableListOf(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) out += findAll(root.getChildAt(i))
        return out
    }

    // Robolectric gives each test method a fresh Application/filesDir, but clearing first
    // keeps this test file honest about that rather than relying on it implicitly.
    @Before
    fun clearAnyPriorHistory() {
        CrashRecovery.clearHistory(RuntimeEnvironment.getApplication())
    }

    /**
     * Captures a real crash through the same public entry point an app's own init code
     * would use ([CrashRecovery.captureInitError]), so these fixtures land in
     * [CrashRecovery.history] exactly the way a genuine crash would — not as hand-built
     * files. The short real sleep keeps two calls seeded back-to-back from ever landing in
     * the same millisecond, which would otherwise collide on CrashRecovery's
     * one-file-per-timestamp layout and silently overwrite one entry with another.
     */
    private fun seedCrash(message: String) {
        CrashRecovery.captureInitError(RuntimeEnvironment.getApplication(), "Clackpad", IllegalStateException(message))
        Thread.sleep(2)
    }

    private fun buildActivity(): CrashHistoryActivity =
        Robolectric.buildActivity(CrashHistoryActivity::class.java).setup().get()

    /** Walks up from [start] to the nearest clickable ancestor — the row's own
     *  summary container, for a headline TextView that isn't itself clickable. */
    private fun clickableAncestor(start: View): View {
        var v = start
        while (!v.isClickable) v = v.parent as View
        return v
    }

    @Test
    fun `an empty history shows the empty state and offers no bulk actions`() {
        val activity = buildActivity()
        val all = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
        assertTrue(
            "expected the empty-history message",
            all.any { it.text.toString().startsWith("No crashes recorded") },
        )
        assertFalse("must not offer Email all with nothing to send", all.any { it.text.toString() == "Email all" })
        assertFalse("must not offer Clear all with nothing to clear", all.any { it.text.toString() == "Clear all" })
    }

    @Test
    fun `captured crashes render newest first, each with a headline and a relative time`() {
        seedCrash("first boom")
        seedCrash("second boom")
        val activity = buildActivity()

        val texts = findAll(activity.listHolderForTest()).filterIsInstance<TextView>().map { it.text.toString() }
        // Each collapsed row's full-report TextView is still present in the view tree
        // (GONE, not removed) and ALSO contains "boom" (it's inside the report body's
        // own "Message: ... boom" line) — a loose `.contains("boom")` filter picks up
        // both the headline and that hidden detail text for every row. Match the
        // headline's own exact shape instead ("IllegalStateException: ...") so only
        // the real headline TextViews are counted.
        val headlines = texts.filter { it.contains("boom") && it.startsWith("IllegalStateException:") }
        assertEquals(
            "the newest capture must lead the list",
            listOf("IllegalStateException: second boom", "IllegalStateException: first boom"),
            headlines,
        )
        assertTrue("expected a relative-time label under each headline", texts.any { it.contains("just now") })
    }

    @Test
    fun `a row is collapsed by default and expands on tap to reveal its full report`() {
        seedCrash("expand me")
        val activity = buildActivity()

        val fullReportView = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .firstOrNull { it.text.toString().startsWith("=== Crash report") }
        assertNotNull("the full report text must exist in the row even before it's expanded", fullReportView)
        val detail = fullReportView!!.parent as View
        assertEquals("collapsed by default", View.GONE, detail.visibility)

        val headline = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "IllegalStateException: expand me" }
        clickableAncestor(headline).performClick()

        assertEquals("tapping the row must reveal the full report", View.VISIBLE, detail.visibility)
    }

    @Test
    fun `Email this one reuses CrashRecoveryActivity's mailto Intent shape, body set to that report`() {
        seedCrash("email me")
        val activity = buildActivity()

        val headline = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "IllegalStateException: email me" }
        clickableAncestor(headline).performClick() // expand, to reach this row's own actions

        findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "Email this one" }
            .performClick()

        val chooser = shadowOf(activity).nextStartedActivity
        assertNotNull("expected an Intent.createChooser hand-off", chooser)
        assertEquals(Intent.ACTION_CHOOSER, chooser!!.action)
        val mail = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull(mail)
        assertEquals(Intent.ACTION_SENDTO, mail!!.action)
        assertEquals("mailto:", mail.data.toString())
        assertEquals("clackpad@asystemofcells.com", mail.getStringArrayExtra(Intent.EXTRA_EMAIL)?.firstOrNull())
        assertTrue(mail.getStringExtra(Intent.EXTRA_TEXT)!!.contains("email me"))
    }

    @Test
    fun `Email all covers every captured report in one Intent`() {
        seedCrash("alpha")
        seedCrash("beta")
        val activity = buildActivity()

        findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "Email all" }
            .performClick()

        val chooser = shadowOf(activity).nextStartedActivity!!
        val mail = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        val body = mail.getStringExtra(Intent.EXTRA_TEXT)!!
        assertTrue("expected both reports in the combined body", body.contains("alpha") && body.contains("beta"))
        assertEquals("clackpad@asystemofcells.com", mail.getStringArrayExtra(Intent.EXTRA_EMAIL)?.firstOrNull())
    }

    @Test
    fun `Clear all, once confirmed, empties the history and falls back to the empty state`() {
        seedCrash("to be cleared")
        val activity = buildActivity()

        findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "Clear all" }
            .performClick()

        val dialog = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue("history must actually be empty now", CrashRecovery.history(activity).isEmpty())
        val all = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
        assertTrue(
            "expected the screen to fall back to the empty state",
            all.any { it.text.toString().startsWith("No crashes recorded") },
        )
    }

    @Test
    fun `Remove, once confirmed, deletes just that one entry`() {
        seedCrash("keep me")
        seedCrash("remove me")
        val activity = buildActivity()

        val headline = findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "IllegalStateException: remove me" }
        clickableAncestor(headline).performClick() // expand to reach Remove

        findAll(activity.listHolderForTest()).filterIsInstance<TextView>()
            .first { it.text.toString() == "Remove" }
            .performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        val remaining = CrashRecovery.history(activity)
        assertEquals(1, remaining.size)
        assertEquals("IllegalStateException: keep me", remaining.single().headline)
    }
}
