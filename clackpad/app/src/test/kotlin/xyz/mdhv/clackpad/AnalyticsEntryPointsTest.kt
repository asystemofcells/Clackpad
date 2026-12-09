package xyz.mdhv.clackpad

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import android.widget.TextView
import org.junit.After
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
import org.robolectric.annotation.GraphicsMode
import org.xmlpull.v1.XmlPullParser

/**
 * Where Analytics & Trends sits in the app: the three-section landing at the top of Config's home, the section row, search, the
 * Settings > Privacy switches, the deep link; and the manifest side: internal screens, the launcher query, no new permission, the
 * backup rules that leave the analytics files out, the share folder. Its own class (own JVM slot): building SettingsActivity is the
 * heavy part of the suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsEntryPointsTest {

    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun clean() {
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
    }
    @After fun after() { AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME) }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun settings() = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
    private fun rootOf(a: SettingsActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun texts(a: SettingsActivity) = views(rootOf(a)).filterIsInstance<TextView>().map { it.text.toString() }

    // ───────────────────────── Config's home ─────────────────────────

    @Test fun `the home presents the six sections and customization is where you are`() {
        val a = settings()
        val tiles = views(rootOf(a)).filter { (it.tag as? String)?.startsWith("section-tile:") == true }
        assertEquals(listOf("Customization", "Dictionary & Thesaurus", "Analytics & Trends", "Notes", "Extensions", "Numpad"), tiles.map { (it.tag as String).removePrefix("section-tile:") })
        assertTrue(tiles[0].contentDescription.toString().endsWith("selected"))
        assertFalse(tiles[1].contentDescription.toString().endsWith("selected"))
        val dp = app.resources.displayMetrics.density
        for (t in tiles) { assertTrue(t.isClickable && t.isFocusable); assertTrue("tab at least 48dp: ${t.minimumHeight / dp}", t.minimumHeight >= 48 * dp - 1) }
        assertEquals("all six tabs sit in one row", 1, tiles.groupBy { it.parent }.size)
        // Only the selected section's name is shown (on the fixed label line under the row, so it cannot move a tab); the six
        // tabs themselves are icons (their names are for TalkBack and the tooltip).
        fun hasText(v: View) = views(v).filterIsInstance<TextView>().any { it.text.isNotEmpty() }
        for (t in tiles) assertFalse(hasText(t))
        val label = views(rootOf(a)).single { it.tag == SectionTabs.TAG_LABEL } as TextView
        assertEquals("Customization", label.text.toString())
        for (t in tiles) assertTrue("every tab is named for a screen reader", t.contentDescription.isNotEmpty())
        for (t in tiles) assertEquals("no tab is drawn in a box or capsule", null, t.background)
        assertEquals("a slanted divider before each icon tab, so between every pair", 5, views(rootOf(a)).count { it is SlantDividerView })
        for (t in tiles) assertTrue("every tab is at least 44dp wide", t.minimumWidth >= 44 * dp - 1)
        assertFalse("the second line of text under each title is gone",
            texts(a).any { it in listOf("Keys, looks, gestures", "Words, meanings, graph", "Speed, words, habits", "Jot, link, graph", "Add-ons", "Payment keypad") })
    }

    @Test fun `the section tiles open their screens and customization stays put`() {
        val a = settings()
        val tiles = views(rootOf(a)).filter { (it.tag as? String)?.startsWith("section-tile:") == true }
        tiles[0].performClick()
        assertEquals(null, shadowOf(a).nextStartedActivity)
        tiles[1].performClick()
        assertEquals(DictionaryActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        tiles[2].performClick()
        assertEquals(AnalyticsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        tiles[3].performClick()
        assertEquals(NotesActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        tiles[4].performClick()
        assertEquals(ExtensionsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        tiles[5].performClick()
        assertEquals(NumpadActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `the old section list is all still there, with analytics beside dictionary and notes`() {
        val a = settings()
        val t = texts(a)
        for (s in listOf("Get Set up", "Keys & Layout", "Appearance", "Trackpad", "Gestures", "Typing", "Feedback", "GIFs and Stickers", "AI", "Privacy", "Advanced", "About", "Dictionary & Thesaurus", "Notes"))
            assertTrue("row '$s' still on the home", t.contains(s))
        val row = views(rootOf(a)).first { it.contentDescription?.toString()?.startsWith("Analytics and Trends. Typing speed") == true }
        assertTrue(texts(a).contains("  off"))
        row.performClick()
        assertEquals(AnalyticsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
    }

    @Test fun `the home row says on once analytics is on`() {
        AnalyticsSettings.setOn(app, true)
        assertTrue(texts(settings()).contains("  on"))
    }

    @Test fun `config is still the launcher and its file-manager import and shortcuts are untouched`() {
        val pm = app.packageManager
        val launch = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName), 0).map { it.activityInfo.name }
        assertTrue(SettingsActivity::class.java.name in launch)
        assertFalse("no new launcher icon for analytics", AnalyticsActivity::class.java.name in launch)
        val info = pm.getActivityInfo(ComponentName(app, SettingsActivity::class.java), PackageManager.GET_META_DATA)
        assertEquals(R.xml.shortcuts, info.metaData.getInt("android.app.shortcuts"))
        assertTrue(pm.queryIntentActivities(Intent(Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse("content://x/y.json"), "application/json"), 0).any { it.activityInfo.name == SettingsActivity::class.java.name })
    }

    @Test fun `settings search finds analytics and its switches`() {
        val a = settings()
        val m = SettingsActivity::class.java.getDeclaredMethod("searchSettings", String::class.java).also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST") fun hits(q: String) = (m.invoke(a, q) as List<Any>).map { it.toString() }
        assertTrue(hits("analytics").any { it.contains("section=analytics") })
        assertTrue(hits("typing speed").any { it.contains("section=analytics") })
        assertTrue(hits("wpm").any { it.contains("section=analytics") })
        assertTrue(hits("delete analytics").any { it.contains("section=privacy") && it.contains("Analytics switch and data") })
    }

    @Test fun `the keyboard's deep link reaches analytics without disturbing the section deep links`() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(app, SettingsActivity::class.java).putExtra("section", "analytics")).setup().get()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(AnalyticsActivity::class.java.name, shadowOf(a).nextStartedActivity.component!!.className)
        val b = Robolectric.buildActivity(SettingsActivity::class.java, Intent(app, SettingsActivity::class.java).putExtra("section", "privacy")).setup().get()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(null, shadowOf(b).nextStartedActivity)
        assertTrue(texts(b).any { it.contains("Analytics & Trends") })
    }

    // ───────────────────────── Settings > Privacy ─────────────────────────

    private fun privacy(): SettingsActivity {
        val a = settings()
        views(rootOf(a)).filterIsInstance<TextView>().first { it.text.toString() == "Privacy" }.let { var v: View = it; while (!v.isClickable) v = v.parent as View; v.performClick() }
        return a
    }
    private fun switches(a: SettingsActivity) = views(rootOf(a)).filterIsInstance<Switch>().associateBy { it.contentDescription?.toString() ?: "" }

    @Test fun `privacy carries the analytics switches, all off, the dependent ones disabled`() {
        val a = privacy()
        assertTrue(texts(a).contains("ANALYTICS & TRENDS"))                 // the section header (the home's own row is gone)
        val s = switches(a)
        val master = s.getValue("Count my typing"); val words = s.getValue("Remember which words"); val boost = s.getValue("Use my frequent words")
        assertFalse(master.isChecked); assertFalse(words.isChecked); assertFalse(boost.isChecked)
        assertTrue(master.isEnabled); assertFalse("needs the master", words.isEnabled); assertFalse("needs word-level", boost.isEnabled)
        val dp = app.resources.displayMetrics.density
        for (sw in listOf(master, words, boost)) assertTrue(sw.minimumHeight >= 48 * dp - 1)
    }

    @Test fun `flipping the settings switches writes the analytics preferences, not the config`() {
        val a = privacy()
        switches(a).getValue("Count my typing").isChecked = true
        assertTrue(AnalyticsSettings.isOn(app)); assertFalse(AnalyticsSettings.wordLevel(app))
        val b = switches(a)             // the section re-renders after a change
        assertTrue(b.getValue("Remember which words").isEnabled)
        b.getValue("Remember which words").isChecked = true
        assertTrue(AnalyticsSettings.wordLevel(app))
        switches(a).getValue("Use my frequent words").isChecked = true
        assertTrue(AnalyticsSettings.useWords(app))
        val cfg = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).all.keys
        assertTrue("nothing about analytics lands in the config prefs: $cfg", cfg.none { it.contains("analytics") || it == "words" || it == "use_words" })
    }

    @Test fun `delete all analytics data from privacy asks first and removes everything`() {
        AnalyticsSettings.setOn(app, true)
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), AnalyticsStore.dayOf(System.currentTimeMillis()), true)
        assertFalse(AnalyticsStore.forContext(app).isEmpty())
        val a = privacy()
        var v: View = views(rootOf(a)).filterIsInstance<TextView>().first { it.text.toString() == "Delete all analytics data" }
        v.performClick()
        val dlg = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dlg); assertFalse(AnalyticsStore.forContext(app).isEmpty())
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick(); org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(AnalyticsStore.forContext(app).isEmpty())
    }

    // ───────────────────────── the manifest ─────────────────────────

    @Test fun `the analytics screens are internal and the app asks for no new permission`() {
        fun exported(c: Class<*>) = app.packageManager.getActivityInfo(ComponentName(app, c), 0).exported
        assertFalse(exported(AnalyticsActivity::class.java)); assertFalse(exported(AnalyticsGraphActivity::class.java))
        val perms = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        assertFalse("never usage-access", perms.contains("android.permission.PACKAGE_USAGE_STATS"))
        assertFalse("never all-packages", perms.contains("android.permission.QUERY_ALL_PACKAGES"))
        assertFalse(perms.any { it.contains("READ_LOGS") || it.contains("ACCESSIBILITY") })
    }

    /** The manifest without its comments (which are allowed to say what the app does NOT ask for). */
    private fun manifestText(): String = java.io.File("src/main/AndroidManifest.xml").readText().replace(Regex("<!--[\\s\\S]*?-->"), "")

    @Test fun `the manifest declares only the launcher intent query for app names and the two backup rule files`() {
        val m = manifestText()
        assertTrue(m.contains("android:fullBackupContent=\"@xml/backup_rules\"")); assertTrue(m.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
        assertTrue(Regex("<queries>[\\s\\S]*android.intent.category.LAUNCHER[\\s\\S]*</queries>").containsMatchIn(m))
        assertFalse(m.contains("QUERY_ALL_PACKAGES")); assertFalse(m.contains("PACKAGE_USAGE_STATS"))
        assertEquals("one INTERNET permission, as before (BYO AI), and nothing for analytics", 1, Regex("android.permission.INTERNET\"").findAll(m).count())
    }

    private data class Rule(val section: String, val domain: String, val path: String, val kind: String)
    private fun rules(res: Int): List<Rule> {
        val x = app.resources.getXml(res)
        val out = ArrayList<Rule>(); var section = ""
        val ns = "http://schemas.android.com/apk/res/android"
        while (x.next() != XmlPullParser.END_DOCUMENT) if (x.eventType == XmlPullParser.START_TAG) when (x.name) {
            "cloud-backup", "device-transfer", "full-backup-content" -> section = x.name
            "exclude", "include" -> out += Rule(section, x.getAttributeValue(null, "domain"), x.getAttributeValue(null, "path"), x.name)
        }
        return out
    }

    @Test fun `the backup rules exclude the analytics data and the secret store and nothing else, and include no other data change`() {
        val files = rules(R.xml.backup_rules)
        assertTrue("only excludes, so everything else keeps being backed up as before", files.all { it.kind == "exclude" })
        assertEquals(setOf("database/analytics.db", "database/analytics.db-journal", "database/analytics.db-wal", "database/analytics.db-shm", "sharedpref/clackpad_analytics.xml",
            // round 30: the user's API keys live in their own file (SecretPrefs) and are never backed up
            "sharedpref/clackpad_secrets.xml"),
            files.map { it.domain + "/" + it.path }.toSet())
        val ext = rules(R.xml.data_extraction_rules)
        for (section in listOf("cloud-backup", "device-transfer")) {
            assertEquals(section, files.map { it.domain + "/" + it.path }.toSet(), ext.filter { it.section == section }.map { it.domain + "/" + it.path }.toSet())
            assertTrue(ext.filter { it.section == section }.all { it.kind == "exclude" })
        }
    }

    @Test fun `the excluded file names are the ones the store and the settings really use`() {
        assertEquals("analytics.db", AnalyticsStore.DB_NAME)
        assertEquals("clackpad_analytics", AnalyticsSettings.PREFS)
        val store = AnalyticsStore.forContext(app)
        store.write(AnalyticsBatch().apply { add(1, "k", "s", 1) })
        assertEquals("analytics.db", store.file().name)
        assertEquals(app.getDatabasePath("analytics.db").path, store.file().path)
        assertTrue(java.io.File(app.applicationInfo.dataDir, "shared_prefs/clackpad_analytics.xml").let { AnalyticsSettings.setConsentSeen(app); it.exists() })
    }

    @Test fun `the share folder is the cache exports folder and nothing broader`() {
        val x = app.resources.getXml(R.xml.file_paths)
        val cache = ArrayList<Pair<String, String>>()
        while (x.next() != XmlPullParser.END_DOCUMENT) if (x.eventType == XmlPullParser.START_TAG && x.name == "cache-path") cache += x.getAttributeValue(null, "name") to x.getAttributeValue(null, "path")
        assertEquals(listOf("exports" to "exports/"), cache)
    }

    @Test fun `the activity's launcher shortcuts are still just notes`() {
        val xml = app.resources.getXml(R.xml.shortcuts)
        var n = 0
        while (xml.next() != XmlPullParser.END_DOCUMENT) if (xml.eventType == XmlPullParser.START_TAG && xml.name == "shortcut") n++
        assertEquals(2, n)
    }
}
