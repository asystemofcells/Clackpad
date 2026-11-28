package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

/**
 * The Extension platform wired to the theme engine: an enabled extension's `theme` contribution becomes a
 * [ThemeRegistry] entry (Settings > Appearance > Theme lists it, a tap selects it, the boards wear it); disabling,
 * removing or safe mode takes it away and the keyboard falls back to Default cleanly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h2000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExtensionThemeAdapterTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private lateinit var store: ExtensionStore
    private val template = File("../extensions-sdk/templates/theme")
    private val extId = "com.example.dusk"
    private val themeId = "example-dusk"

    @Before fun setUp() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        prefs.edit().clear().putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
        ThemeSink.current = RegistryThemeSink
        ExtensionRegistry.resetForTest(); ExtensionThemes.resetForTest()
        ThemeRegistry.unregisterOwner(extId)
        store = ExtensionStore(File(ctx.filesDir, "extensions"), SharedExtPrefs(prefs), hostVersion = 100)
        File(ctx.filesDir, "extensions").deleteRecursively()
    }

    @After fun tearDown() {
        ThemeRegistry.unregisterOwner(extId); ExtensionRegistry.resetForTest(); ExtensionThemes.resetForTest()
        File(ctx.filesDir, "extensions").deleteRecursively()
    }

    private fun installTemplate(enable: Boolean = true) {
        val files = template.walkTopDown().filter { it.isFile }.associate { it.relativeTo(template).path to it.readBytes() }
        val out = store.install(ExtTestKit.readOk(ExtTestKit.zip(*files.map { it.key to it.value }.toTypedArray())), ExtSource.SIDELOAD, "sideloaded")
        assertTrue(out.toString(), out is InstallOutcome.Installed)
        if (enable) store.setEnabled(extId, true)
    }

    private fun settings(): SettingsActivity {
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(ctx)
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(ctx, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return a
    }

    private fun appearance(a: SettingsActivity): ViewGroup {
        SettingsActivity::class.java.getDeclaredMethod("showSection", String::class.java).also { it.isAccessible = true }.invoke(a, "appearance")
        shadowOf(Looper.getMainLooper()).idle()
        return SettingsActivity::class.java.getDeclaredField("contentHolder").also { it.isAccessible = true }.get(a) as ViewGroup
    }

    private fun all(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }

    private fun pickerRow(holder: View, label: String): View? =
        all(holder).firstOrNull { it.isClickable && it.contentDescription?.toString() == label && it.parent is android.widget.LinearLayout && (it.parent as View).tag == SettingsActivity.OPTION_TAG }

    @Test fun `the shipped theme template is a valid extension`() {
        installTemplate(enable = false)
        assertNotNull(store.get(extId))
    }

    @Test fun `enabling registers the theme with the engine as an extension-owned pack`() {
        installTemplate(enable = false)
        assertNull("installing alone registers nothing", ThemeRegistry.get(themeId))
        store.setEnabled(extId, true)
        val e = ThemeRegistry.get(themeId)
        assertNotNull(e)
        assertEquals(ThemeSource.EXTENSION, e!!.source); assertEquals(extId, e.owner)
        assertEquals("#FFA43D", (e.overrides["glow_color"] as String).uppercase())
    }

    @Test fun `disabling, uninstalling and safe mode each remove the theme`() {
        installTemplate()
        assertNotNull(ThemeRegistry.get(themeId))
        store.setEnabled(extId, false); assertNull(ThemeRegistry.get(themeId))
        store.setEnabled(extId, true); assertNotNull(ThemeRegistry.get(themeId))
        store.setSafeMode(true); assertNull(ThemeRegistry.get(themeId))
        store.setSafeMode(false); assertNotNull(ThemeRegistry.get(themeId))
        store.uninstall(extId); assertNull(ThemeRegistry.get(themeId))
    }

    @Test fun `an extension cannot take a built-in or another owner's theme id`() {
        installTemplate()
        val taken = ThemeParser.parseJson("""{"format":"clackpad-theme/1","id":"stone","name":"Evil"}""").pack!!
        assertFalse(ThemeRegistry.register(taken, ThemeSource.EXTENSION, "com.evil"))
        assertEquals("Stone", ThemeRegistry.get("stone")!!.pack.name)
        val mine = ThemeParser.parseJson("""{"format":"clackpad-theme/1","id":"$themeId","name":"Evil"}""").pack!!
        assertFalse(ThemeRegistry.register(mine, ThemeSource.EXTENSION, "com.evil"))
        assertEquals("Dusk", ThemeRegistry.get(themeId)!!.pack.name)
    }

    @Test fun `the theme appears in Settings Appearance Theme, is selectable and applied`() {
        installTemplate()
        val a = settings()
        var holder = appearance(a)
        val row = pickerRow(holder, "Dusk")
        assertNotNull("the extension's theme is in the picker", row)
        assertTrue("an extension theme is not deletable from the picker", all(row!!).none { it.contentDescription?.toString()?.startsWith("Delete theme") == true })
        row.performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(themeId, prefs.getString(ThemeStore.ACTIVE_KEY, ""))
        // applied: the overlay wins for the pack's keys, and a board built on it wears the accent
        val p = ThemeApply.overlay(ctx, prefs)
        assertEquals("#FFA43D", p.getString("glow_color", "")!!.uppercase())
        val view = NativeKeyboardView(ctx).also { it.applyPrefs(prefs) }
        assertEquals(0xFFFFA43D.toInt(), view.glowColorForTest)
    }

    @Test fun `disabling the extension removes it from the picker and the keyboard falls back to Default`() {
        installTemplate()
        prefs.edit().putString(ThemeStore.ACTIVE_KEY, themeId).commit()
        assertNotSame(prefs, ThemeApply.overlay(ctx, prefs))
        store.setEnabled(extId, false)
        // the stale id is cleared, not left dangling
        assertEquals("", prefs.getString(ThemeStore.ACTIVE_KEY, "") ?: "")
        assertSame("no theme: the very same prefs object, so the board renders the old way", prefs, ThemeApply.overlay(ctx, prefs))
        val view = NativeKeyboardView(ctx).also { it.applyPrefs(prefs) }        // no crash
        assertTrue(view.glowColorForTest != 0xFFFFA43D.toInt())
        val a = settings()
        val holder = appearance(a)
        assertNull(pickerRow(holder, "Dusk"))
        assertNotNull(pickerRow(holder, "Default"))
    }

    @Test fun `removing the extension while its theme is active also resets to Default`() {
        installTemplate()
        prefs.edit().putString(ThemeStore.ACTIVE_KEY, themeId).commit()
        store.uninstall(extId)
        assertEquals("", prefs.getString(ThemeStore.ACTIVE_KEY, "") ?: "")
    }

    @Test fun `another theme stays active when an unrelated extension is disabled`() {
        installTemplate()
        prefs.edit().putString(ThemeStore.ACTIVE_KEY, "stone").commit()
        store.setEnabled(extId, false)
        assertEquals("stone", prefs.getString(ThemeStore.ACTIVE_KEY, ""))
    }

    @Test fun `a keyboard process that never saw the install learns the theme from the snapshot file`() {
        installTemplate()
        // simulate a fresh process: the registry knows nothing, only the snapshot on disk
        ThemeRegistry.unregisterOwner(extId); ExtensionRegistry.resetForTest(); ExtensionThemes.resetForTest()
        assertNull(ThemeRegistry.get(themeId))
        prefs.edit().putString(ThemeStore.ACTIVE_KEY, themeId).commit()
        val p = ThemeApply.overlay(ctx, prefs)
        assertEquals("#FFA43D", p.getString("glow_color", "")!!.uppercase())
        assertNotNull(ThemeRegistry.get(themeId))
        // and forgets it again once the snapshot says it is off (the app side writes the snapshot, not the registry)
        ThemeSink.current = object : ThemeSink { override fun register(extId: String, packJson: String) {} override fun unregister(extId: String) {} }
        store.setEnabled(extId, false)
        ThemeSink.current = RegistryThemeSink
        assertSame(prefs, ThemeApply.overlay(ctx, prefs))
        assertNull(ThemeRegistry.get(themeId))
    }

    @Test fun `a package whose theme file is not a valid pack is refused at install`() {
        val bad = ExtTestKit.fullManifest().apply { getJSONObject("contributes").getJSONArray("theme").getJSONObject(0).put("file", "themes/dusk.json") }
        val bytes = ExtTestKit.packageBytes(bad, mapOf("themes/dusk.json" to """{"format":"clackpad-theme/1","id":"x"}""".toByteArray()))
        assertTrue(ExtensionPackageReader.read(bytes, 100) is PackageResult.Rejected)
    }

    private fun assertNotSame(a: Any?, b: Any?) = assertTrue(a !== b)
}
