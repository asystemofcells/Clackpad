package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashRecoveryActivity
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ROUND 30: the crash-recovery screen (main pane and full-report pane with the repeat-crash Reset section), the crash
 * history screen and the crash-loop safe-mode screen at phone density, in en and es, to
 * `build/device-parity/crash_<screen>_<lang>.png`. Gated like every device-parity render (`-Dskinparity=1`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityCrashRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var original: Thread.UncaughtExceptionHandler? = null

    @Before fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        AppLocale.platformHandlesLocale = false
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        CrashRecovery.clear(app); CrashRecovery.clearHistory(app); CrashRecovery.clearStreak(app)
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        // No entrance animation: the stagger would leave every row at alpha 0 in a still frame.
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }
    @After fun tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(original); AppLocale.platformHandlesLocale = true
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun crash(msg: String, cause: Throwable? = null) {
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), IllegalStateException(msg, cause)); Thread.sleep(2)
    }
    private fun lang(tag: String) = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(AppLocale.KEY, tag).commit()

    private fun snap(a: Activity, name: String, heightFactor: Float = 1f) {
        val d = a.resources.displayMetrics
        val w = d.widthPixels; val h = (d.heightPixels * heightFactor).toInt()
        val v = a.findViewById<View>(android.R.id.content)
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun recovery(): CrashRecoveryActivity {
        val settings = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        return Robolectric.buildActivity(CrashRecoveryActivity::class.java, shadowOf(settings).nextStartedActivity).setup().get()
    }

    private fun field(a: Any, n: String): View = a.javaClass.getDeclaredField(n).apply { isAccessible = true }.get(a) as View

    private fun renderRecovery(tag: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        lang(tag)
        crash("first"); crash("again", java.io.IOException("disk is full"))        // two in a row: the Reset section appears
        val rec = recovery()
        snap(rec, "crash_recovery_main_${tag.ifEmpty { "en" }}.png")
        field(rec, "paneMain").visibility = View.GONE
        field(rec, "paneDetails").translationX = 0f
        snap(rec, "crash_recovery_details_${tag.ifEmpty { "en" }}.png", heightFactor = 2.4f)
    }

    private fun renderHistory(tag: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        lang(tag)
        crash("keyboard bound twice"); crash("failed to open the word list", java.io.FileNotFoundException("/data/user/0/xyz.mdhv.clackpad/files/words.bin: open failed"))
        crash("Value hunter2 of type java.lang.String cannot be converted"); crash("a long headline that has to wrap onto a second line to show how the row copes with it at phone width")
        val h = Robolectric.buildActivity(CrashHistoryActivity::class.java).setup().get()
        // Expand the second row so its actions are in the frame.
        val row = h.listHolderForTest().let { lh -> allViews(lh).filterIsInstance<TextView>().first { it.text.toString().startsWith("IllegalStateException: failed") } }
        var v: View = row; while (!v.isClickable) v = v.parent as View
        v.performClick()
        snap(h, "crash_history_${tag.ifEmpty { "en" }}.png", heightFactor = 1.6f)
    }

    private fun allViews(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out); return out }

    private fun renderSafe(tag: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        lang(tag)
        val store = ExtensionStore.forContext(app)
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(ExtTestKit.minimalManifest("com.example.s", "1.0.0"))), ExtSource.SIDELOAD, "fan-made")
        store.setEnabled("com.example.s", true)
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(ThemeStore.ACTIVE_KEY, "midnight-blue").commit()
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).commit()
        SafeMode.apply(app)
        snap(Robolectric.buildActivity(SafeModeActivity::class.java).setup().get(), "crash_safemode_${tag.ifEmpty { "en" }}.png")
    }

    @Test fun `recovery en`() = renderRecovery("")
    @Test fun `recovery es`() = renderRecovery("es")
    @Test fun `history en`() = renderHistory("")
    @Test fun `history es`() = renderHistory("es")
    @Test fun `safe mode en`() = renderSafe("")
    @Test fun `safe mode es`() = renderSafe("es")
}
