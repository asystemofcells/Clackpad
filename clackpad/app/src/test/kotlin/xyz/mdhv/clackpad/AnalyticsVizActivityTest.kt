package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The Analytics dashboard uses the kit-drawn chart view when it is available and the native tiles when it is not (the kit is
 * missing from the build, [Containment] switched the feature off, or the page failed). PLAINLY: Robolectric cannot render a
 * WebView, so this proves which view the screen builds, how the WebView is locked down and what it is handed; what the page
 * DRAWS was checked in Chromium (see the PR notes), not here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsVizActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val today get() = AnalyticsStore.dayOf(now)

    @Before fun clean() {
        Containment.resetForTest()
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); AnalyticsBoost.clear()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively()
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true)
            .putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, true).commit()
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), today, true, now)
    }

    @After fun after() { Containment.resetForTest(); AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME); NoteStore.resetShared() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out }
    private fun all(a: Activity) = views(a.findViewById<ViewGroup>(android.R.id.content))
    private fun byTag(a: Activity, t: String) = all(a).filter { it.tag == t }
    private fun open(): AnalyticsActivity = Robolectric.buildActivity(AnalyticsActivity::class.java).setup().get()
    private fun kitInBuild() = AnalyticsVizHost.available { n -> runCatching { app.assets.open(n) }.getOrNull() }

    @Test fun `the dashboard builds the kit view in place of the nine native tiles when it is available`() {
        assumeTrue("the kit files are not in this build (shared-libraries pin predates web/viz-kit)", kitInBuild())
        val a = open()
        assertEquals(1, byTag(a, AnalyticsActivity.TAG_VIZ).size)
        assertEquals("only the Data tile is a native tile", 1, byTag(a, AnalyticsActivity.TAG_TILE).size)
        // the native shell stays native
        assertEquals(1, byTag(a, AnalyticsActivity.TAG_KPI).size); assertEquals(4, byTag(a, AnalyticsActivity.TAG_KPI_TILE).size)
        assertEquals(1, byTag(a, AnalyticsActivity.TAG_RANGE).size); assertEquals(1, byTag(a, AnalyticsActivity.TAG_GRAPH).size)
        assertEquals(1, byTag(a, AnalyticsActivity.TAG_VIZ_ACTIONS).size)
        val texts = all(a).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue(texts.contains("Test") && texts.contains("Game")); assertTrue(texts.contains("Export"))
        assertTrue(texts.any { it.contains("Your data") || it.equals("Your data", true) })
    }

    @Test fun `the WebView is locked down and is handed the payload as one quoted string literal`() {
        assumeTrue("the kit files are not in this build", kitInBuild())
        val a = open()
        val v = byTag(a, AnalyticsActivity.TAG_VIZ).single() as AnalyticsVizView
        val s = v.web.settings
        assertTrue(s.javaScriptEnabled); assertFalse(s.allowFileAccess); assertFalse(s.allowContentAccess); assertFalse(s.domStorageEnabled)
        assertTrue(s.blockNetworkLoads); assertFalse(s.javaScriptCanOpenWindowsAutomatically)
        assertEquals("https://analytics.clackpad.local/analytics-viz.html", shadowOf(v.web).lastLoadedUrl)
        // the page finishing is what triggers delivery; a real WebView calls this, Robolectric does not
        v.client.onPageFinished(v.web, AnalyticsVizHost.pageUrl())
        val js = shadowOf(v.web).lastEvaluatedJavascript
        assertNotNull(js); assertTrue(js!!.startsWith("AnalyticsViz.render(\"") && js.endsWith("\")"))
        assertFalse("no raw markup characters in what is handed to the page", js.contains("<") || js.contains(">"))
        // every request but our three files is blocked, links never navigate
        assertTrue(v.client.shouldOverrideUrlLoading(v.web, null as android.webkit.WebResourceRequest?))
    }

    @Test fun `with the Containment switch off the screen draws the nine native tiles`() {
        repeat(Containment.LIMIT) { Containment.record(Containment.Feature.ANALYTICS_VIZ, RuntimeException("boom")) }
        val a = open()
        assertEquals(0, byTag(a, AnalyticsActivity.TAG_VIZ).size)
        assertEquals("nine chart tiles and the Data tile", 10, byTag(a, AnalyticsActivity.TAG_TILE).size)
        assertEquals(0, byTag(a, AnalyticsActivity.TAG_VIZ_ACTIONS).size)
    }

    @Test fun `a dead renderer drops the view and the screen falls back to the native tiles`() {
        assumeTrue("the kit files are not in this build", kitInBuild())
        val a = open()
        val v = byTag(a, AnalyticsActivity.TAG_VIZ).single() as AnalyticsVizView
        assertTrue(v.client.onRenderProcessGone(v.web, null as android.webkit.RenderProcessGoneDetail?))
        assertTrue(v.hasFailed)
        assertEquals(1, Containment.failureCount(Containment.Feature.ANALYTICS_VIZ))
        assertEquals(0, byTag(a, AnalyticsActivity.TAG_VIZ).size)
        assertEquals("nine chart tiles and the Data tile", 10, byTag(a, AnalyticsActivity.TAG_TILE).size)
    }

    @Test fun `a page that never reports a height is given up on after the watchdog`() {
        assumeTrue("the kit files are not in this build", kitInBuild())
        val a = open()
        assertEquals(1, byTag(a, AnalyticsActivity.TAG_VIZ).size)
        org.robolectric.shadows.ShadowLooper.idleMainLooper(AnalyticsVizView.WATCHDOG_MS + 1, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(0, byTag(a, AnalyticsActivity.TAG_VIZ).size)
        assertEquals("nine chart tiles and the Data tile", 10, byTag(a, AnalyticsActivity.TAG_TILE).size)
    }
}
