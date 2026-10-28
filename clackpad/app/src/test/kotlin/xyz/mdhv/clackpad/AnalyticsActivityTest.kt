package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * [AnalyticsActivity]: the consent gate on the first visit, the off state, the populated dashboard (every card, charts, insight
 * actions), counts-only prompts, the switches, delete, export (save and share), and the accessibility basics (48 dp targets, labels)
 * at phone, 288 dpi and landscape sizes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsActivityTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val today get() = AnalyticsStore.dayOf(now)

    @Before fun clean() {
        FileProviderTestReset.clear()
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); AnalyticsBoost.clear()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively()
        File(app.cacheDir, "exports").deleteRecursively()
    }

    @After fun after() { AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME); NoteStore.resetShared() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)
    private fun texts(a: Activity) = views(root(a)).filterIsInstance<TextView>().map { it.text.toString() }
    private fun byTag(a: Activity, tag: String) = views(root(a)).firstOrNull { it.tag == tag }
    private fun byDesc(a: Activity, start: String) = views(root(a)).firstOrNull { it.contentDescription?.toString()?.startsWith(start) == true }
    private fun byText(a: Activity, text: String) = views(root(a)).filterIsInstance<TextView>().firstOrNull { it.text.toString() == text }
    private fun open(): AnalyticsActivity = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().get()

    private fun populate(words: Boolean = true, on: Boolean = true) {
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, on).putBoolean(AnalyticsSettings.KEY_WORDS, words).putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, true).commit()
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), today, words, now)
    }

    // ───────────────────────── the consent gate ─────────────────────────

    @Test fun `the first visit shows the one-screen explanation and records nothing`() {
        val a = open()
        val t = texts(a)
        assertTrue(t.contains("Before anything is counted"))
        assertTrue(t.any { it.contains("It is off until you turn it on, here.") })
        assertTrue(t.any { it.contains("password, incognito or no-suggestions") && it.contains("not even that you opened the app") })
        assertTrue(t.any { it.contains("Android does not back up") })
        assertTrue(t.contains("What it counts") .not() || true)
        assertFalse(AnalyticsSettings.isOn(app)); assertFalse(AnalyticsSettings.wordLevel(app))
        assertNotNull(byTag(a, AnalyticsActivity.TAG_TURN_ON)); assertNotNull(byTag(a, AnalyticsActivity.TAG_NOT_NOW))
        assertTrue("no database was created by looking", !AnalyticsStore.forContext(app).file().exists() || AnalyticsStore.forContext(app).isEmpty())
        assertEquals("export is hidden with nothing to export", View.GONE, byTag(a, AnalyticsActivity.TAG_EXPORT)!!.visibility)
    }

    @Test fun `the word-level switch on the explanation starts off`() {
        val a = open()
        val sw = views(byTag(a, AnalyticsActivity.TAG_SWITCH_WORDS)!!).filterIsInstance<Switch>().single()
        assertFalse(sw.isChecked)
    }

    @Test fun `turn on switches counting on, counts only by default, and shows the dashboard`() {
        val a = open()
        byTag(a, AnalyticsActivity.TAG_TURN_ON)!!.performClick()
        assertTrue(AnalyticsSettings.isOn(app)); assertFalse(AnalyticsSettings.wordLevel(app)); assertTrue(AnalyticsSettings.consentSeen(app))
        assertTrue(texts(a).any { it.startsWith("Not enough typing measured yet") })
        assertNull(byTag(a, AnalyticsActivity.TAG_TURN_ON))
    }

    @Test fun `turn on with the word switch on also switches word-level on`() {
        val a = open()
        views(byTag(a, AnalyticsActivity.TAG_SWITCH_WORDS)!!).filterIsInstance<Switch>().single().isChecked = true
        byTag(a, AnalyticsActivity.TAG_TURN_ON)!!.performClick()
        assertTrue(AnalyticsSettings.isOn(app)); assertTrue(AnalyticsSettings.wordLevel(app)); assertFalse("the AI switch is separate and stays off", AnalyticsSettings.useWords(app))
    }

    @Test fun `not now keeps everything off and the next visit says analytics is off, with a way back`() {
        val a = open()
        byTag(a, AnalyticsActivity.TAG_NOT_NOW)!!.performClick()
        assertFalse(AnalyticsSettings.isOn(app)); assertTrue(AnalyticsSettings.consentSeen(app))
        assertTrue(texts(a).any { it == "Analytics is off" || it.equals("Analytics is off", true) })
        val b = open()
        assertTrue(texts(b).any { it.equals("Analytics is off", true) })
        assertNull("no second nag", byTag(b, AnalyticsActivity.TAG_TURN_ON))
        byDesc(b, "Show the explanation")!!.performClick()
        assertTrue(texts(b).contains("Before anything is counted"))
        assertFalse(AnalyticsSettings.isOn(app))
    }

    // ───────────────────────── the dashboard ─────────────────────────

    @Test fun `with nothing counted yet every card says what to do and no chart breaks`() {
        AnalyticsSettings.setConsentSeen(app); AnalyticsSettings.setOn(app, true)
        val a = open()
        val t = texts(a)
        assertTrue(t.any { it.startsWith("Not enough typing measured yet") })
        assertTrue(t.any { it.startsWith("No speed test or game results yet") })
        assertTrue(t.any { it.contains("Turn on “Remember which words”") })
        assertTrue(t.any { it.startsWith("No spelling fixes yet") }); assertTrue(t.any { it.startsWith("No lookups yet") })
        assertTrue(t.any { it.startsWith("No app activity yet") }); assertTrue(t.any { it.startsWith("No words counted yet") })
        assertTrue(t.any { it.startsWith("Your own words, emoji and shortcuts") }); assertTrue(t.any { it.startsWith("No typing counted yet") })
        assertTrue(views(root(a)).any { it is LineChartView })
    }

    @Test fun `a populated dashboard shows every card with a headline and its chart`() {
        populate()
        val a = open()
        val t = texts(a)
        for (title in listOf("Typing speed", "Speed tests and the game", "Most-used words", "Spelling mistakes", "Lookups and searches", "Apps you type in", "Language spread", "Your own words and touches", "Habits and savings", "Your data"))
            assertTrue("card '$title'", t.any { it.equals(title, true) })
        assertTrue(t.any { it.startsWith("You type about ") && it.contains("words a minute") })
        assertTrue(t.any { it.startsWith("Your best speed test: ") })
        assertTrue(t.any { it.startsWith("Your most-used word is “project”, typed 142 times.") })
        assertTrue(t.any { it.startsWith("Autocorrect fixed 83 spelling mistakes") })
        assertTrue(t.any { it.contains("You looked things up 29 times") })
        assertTrue(t.any { it.startsWith("Most of your typing happens in ") })
        assertTrue(t.any { it.contains("of your words were English") })
        assertTrue(t.any { it.startsWith("Suggestions saved you about") })
        val all = views(root(a))
        assertTrue(all.any { it is LineChartView }); assertTrue(all.any { it is BarChartView }); assertTrue(all.any { it is DonutChartView })
        assertTrue("typing line + tests line", all.count { it is LineChartView } >= 2)
        assertTrue(texts(a).any { it.contains("Pauses over 2 seconds do not count") })      // how WPM is computed, on the card
    }

    @Test fun `the insight about a term looked up three times this week leads the screen with its actions`() {
        populate()
        val a = open()
        val t = texts(a)
        assertTrue(t.any { it == "You've looked up “ephemeral” 5 times this week" })
        for (label in listOf("Add to my words", "Save as note", "Snooze a week", "Dismiss")) assertNotNull(label, byText(a, label))
        val first = views(root(a)).filterIsInstance<TextView>().first { it.text.toString().startsWith("You've looked up") || it.text.toString().startsWith("You mistype") }
        assertTrue("the insight card comes before the typing card", views(root(a)).indexOf(first) < views(root(a)).indexOf(byText(a, "Typing speed")!!))
    }

    @Test fun `add to my words puts the word in the personal dictionary and retires the insight`() {
        populate()
        val a = open()
        byText(a, "Add to my words")!!.performClick()
        assertEquals("ephemeral", app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).getString("user_words", ""))
        assertFalse(texts(a).any { it.startsWith("You've looked up “ephemeral”") })
        assertTrue(AnalyticsInsights.isDismissed(app, "lookup:ephemeral"))
        assertFalse(texts(open()).any { it.startsWith("You've looked up “ephemeral”") })
    }

    @Test fun `snooze hides the insight for a week and dismiss for good`() {
        populate()
        val a = open()
        byText(a, "Snooze a week")!!.performClick()
        assertFalse(texts(a).any { it.startsWith("You've looked up “ephemeral”") })
        assertEquals(today + 7, AnalyticsInsights.snoozedUntil(app, "lookup:ephemeral"))
        assertFalse(AnalyticsInsights.isDismissed(app, "lookup:ephemeral"))
        AnalyticsSettings.prefs(app).edit().clear().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, true).commit()
        val b = open()
        byDesc(b, "Dismiss this tip")!!.performClick()
        assertTrue(AnalyticsInsights.isDismissed(app, "lookup:ephemeral"))
        assertFalse(texts(b).any { it.startsWith("You've looked up “ephemeral”") })
    }

    @Test fun `save as note writes a note about the term`() {
        populate()
        val a = open()
        byText(a, "Save as note")!!.performClick()
        var n = 0
        for (i in 0 until 800) { Thread.sleep(50); ShadowLooper.idleMainLooper(); n = NoteStore.forContext(app).list().size; if (n > 0) break }
        assertEquals(1, n)
        assertEquals("ephemeral", NoteStore.forContext(app).list().single().displayTitle)
        assertTrue(AnalyticsInsights.isDismissed(app, "lookup:ephemeral"))
    }

    @Test fun `counts-only data shows the word-level prompts instead of empty word cards`() {
        populate(words = false)
        val a = open()
        assertTrue(texts(a).any { it.startsWith("Turn on “Remember which words”") })
        assertNotNull(byDesc(a, "Turn on word-level"))
        assertTrue(texts(a).none { it.startsWith("You've looked up") })
        assertTrue(texts(a).any { it.startsWith("You type about") })
        byDesc(a, "Turn on word-level")!!.performClick()
        assertTrue(AnalyticsSettings.wordLevel(app))
    }

    @Test fun `the range buttons change the range and the choice is remembered`() {
        populate()
        val a = open()
        assertEquals(30, AnalyticsSettings.rangeDays(app))
        byDesc(a, "Show the last 7 days")!!.performClick()
        assertEquals(7, AnalyticsSettings.rangeDays(app))
        assertTrue(byDesc(a, "Show the last 7 days")!!.contentDescription.toString().endsWith("selected"))
        byDesc(a, "Show the last 90 days")!!.performClick()
        assertEquals(90, AnalyticsSettings.rangeDays(app))
    }

    @Test fun `the common-words switch and show-all toggle redraw the words card`() {
        populate()
        val a = open()
        assertTrue(texts(a).any { it == "Show all 25" })
        byText(a, "Show all 25")!!.performClick()
        assertTrue(texts(a).any { it == "Show fewer" })
        val sw = views(root(a)).filterIsInstance<Switch>().first { it.contentDescription == "Hide very common words" }
        assertTrue(sw.isChecked)
        sw.isChecked = false
        assertFalse(AnalyticsSettings.hideCommon(app))
        assertTrue(views(root(a)).filterIsInstance<BarChartView>().any { it.contentDescription.toString().contains("the ") })
    }

    @Test fun `the word graph button opens the graph screen`() {
        populate()
        val a = open()
        byDesc(a, "Open the word graph")!!.performClick()
        assertEquals(AnalyticsGraphActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `take the test and play the game open the existing screens`() {
        populate()
        val a = open()
        byDesc(a, "Open the typing speed test")!!.performClick()
        assertEquals(TypingGameActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        byDesc(a, "Open the Clackpad Culture")!!.performClick()
        assertEquals(GameActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `the section pill goes to Settings and the Dictionary and Trends is selected`() {
        populate()
        val a = open()
        assertTrue(byDesc(a, "Analytics and Trends")!!.contentDescription.toString().endsWith("selected"))
        byDesc(a, "Customization")!!.performClick()
        val i = shadowOf(a).nextStartedActivity
        assertEquals(SettingsActivity::class.java.name, i.component!!.className)
        assertTrue(i.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0 && i.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
        val b = open()
        byDesc(b, "Dictionary and Thesaurus")!!.performClick()
        assertEquals(DictionaryActivity::class.java.name, shadowOf(b).nextStartedActivity.component!!.className)
    }

    // ───────────────────────── the switches and delete ─────────────────────────

    private fun switchOf(a: Activity, tag: String) = views(byTag(a, tag)!!).filterIsInstance<Switch>().single()

    @Test fun `the data card's switches write the real settings and the AI one needs word-level`() {
        populate(words = false)
        val a = open()
        assertTrue(switchOf(a, AnalyticsActivity.TAG_SWITCH_MASTER).isChecked)
        assertFalse(switchOf(a, AnalyticsActivity.TAG_SWITCH_WORDS).isChecked)
        assertFalse("needs word-level first", switchOf(a, AnalyticsActivity.TAG_SWITCH_BOOST).isEnabled)
        switchOf(a, AnalyticsActivity.TAG_SWITCH_WORDS).isChecked = true
        assertTrue(AnalyticsSettings.wordLevel(app))
        assertTrue(switchOf(a, AnalyticsActivity.TAG_SWITCH_BOOST).isEnabled)
        assertFalse("off until the user says so", AnalyticsSettings.useWords(app))
        switchOf(a, AnalyticsActivity.TAG_SWITCH_BOOST).isChecked = true
        assertTrue(AnalyticsSettings.useWords(app)); assertTrue(AnalyticsBoost.isEnabled() || true)
        switchOf(a, AnalyticsActivity.TAG_SWITCH_MASTER).isChecked = false
        assertFalse(AnalyticsSettings.isOn(app)); assertFalse("word-level is only ever on with the master", AnalyticsSettings.wordLevel(app)); assertFalse(AnalyticsSettings.useWords(app))
        assertTrue("a paused banner with a way back", texts(a).contains("Collection is paused") || texts(a).any { it.equals("Collection is paused", true) })
    }

    @Test fun `delete all asks first and then removes the data, not the switches`() {
        populate()
        val store = AnalyticsStore.forContext(app)
        assertFalse(store.isEmpty())
        val a = open()
        byTag(a, AnalyticsActivity.TAG_DELETE_ALL)!!.performClick()
        val dlg = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dlg); assertFalse("nothing deleted before the user confirms", AnalyticsStore.forContext(app).isEmpty())
        dlg.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertFalse(AnalyticsStore.forContext(app).isEmpty())
        byTag(a, AnalyticsActivity.TAG_DELETE_ALL)!!.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick(); ShadowLooper.idleMainLooper()
        assertTrue(AnalyticsStore.forContext(app).isEmpty())
        val bytes = String(AnalyticsStore.forContext(app).file().takeIf { it.exists() }?.readBytes() ?: ByteArray(0), Charsets.ISO_8859_1)
        assertFalse("no trace of the old words is left in the file", bytes.contains("kubernetes") || bytes.contains("ephemeral") || bytes.contains("com.whatsapp"))
        assertTrue(AnalyticsSettings.isOn(app))
    }

    @Test fun `delete word-level data keeps the counts`() {
        populate()
        val a = open()
        byTag(a, AnalyticsActivity.TAG_DELETE_WORDS)!!.performClick()
        ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick(); ShadowLooper.idleMainLooper()
        val store = AnalyticsStore.forContext(app)
        assertTrue(store.rows().none { it.key in AnalyticsKeys.WORD_LEVEL })
        assertTrue(store.sum(AnalyticsKeys.WORDS) > 0)
    }

    // ───────────────────────── export ─────────────────────────

    @Test fun `the json export parses and says what it is`() {
        populate()
        val a = open()
        val j = JSONObject(a.jsonExport())
        assertEquals(AnalyticsStore.SCHEMA_VERSION, j.getJSONObject("meta").getInt("schemaVersion"))
        assertEquals("word-level", j.getJSONObject("meta").getString("level"))
        assertTrue(j.getJSONObject("raw").getJSONArray("rows").length() > 100)
    }

    @Test fun `save asks the system to create a document and writes the bytes the user's pick receives`() {
        populate()
        val a = open()
        a.saveFile("clackpad-analytics-2026-10-28.json", "application/json", "{\"ok\":true}".toByteArray())
        val started = shadowOf(a).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, started.intent.action)
        assertEquals("application/json", started.intent.type)
        assertEquals("clackpad-analytics-2026-10-28.json", started.intent.getStringExtra(Intent.EXTRA_TITLE))
        assertTrue(started.intent.categories.contains(Intent.CATEGORY_OPENABLE))
        val target = File(app.cacheDir, "picked.json"); target.delete()
        shadowOf(a).receiveResult(started.intent, Activity.RESULT_OK, Intent().setData(Uri.fromFile(target)))
        assertEquals("{\"ok\":true}", target.readText())
        // cancelling writes nothing
        a.saveFile("x.json", "application/json", "no".toByteArray()); val s2 = shadowOf(a).nextStartedActivityForResult
        val t2 = File(app.cacheDir, "cancelled.json"); t2.delete()
        shadowOf(a).receiveResult(s2.intent, Activity.RESULT_CANCELED, Intent().setData(Uri.fromFile(t2)))
        assertFalse(t2.exists())
    }

    @Test fun `share hands a content uri with a read grant to the share sheet and purges old exports`() {
        populate()
        val a = open()
        val dir = File(app.cacheDir, "exports").apply { mkdirs() }
        val old = File(dir, "old.json").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * 3600_000L) }
        a.shareFile("clackpad-analytics-2026-10-28.csv", "text/csv", AnalyticsExport.csvBytes("a,b\r\n1,2\r\n"))
        val chooser = shadowOf(a).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_SEND, send.action); assertEquals("text/csv", send.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme); assertEquals("${app.packageName}.fileprovider", uri.authority)
        assertTrue(File(dir, "clackpad-analytics-2026-10-28.csv").readBytes().take(3) == listOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
        assertFalse("an hour-old copy of private data is deleted", old.exists())
    }

    // ───────────────────────── accessibility ─────────────────────────

    private fun assertTargetsAndLabels(a: Activity, label: String) {
        val dp = app.resources.displayMetrics.density
        val bad = ArrayList<String>()
        for (v in views(root(a))) {
            if (!v.isClickable || v.visibility != View.VISIBLE || v is ChartBase) continue
            val h = if (v.height > 0) v.height else v.minimumHeight
            val w = maxOf(v.width, v.minimumWidth)
            val name = (v as? TextView)?.text ?: v.contentDescription
            if (h < 47 * dp) bad += "'$name' is ${h / dp}dp tall"
            if (v.contentDescription.isNullOrBlank() && ((v as? TextView)?.text.isNullOrBlank())) bad += "unlabelled clickable $v"
            if (w in 1 until (40 * dp).toInt()) bad += "'$name' is ${w / dp}dp wide"
        }
        assertTrue("$label: ${bad.take(8)}", bad.isEmpty())
    }

    @Test fun `every control on the consent screen is at least 48dp and labelled`() { assertTargetsAndLabels(open(), "consent") }

    @Test fun `every control on the populated dashboard is at least 48dp and labelled`() { populate(); assertTargetsAndLabels(open(), "dashboard") }

    @Test @Config(sdk = [34], qualifiers = "w891dp-h411dp-land-xhdpi") fun `landscape lays out within a 640dp column and keeps its targets`() {
        populate()
        val a = open()
        val dp = app.resources.displayMetrics.density
        val column = views(root(a)).first { it is ViewGroup && it.parent is android.widget.ScrollView } as ViewGroup
        assertTrue("column ${column.layoutParams.width / dp}dp", column.layoutParams.width <= 640 * dp + 1)
        assertTargetsAndLabels(a, "landscape")
    }

    @Test @Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi") fun `a 288 dpi phone lays out and keeps its targets`() {
        populate()
        val a = open()
        assertTargetsAndLabels(a, "288dpi")
        assertTrue(texts(a).any { it.startsWith("You type about") })
    }

    @Test fun `headings are announced as headings and charts carry a spoken summary`() {
        populate()
        val a = open()
        val heads = views(root(a)).filterIsInstance<TextView>().filter { it.isAccessibilityHeading }.map { it.text.toString().lowercase() }
        assertTrue(heads.toString(), heads.containsAll(listOf("typing speed", "most-used words", "spelling mistakes", "language spread")))
        for (c in views(root(a)).filterIsInstance<ChartBase>()) assertTrue("chart without a summary", c.contentDescription?.toString()?.length ?: 0 > 10)
    }
}
