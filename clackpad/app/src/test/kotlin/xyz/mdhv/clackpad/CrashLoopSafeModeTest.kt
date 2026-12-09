package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashRecoveryActivity
import java.io.File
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

/**
 * ROUND 30, lane A: the crash LOOP guard and safe mode applied for real (extensions, theme, analytics), the notice
 * screen, and attribution of a crash to the extension or theme that caused it, through the real handler chain.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashLoopSafeModeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private var original: Thread.UncaughtExceptionHandler? = null
    private val extId = "com.example.note"

    @Before fun setUp() {
        original = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
        CrashRecovery.install(app, "Clackpad", CrashRedactor.sanitizer(app), AppLocale::wrap)
        CrashAttribution.install(app)
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        File(app.filesDir, "crash_suspect.txt").delete()
        CrashRecovery.clear(app); CrashRecovery.clearStreak(app); CrashRecovery.clearHistory(app)
        for (n in listOf("clackpad_prefs", "clackpad_safe_mode", AnalyticsSettings.PREFS)) app.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() { Thread.setDefaultUncaughtExceptionHandler(original); ExtensionRegistry.resetForTest() }

    private fun crash(t: Throwable) = Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), t)
    private fun prefs() = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun installExtension(enable: Boolean = true): ExtensionStore {
        val store = ExtensionStore.forContext(app)
        val m = ExtTestKit.minimalManifest(extId, "1.0.0", listOf("typed:read"))
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(m)), ExtSource.SIDELOAD, "fan-made")
        if (enable) store.setEnabled(extId, true)
        return store
    }

    private fun threeCrashes() { repeat(3) { crash(IllegalStateException("startup crash $it")); Thread.sleep(3) } }

    private fun snapshotExtIds(): List<String> {
        val t = File(app.filesDir, "extensions/snapshot.json").takeIf { it.isFile }?.readText() ?: return emptyList()
        val a = org.json.JSONObject(t).getJSONArray("ext")
        return (0 until a.length()).map { a.getJSONObject(it).getString("id") }
    }

    private fun allViews(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) allViews(v.getChildAt(i), out); return out }
    private fun texts(a: android.app.Activity) = allViews(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }

    private fun configureLoadedPhone(): File {
        installExtension()
        prefs().edit().putString(ThemeStore.ACTIVE_KEY, "midnight-blue").commit()
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).commit()
        return File(app.filesDir, "notes").apply { mkdirs() }.resolve("mine.md").apply { writeText("my note") }
    }

    // ---------------------------------------------------------------- the guard, through the real handler

    @Test fun `three real crashes in a row switch off extensions, theme and analytics, and nothing the user owns`() {
        val note = configureLoadedPhone()
        val wordbook = File(app.filesDir, "wordbook.json").apply { writeText("[\"alpha\"]") }
        assertEquals(listOf(extId), snapshotExtIds())
        threeCrashes()
        assertTrue(SafeMode.applyIfLooping(app))

        assertTrue(ExtensionStore.forContext(app).safeMode)
        assertEquals("the keyboard's snapshot is empty (frets, tabs, actions, themes all gone)", emptyList<String>(), snapshotExtIds())
        assertEquals("", prefs().getString(ThemeStore.ACTIVE_KEY, null))
        assertFalse(AnalyticsSettings.isOn(app))
        assertTrue("the extension stays installed", ExtensionStore.forContext(app).get(extId) != null)
        assertTrue("and is not re-enabled or deleted behind the user's back", ExtensionStore.forContext(app).get(extId)!!.record.enabled)
        assertEquals("my note", note.readText()); assertEquals("[\"alpha\"]", wordbook.readText())
    }

    @Test fun `an installed but disabled extension does not turn extension safe mode on`() {
        installExtension(enable = false)
        val r = SafeMode.apply(app)
        assertFalse(r.extensionsOff)
        assertFalse(ExtensionStore.forContext(app).safeMode)
    }

    @Test fun `two crashes are not a loop and change nothing`() {
        configureLoadedPhone()
        repeat(2) { crash(IllegalStateException("c$it")); Thread.sleep(3) }
        assertFalse(SafeMode.applyIfLooping(app))
        assertFalse(ExtensionStore.forContext(app).safeMode)
        assertEquals("midnight-blue", prefs().getString(ThemeStore.ACTIVE_KEY, null))
        assertTrue(AnalyticsSettings.isOn(app))
    }

    @Test fun `an old loop with an injected clock is ignored, a fresh one is applied, and a loop is answered once`() {
        configureLoadedPhone()
        val now = 50_000_000L
        val old = listOf(now - 3_600_000, now - 3_600_010, now - 3_600_020)
        assertFalse(SafeMode.applyIfLooping(app, now, old))
        assertFalse(ExtensionStore.forContext(app).safeMode)
        val fresh = listOf(now - 1_000, now - 15_000, now - 30_000)
        assertTrue(SafeMode.applyIfLooping(app, now, fresh))
        assertFalse("the same loop again is a no-op", SafeMode.applyIfLooping(app, now + 100, fresh))
        // The user turned things back on and the app crashed three MORE times: that is a new loop.
        val newer = listOf(now + 5_000, now + 4_000, now + 3_000)
        assertTrue(SafeMode.applyIfLooping(app, now + 6_000, newer + fresh))
    }

    @Test fun `undo puts back exactly what safe mode changed and nothing else`() {
        configureLoadedPhone()
        threeCrashes(); SafeMode.applyIfLooping(app)
        prefs().edit().putBoolean("some_other_setting", true).commit()
        SafeMode.undo(app)
        assertFalse(ExtensionStore.forContext(app).safeMode)
        assertEquals(listOf(extId), snapshotExtIds())
        assertEquals("midnight-blue", prefs().getString(ThemeStore.ACTIVE_KEY, null))
        assertTrue(AnalyticsSettings.isOn(app))
        assertTrue(prefs().getBoolean("some_other_setting", false))
        assertNull(SafeMode.lastResult(app))
    }

    @Test fun `undo does not override what the user chose in the meantime`() {
        configureLoadedPhone()
        threeCrashes(); SafeMode.applyIfLooping(app)
        prefs().edit().putString(ThemeStore.ACTIVE_KEY, "user-picked").commit()
        SafeMode.undo(app)
        assertEquals("user-picked", prefs().getString(ThemeStore.ACTIVE_KEY, null))
    }

    @Test fun `a phone with nothing to switch off reports nothing changed and shows no notice`() {
        val r = SafeMode.apply(app)
        assertFalse("no enabled extension, so the registry's safe mode is not turned on (it could never be undone)", ExtensionStore.forContext(app).safeMode)
        assertFalse(r.any)
        assertFalse(SafeMode.noticeDue(app))
    }

    @Test fun `the application process start applies safe mode before anything else reads the extension registry`() {
        configureLoadedPhone()
        threeCrashes()
        // What ClackpadApp.onCreate runs, in order.
        CrashAttribution.applyPending(app); SafeMode.applyIfLooping(app)
        assertTrue(ExtensionStore.forContext(app).safeMode)
    }

    // ---------------------------------------------------------------- the notice screen

    @Test fun `Settings shows the safe mode notice once, in front of the ordinary recovery screen`() {
        configureLoadedPhone()
        threeCrashes(); SafeMode.applyIfLooping(app)
        assertTrue(SafeMode.noticeDue(app))
        val first = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertTrue(first.isFinishing)
        assertEquals(SafeModeActivity::class.java.name, shadowOf(first).nextStartedActivity.component!!.className)
        assertFalse("seen before shown, so a notice that fails to start cannot loop", SafeMode.noticeDue(app))
        val second = Robolectric.buildActivity(SettingsActivity::class.java).create().get()
        assertEquals("then the normal recovery screen", CrashRecoveryActivity::class.java.name, shadowOf(second).nextStartedActivity.component!!.className)
    }

    @Test fun `the notice lists only what was actually switched off and Undo turns it back`() {
        installExtension()                                   // extension only: default theme, analytics off
        threeCrashes(); SafeMode.applyIfLooping(app)
        val a = Robolectric.buildActivity(SafeModeActivity::class.java).setup().get()
        val t = texts(a)
        assertTrue(t.any { it.contains("Extensions and frets") })
        assertTrue(t.none { it.contains("Custom theme") }); assertTrue(t.none { it.contains("Analytics") })
        assertTrue(t.any { it.contains("notes, words, GIFs, stickers and settings were not touched") })
        allViews(a.window.decorView).filterIsInstance<Button>().first { it.text.toString() == "Turn safe mode off" }.performClick()
        assertFalse(ExtensionStore.forContext(app).safeMode)
        assertTrue(a.isFinishing)
    }

    // ---------------------------------------------------------------- attribution through the real chain

    private class ThrowingEnv : ExtActionEnv {
        override fun clipboardText(): String? = null
        override fun insertText(text: String): Boolean = throw IllegalStateException("extension side effect blew up")
        override fun openUri(uri: String) = false
        override fun saveToFolder(folderUri: String, fileName: String, content: String, append: Boolean) = false
        override fun share(text: String, subject: String) = false
        override fun copy(text: String) = false
        override fun launchPage(extId: String, page: String) = false
    }

    @Test fun `a crash thrown through an extension's action runner disables that extension on the next start`() {
        val store = installExtension()
        val inst = store.get(extId)!!
        val live = ExtensionRegistry.Live(extId, inst.record.status, inst.manifest, store.config(extId), emptyList())
        val thrown = try {
            CrashAttribution.inExtension(extId) { ActionRunner(ThrowingEnv()).run(live, "hi", emptyMap(), ExtGestureContext.NONE) }
            null
        } catch (e: IllegalStateException) { e }!!
        crash(thrown)                                                   // what the runtime does with an uncaught throw
        assertTrue("marker written on the crash path", File(app.filesDir, "crash_suspect.txt").isFile)
        assertTrue("nothing disabled yet: the crash path does no registry work", store.get(extId)!!.record.enabled)

        val applied = CrashAttribution.applyPending(app)!!             // the next process start
        assertEquals(extId, applied.extensionId)
        val after = ExtensionStore.forContext(app).get(extId)!!
        assertFalse(after.record.enabled)
        assertEquals("stopped after a crash", after.record.disabledReason)
        assertEquals(emptyList<String>(), snapshotExtIds())
        assertFalse(File(app.filesDir, "crash_suspect.txt").exists())
        assertNull("one-shot", CrashAttribution.applyPending(app))

        // Consistent with the soft-failure path: the user can turn it back on, which clears the counter and the reason.
        store.setEnabled(extId, true)
        assertTrue(store.get(extId)!!.record.enabled); assertNull(store.get(extId)!!.record.disabledReason)
    }

    @Test fun `a crash thrown through the theme overlay resets the active theme on the next start`() {
        prefs().edit().putString(ThemeStore.ACTIVE_KEY, "midnight-blue").commit()
        val real = prefs()
        val throwing = object : SharedPreferences by real {
            override fun getString(key: String?, defValue: String?): String? = throw IllegalStateException("theme overlay blew up")
        }
        // Since the runtime-containment pass the overlay swallows a failure of its own (a per-feature kill switch), so it no
        // longer propagates by itself; what the crash path must still do is attribute a throwable that DOES escape from theme
        // code (another theme entry point, or a containment that has given up) to the theme.
        ThemeApply.overlay(app, throwing)
        val thrown = IllegalStateException("theme overlay blew up").apply {
            stackTrace = arrayOf(StackTraceElement("xyz.mdhv.clackpad.ThemeApply", "overlay", "ThemeApply.kt", 1))
        }
        crash(thrown)
        assertTrue(File(app.filesDir, "crash_suspect.txt").readText().startsWith("THEME"))
        val applied = CrashAttribution.applyPending(app)!!
        assertTrue(applied.themeReset)
        assertEquals("", prefs().getString(ThemeStore.ACTIVE_KEY, null))
    }

    @Test fun `a crash unrelated to extensions or themes leaves both alone`() {
        installExtension(); prefs().edit().putString(ThemeStore.ACTIVE_KEY, "midnight-blue").commit()
        crash(NullPointerException("somewhere else"))
        assertFalse(File(app.filesDir, "crash_suspect.txt").exists())
        assertNull(CrashAttribution.applyPending(app))
        assertTrue(ExtensionStore.forContext(app).get(extId)!!.record.enabled)
    }

    @Test fun `attribution is idempotent to install and does not stack a second handler`() {
        CrashAttribution.install(app); CrashAttribution.install(app)
        val store = installExtension()
        val inst = store.get(extId)!!
        val live = ExtensionRegistry.Live(extId, inst.record.status, inst.manifest, store.config(extId), emptyList())
        val e = try { CrashAttribution.inExtension(extId) { ActionRunner(ThrowingEnv()).run(live, "hi", emptyMap(), ExtGestureContext.NONE) }; null } catch (x: IllegalStateException) { x }!!
        crash(e)
        assertEquals(1, CrashRecovery.history(app).size)
    }

    // ---------------------------------------------------------------- an extension action that throws no longer kills the keyboard

    private class Host : FakeToolsHost() {
        override fun commitText(text: String) { throw IllegalStateException("host commit blew up") }
        override fun extensionGesture(readText: Boolean) = ExtGestureContext(false, "typed words", null)
    }

    @Test fun `a throwing extension action is an ordinary failure that counts toward auto-disable, not a keyboard crash`() {
        val store = ExtensionStore.forContext(app)
        val m = ExtTestKit.minimalManifest(extId, "1.0.0", listOf("typed:read")).also {
            it.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "Note: {{typed}}")
        }
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(m)), ExtSource.SIDELOAD, "fan-made"); store.setEnabled(extId, true)
        val p = NativeToolsPanel(app, Host())
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        p.open("ext:$extId:t")
        val v = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(p) as View
        repeat(ExtensionStore.FAILURE_LIMIT) {
            allViews(v).filterIsInstance<TextView>().first { it.text == "Hi" }.performClick()      // must not throw
        }
        assertFalse("five throws in a row switch it off, as five soft failures do", store.get(extId)!!.record.enabled)
        assertEquals(0, CrashRecovery.history(app).size)
    }
}
