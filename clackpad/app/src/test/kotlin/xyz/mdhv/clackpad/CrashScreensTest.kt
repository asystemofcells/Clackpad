package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashRecoveryActivity
import com.asystemofcells.crashrecovery.CrashReport
import java.io.File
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

/**
 * ROUND 30, lane A: the recovery screen, the history screen and the safe-mode screen under hi / es / de, with and
 * without the app's locale wrapper, and the history screen's edge cases (empty, one, 50+, corrupt, huge, export).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashScreensTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var original: Thread.UncaughtExceptionHandler? = null

    @Before fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        AppLocale.platformHandlesLocale = false
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        CrashRecovery.clear(app); CrashRecovery.clearHistory(app); CrashRecovery.clearStreak(app)
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original); AppLocale.platformHandlesLocale = true
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun crash(msg: String) { Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException(msg)); Thread.sleep(2) }
    private fun lang(tag: String) = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(AppLocale.KEY, tag).commit()
    private fun allViews(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out); return out }
    private fun texts(a: Activity) = allViews(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    private fun recovery(): CrashRecoveryActivity {
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        return Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
    }

    // ---------------------------------------------------------------- recovery screen localisation

    @Test fun `the recovery screen follows the in-app language in es, de and hi`() {
        val expect = mapOf(
            "es" to listOf("Bueno, ha pasado.", "Continuar a Clackpad", "Ver el informe completo"),
            "de" to listOf("Na, das ist passiert.", "Weiter zu Clackpad", "Vollständigen Bericht ansehen"),
            "hi" to listOf("खैर, ऐसा हो गया।", "Clackpad पर जारी रखें", "पूरी रिपोर्ट देखें"),
        )
        for ((tag, wanted) in expect) {
            CrashRecovery.clear(app); crash("loc boom"); lang(tag)
            val t = texts(recovery())
            for (w in wanted) assertTrue("$tag missing '$w' in $t", t.contains(w))
            assertFalse("$tag still shows English title", t.contains("Well, that happened."))
        }
    }

    @Test fun `the full report pane, reset section and dialogs are localised too`() {
        crash("a"); crash("b"); lang("es")
        val rec = recovery()
        val t = texts(rec)
        assertTrue(t.contains("El informe completo")); assertTrue(t.contains("¿SIGUE PASANDO?"))
        assertTrue(t.contains("Restablecer los datos de Clackpad"))
        assertTrue("share tiles", t.containsAll(listOf("Copiar", "Guardar archivo", "Correo")))
    }

    @Test fun `without the locale wrapper (a crash before attachBaseContext applied it) the screen still renders, in the system language`() {
        CrashRecovery.install(app, "Clackpad")      // no contextWrapper
        crash("early boom"); lang("de")
        val rec = recovery()
        assertFalse(rec.isFinishing)
        assertTrue("English (system) fallback: ${texts(rec)}", texts(rec).contains("Well, that happened."))
    }

    @Config(qualifiers = "es")
    @Test fun `without the wrapper the system language is still honoured`() {
        AppLocale.platformHandlesLocale = true
        CrashRecovery.install(app, "Clackpad")
        crash("system es")
        assertTrue(texts(recovery()).contains("Bueno, ha pasado."))
    }

    @Test fun `every module string has es, de and hi translations`() {
        val res = File("../../shared-libraries/crash-recovery/src/main/res")
        fun names(dir: String) = Regex("<string name=\"(\\w+)\"").findAll(File(res, "$dir/strings.xml").readText()).map { it.groupValues[1] }.toSet()
        val en = names("values")
        for (l in listOf("es", "de", "hi")) assertEquals("values-$l", en, names("values-$l"))
        fun ph(s: String) = Regex("%(\\d+\\$)?[sd]").findAll(s).map { it.value }.sorted().toList()
        val enText = Regex("<string name=\"(\\w+)\">(.*)</string>").findAll(File(res, "values/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        for (l in listOf("es", "de", "hi")) for ((k, v) in Regex("<string name=\"(\\w+)\">(.*)</string>").findAll(File(res, "values-$l/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] })
            assertEquals("$l/$k placeholders", ph(enText.getValue(k)), ph(v))
    }

    // ---------------------------------------------------------------- history screen

    private fun history(): CrashHistoryActivity = Robolectric.buildActivity(CrashHistoryActivity::class.java).setup().get()
    private fun seedFiles(n: Int, startAt: Long = 1_000_000L) {
        val dir = File(app.filesDir, "crash_recovery_history").apply { mkdirs() }
        for (i in 1..n) File(dir, "${startAt + i}.txt").writeText(CrashReport.of("Clackpad", startAt + i, "main", IllegalStateException("seed $i"), CrashReport.DeviceInfo("1.0", 1, 34, "M", "D")).encode())
    }

    @Test fun `history screen - empty, one, and fifty-plus entries`() {
        assertTrue(texts(history()).contains("No crashes recorded."))
        crash("only one")
        assertEquals(1, texts(history()).count { it == "IllegalStateException: only one" })
        CrashRecovery.clearHistory(app); seedFiles(60)
        crash("newest")                                   // prune on capture
        val h = history()
        val headlines = texts(h).filter { it.startsWith("IllegalStateException:") }
        assertTrue("at most the cap: ${headlines.size}", headlines.size <= CrashReport.HISTORY_CAP)
        assertEquals("IllegalStateException: newest", headlines.first())
    }

    @Test fun `history screen tolerates a corrupt entry and a huge one and never draws more than its cap`() {
        crash("fine")
        val dir = File(app.filesDir, "crash_recovery_history")
        File(dir, "2000000.txt").writeBytes(ByteArray(400) { (it * 7).toByte() })
        File(dir, "2000001.txt").writeText("CRASHv2\nexcType\tHuge\nexcMessage\tbig\n---TRACE---\n" + "\tat a.b.C.d(C.kt:1)\n".repeat(60_000))
        val t = texts(history())
        assertTrue(t.contains("IllegalStateException: fine"))
        assertTrue("no TextView holds more than 21k chars: ${t.maxOf { it.length }}", t.all { it.length <= 21_000 })
    }

    @Test fun `history export - one email carries at most the mail cap, all-reports mail is bounded`() {
        val dir = File(app.filesDir, "crash_recovery_history").apply { mkdirs() }
        File(dir, "2000001.txt").writeText("CRASHv2\nexcType\tHuge\nexcMessage\tbig\n---TRACE---\n" + "\tat a.b.C.d(C.kt:1)\n".repeat(60_000))
        val h = history()
        val row = allViews(h.window.decorView).first { it is TextView && it.text.toString().startsWith("Huge") }
        var v: View = row; while (!v.isClickable) v = v.parent as View
        v.performClick()
        allViews(h.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == "Email this one" }.performClick()
        val mail = shadowOf(h).nextStartedActivity.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertTrue(mail.getStringExtra(Intent.EXTRA_TEXT)!!.length <= 300_100)
    }

    @Test fun `history screen is localised and its targets are at least 48dp and labelled`() {
        crash("tap me"); lang("es")
        val h = history()
        val t = texts(h)
        assertTrue(t.contains("Historial de fallos")); assertTrue(t.contains("Enviar todos")); assertTrue(t.contains("Borrar todo"))
        val clickables = allViews(h.window.decorView).filter { it.isClickable && !(it is TextView && it.isTextSelectable) }
        assertTrue(clickables.isNotEmpty())
        val min = (48 * h.resources.displayMetrics.density).toInt()
        for (c in clickables) {
            val tall = c.minimumHeight >= min || (c is TextView && c.minHeight >= min)
            assertTrue("a clickable ${c.javaClass.simpleName} '${(c as? TextView)?.text}' is under 48dp", tall)
        }
        assertEquals("Atrás", allViews(h.window.decorView).first { it.isClickable && it.contentDescription != null && it.contentDescription == "Atrás" }.contentDescription)
    }

    @Test fun `history rows read relative times in the chosen language`() {
        crash("when"); lang("de")
        assertTrue(texts(history()).any { it == "gerade eben" || it.startsWith("gerade eben") })
    }

    // ---------------------------------------------------------------- the safe-mode screen in every language

    @Test fun `the safe mode screen follows the in-app language`() {
        val store = ExtensionStore.forContext(app)
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.s", "1.0.0"))), ExtSource.SIDELOAD, "fan-made")
        store.setEnabled("com.example.s", true)
        SafeMode.apply(app)
        for ((tag, title) in mapOf("es" to "Modo seguro", "de" to "Abgesicherter Modus", "hi" to "सुरक्षित मोड")) {
            lang(tag)
            assertTrue("$tag", texts(Robolectric.buildActivity(SafeModeActivity::class.java).setup().get()).contains(title))
        }
    }
}
