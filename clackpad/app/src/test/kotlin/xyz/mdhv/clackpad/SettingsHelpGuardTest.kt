package xyz.mdhv.clackpad

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The Settings help diet (docs/SETTINGS_HELP_AUDIT.md): Settings carries NO explanatory prose.
 * Labels name the option; the only help is a small (i) on the handful of options where a wrong
 * guess has consequences, and its text lives in a dialog, never on the page.
 *
 * Builds every real section (free and Pro) and fails if
 *  - any TextView outside [ALLOWED_PROSE] reads as an explanatory paragraph,
 *  - the (i) icons are not EXACTLY [KEPT_HELP] (adding help later is a deliberate edit here),
 *  - an (i) is under 48dp, lacks its "About ..." description, or shows more than two short sentences,
 *  - the kept help is more than 5% of the interactive options.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsHelpGuardTest {

    companion object {
        /** The ONLY options that carry help, by section. Each is a consequence a user cannot guess from the label. */
        val KEPT_HELP: Map<String, Set<String>> = mapOf(
            // Reduce motion's automatic Battery Saver rule; the custom grid's "every letter once" consequence
            "keys" to setOf("About Auto-reduce motion in Battery Saver", "About Custom Grid"),
            // the trackpad row's drag-to-edit gestures and its 4-per-side limit
            "appearance" to setOf("About Trackpad Row"),
            // the 3-times learning threshold, what is never learned, and that backups include it
            "typing" to setOf("About Learn my vernacular"),
            // what BYO AI sends where, and that the key stays on the device
            "ai" to setOf("About Bring Your Own AI"),
            // the recovery layer's retention + privacy; never-learn vs incognito semantics
            "privacy" to setOf("About Text recovery", "About Per-app rules", "About Analytics & Trends"),
        )

        /** Licence notices moved to the Licences screen (LicencesActivity, covered by LicenceCatalogTest),
         *  so About carries no licence (i) icons any more. */
        val LEGAL_NOTICES: Set<String> = emptySet()

        /** Section ids in the order Settings lists them. */
        val SECTION_IDS = listOf(
            "setup", "keys", "appearance", "trackpad", "gestures", "typing",
            "feedback", "gifs", "ai", "privacy", "advanced", "about",
        )

        /**
         * Text that is long on purpose and is NOT help: licence attributions (About), state-dependent
         * status lines (what is true right now), consent/commerce disclosures and brand captions.
         * Matched by prefix so a count or name inside the line may vary.
         */
        val ALLOWED_PROSE: List<String> = listOf(
            // About: the house card's brand tagline (HouseBrand.STEM_LINE)
            "Cells interlinked within one stem.",
            // About > Licenses & Attribution (required attribution lines and the notices themselves)
            "Word meanings, synonyms and antonyms come from Princeton WordNet",
            "Wordbook review scheduling uses FSRS-6",
            "The Notes graph and the word graph are drawn with AntV G6",
            "The AI tab's tone cards are lettered in Inter Light",
            "Dictionary lookup for German, French, Italian, Spanish",
            "Japanese dictionary data is from JMdict",
            "Next-word suggestions use word-pair statistics",
            "Language tile letters: Noto Sans",
            "Icons: Streamline",
            // the model catalogue's own licence note on a tile
            "Gemma Terms of Use",
            // About: the Tip Jar card's caption (commerce, not help)
            "If Clackpad's useful to you",
            // Advanced > Keyboard Engine: the live latency readout (state)
            "Native ",
            "WebView ",
            // empty / absent states: "No per-app rules yet.", "Nothing here yet.", "Nooz isn't installed."
            "No ",
            "Nothing ",
            "Nooz isn't installed",
            "+ ",
            "Thank you for supporting Clackpad",
            "Follows the system language",
            // status of the device / of a model / of the log (state, not help)
            "Gemini Nano is available on this device",
            "Gemini Nano isn't available on this chipset",
            "Runs on your endpoint",
            "Runs on your downloaded model",
            "Not usable on this device",
            "Not usable by Clackpad",
            "Status: ready",
            // Pro: purchase disclosure
            "Clackpad is free forever",
            "Pro unlock",
            "*  ",
            "Unlock Clackpad Pro",
            "Hide the chin watermark",
            "Custom chin skins",
            "Custom colours everywhere",
            "Design and use your own key sound effects",
            "On-device AI tools where supported",
            "Marble & glowing trackball finishes",
            // custom-grid editor state: grid size, validity, a fixed key left out (what is true right now)
            "✓ valid",
            "⚠ ",
            "✓ Contrast",
            "⚠ Contrast",
            // brand caption on the Advanced gear card (not help)
            "Clackpad never really stops working for you",
            // required: the debug-only log is empty in release builds
            "Not recorded in release builds",
        )

        private val GRID_SIZE = Regex("^\\d+ rows? × \\d+ columns?")

        /** A label is short; explanatory prose runs on or has sentence punctuation. */
        fun looksLikeProse(text: String): Boolean {
            val t = text.trim()
            // a short sentence ("Tap the card to flip it.") is still a sentence
            if (t.length >= 16 && t.split(Regex("\\s+")).size >= 3 && Regex("[.!?]$").containsMatchIn(t)) return true
            if (t.length < 28) return false
            val words = t.split(Regex("\\s+")).size
            return words >= 9 || Regex("[.!?;] |\\s[—–-]\\s").containsMatchIn(t) || t.contains('\n')
        }

        fun sentenceCount(text: String): Int =
            Regex("[.!?](\\s|$)").findAll(text.trim()).count().coerceAtLeast(1)
    }

    private fun create(pro: Boolean): SettingsActivity {
        val app = RuntimeEnvironment.getApplication()
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(app)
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
        return controller.get()
    }

    private fun holderOf(activity: SettingsActivity): LinearLayout {
        val f = SettingsActivity::class.java.getDeclaredField("contentHolder")
        f.isAccessible = true
        return f.get(activity) as LinearLayout
    }

    private fun show(activity: SettingsActivity, id: String): LinearLayout {
        val m = SettingsActivity::class.java.getDeclaredMethod("showSection", String::class.java)
        m.isAccessible = true
        m.invoke(activity, id)
        shadowOf(Looper.getMainLooper()).idle()
        val holder = holderOf(activity)
        val w = activity.resources.displayMetrics.widthPixels
        holder.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        holder.layout(0, 0, w, holder.measuredHeight)
        return holder
    }

    private fun all(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    private fun infoIcons(root: View, tag: String) = all(root).filter { it.tag == tag }.toList()

    @Test
    fun `no section carries an explanatory paragraph`() {
        val offenders = ArrayList<String>()
        for (pro in listOf(false, true)) {
            val activity = create(pro)
            for (id in SECTION_IDS) {
                val holder = show(activity, id)
                all(holder)
                    .filterIsInstance<TextView>()
                    .filter { it !is EditText }
                    .map { it.text?.toString().orEmpty() }
                    .filter { looksLikeProse(it) }
                    .filter { text -> ALLOWED_PROSE.none { text.startsWith(it) } && !GRID_SIZE.containsMatchIn(text) }
                    // an attribution LINK ("Tatoeba — contributors (CC BY 2.0 FR)  ↗") names a licence; it explains nothing
                    .filter { text -> !text.trimEnd().endsWith("↗") }
                    .forEach { offenders += "[$id pro=$pro] $it" }
            }
        }
        assertTrue(
            "Settings pages still carry help text; remove it, or (only for a status/legal line) add it to " +
                "ALLOWED_PROSE:\n" + offenders.distinct().joinToString("\n"),
            offenders.isEmpty(),
        )
    }

    @Test
    fun `the (i) icons are exactly the kept list`() {
        for (pro in listOf(false, true)) {
            val activity = create(pro)
            val seenHelp = HashSet<String>()
            val seenLegal = HashSet<String>()
            for (id in SECTION_IDS) {
                val holder = show(activity, id)
                val help = infoIcons(holder, SettingsActivity.INFO_TAG).map { it.contentDescription.toString() }.toSet()
                assertEquals("help (i) icons in Settings > $id (pro=$pro)", KEPT_HELP[id] ?: emptySet<String>(), help)
                seenHelp += help
                seenLegal += infoIcons(holder, SettingsActivity.INFO_LEGAL_TAG).map { it.contentDescription.toString() }
            }
            assertEquals(KEPT_HELP.values.flatten().toSet(), seenHelp)
            assertEquals(LEGAL_NOTICES, seenLegal)
        }
    }

    @Test
    fun `every (i) is a 48dp target with a description and a short dialog`() {
        val activity = create(pro = true)
        val d = activity.resources.displayMetrics.density
        for (id in SECTION_IDS) {
            val holder = show(activity, id)
            for (tag in listOf(SettingsActivity.INFO_TAG, SettingsActivity.INFO_LEGAL_TAG)) {
                for (icon in infoIcons(holder, tag)) {
                    val desc = icon.contentDescription?.toString().orEmpty()
                    assertTrue("(i) needs an 'About <option>' description, was '$desc'", desc.startsWith("About ") && desc.length > 6)
                    assertTrue("(i) '$desc' must be >= 48dp wide, was ${icon.measuredWidth / d}dp", icon.measuredWidth >= (48 * d).toInt())
                    assertTrue("(i) '$desc' must be >= 48dp tall, was ${icon.measuredHeight / d}dp", icon.measuredHeight >= (48 * d).toInt())
                    assertTrue("(i) '$desc' must be clickable", icon.isClickable)
                    icon.performClick()
                    val dialog = ShadowDialog.getLatestDialog() as AlertDialog
                    val message = dialog.findViewById<TextView>(android.R.id.message).text.toString()
                    assertTrue("'$desc' dialog is empty", message.isNotBlank())
                    if (tag == SettingsActivity.INFO_TAG) {
                        assertTrue("'$desc' help must be at most two sentences: $message", sentenceCount(message) <= 2)
                        assertTrue("'$desc' help must stay short (<= 230 chars): $message", message.length <= 230)
                    }
                    dialog.dismiss()
                }
            }
        }
    }

    @Test
    fun `kept help is at most five percent of the interactive options`() {
        var options = 0
        var helps = 0
        for (pro in listOf(false, true)) {
            val activity = create(pro)
            var optionsHere = 0
            var helpsHere = 0
            val perSection = ArrayList<String>()
            for (id in SECTION_IDS) {
                val holder = show(activity, id)
                val o = all(holder).count { it.tag == SettingsActivity.OPTION_TAG }
                val h = infoIcons(holder, SettingsActivity.INFO_TAG).size
                optionsHere += o; helpsHere += h
                perSection += "$id=$o/$h"
            }
            println("SettingsHelpGuard pro=$pro options/help per section: ${perSection.joinToString(" ")}")
            println("SettingsHelpGuard pro=$pro: $helpsHere help (i) / $optionsHere options = ${"%.2f".format(100.0 * helpsHere / optionsHere)}%")
            options = maxOf(options, optionsHere)
            helps = maxOf(helps, helpsHere)
            assertTrue("kept help ($helpsHere) is over 5% of $optionsHere options (pro=$pro)", helpsHere * 20 <= optionsHere)
        }
        assertTrue(options > 100)
        assertTrue(helps > 0)
    }

    @Test
    fun `the prose heuristic catches the help strings the diet removed`() {
        val removed = listOf(
            "Tap the card to flip it.",
            "Shows a floating bubble above each key when tapped.",
            "Colour of the swipe/glide trail.",
            "Max gap between two taps to count as a double-tap.",
            "Type a word 3 times and autocorrect stops fixing it.",
            "Scales the magnified word/emoji strip.",
            "Plain text labels, or Mac control/option glyphs.",
            "Saves all settings as a .json, or loads one back.",
            "No search, no network, no third party. Add them from your gallery.",
            "Stored on-device only.",
            "Off removes the word/emoji strip entirely; the keyboard gets shorter.",
            "Every crash Clackpad recorded on this device.",
        )
        for (text in removed) assertTrue("should read as help: $text", looksLikeProse(text))
        // and plain labels / values must not
        for (label in listOf("Auto-reduce motion in Battery Saver", "Enable system pointer (Shizuku, optional)",
            "Healthy at or above", "Keep until cleared", "Mouse clicks (needs Shizuku)", "Each sentence · on-device"))
            assertTrue("should read as a label: $label", !looksLikeProse(label))
    }
}
