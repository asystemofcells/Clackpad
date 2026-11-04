package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.Containment.Feature

/**
 * R30 lane C: every OPTIONAL feature is contained. Each test injects a throwing fake into one feature, proves the
 * keyboard (or the surface around it) carries on, and that after [Containment.LIMIT] failures the feature's kill switch
 * is thrown and stops calling the failing code at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContainmentTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private lateinit var root: File

    @Before fun setUp() {
        Containment.resetForTest()
        root = ExtTestKit.tmp()
        prefs.edit().clear().commit()
        ExtensionRegistry.resetForTest()
    }

    @After fun tearDown() {
        Containment.resetForTest()
        ExtensionRegistry.resetForTest()
        AnalyticsCollector.failOnGetForTest = null
        root.deleteRecursively()
    }

    // ── the switch itself

    @Test fun `a feature tolerates one or two failures and trips on the third`() {
        var calls = 0
        repeat(2) { assertEquals(-1, Containment.guard(Feature.FRETS, -1) { calls++; error("boom") }) }
        assertFalse(Containment.isDisabled(Feature.FRETS))
        assertEquals(7, Containment.guard(Feature.FRETS, -1) { calls++; 7 })
        assertEquals(-1, Containment.guard(Feature.FRETS, -1) { calls++; error("boom") })
        assertTrue(Containment.isDisabled(Feature.FRETS))
        assertEquals(3, Containment.failureCount(Feature.FRETS))
        assertEquals("a tripped feature never runs its block again", -1, Containment.guard(Feature.FRETS, -1) { calls++; 7 })
        assertEquals(4, calls)
        assertFalse("other features are unaffected", Containment.isDisabled(Feature.ANALYTICS))
    }

    // ── frets

    private fun fretBoard(): NativeKeyboardView {
        FretFixture.enable(root)
        val v = NativeKeyboardView(ctx)
        v.applyPrefs(prefs)
        val w = ctx.resources.displayMetrics.widthPixels
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return v
    }

    private class ThrowingSource : SnapshotSource {
        var stamps = 0
        override fun stamp(): Long { stamps++; throw IllegalStateException("registry down") }
        override fun read(): String? = null
    }

    @Test fun `frets - a throwing registry read turns the frets off, applyPrefs and typing carry on, then the switch trips`() {
        val v = fretBoard()
        assertTrue(v.fretSurfaceForTest().active)
        val src = ThrowingSource(); ExtensionRegistry.setSource(src)
        repeat(Containment.LIMIT) { v.applyPrefs(prefs) }       // must not throw
        assertFalse("frets are off", v.fretSurfaceForTest().active)
        assertTrue(Containment.isDisabled(Feature.FRETS))
        val stamps = src.stamps
        v.applyPrefs(prefs); v.setSuggestions(listOf("that", "the", "this"))   // the strip still works
        assertEquals("a tripped switch stops reading the registry", stamps, src.stamps)
        assertEquals(listOf("that", "the", "this"), v.suggestionsForTest)
    }

    @Test fun `frets - a throwing draw clears the labels and never escapes onDraw`() {
        val v = fretBoard()
        v.setWordState("th", "th"); v.setSuggestions(listOf("that", "the", "this"))
        val surface = v.fretSurfaceForTest()
        assertTrue(surface.segs.isNotEmpty())
        val boom = object : Canvas() {
            override fun drawRoundRect(l: Float, t: Float, r: Float, b: Float, rx: Float, ry: Float, p: android.graphics.Paint) = error("canvas gone")
            override fun drawRoundRect(rect: android.graphics.RectF, rx: Float, ry: Float, p: android.graphics.Paint) = error("canvas gone")
        }
        surface.draw(boom, 1f, SkinTheme(), 0xFF8E7BFF.toInt(), true)   // must not throw
        assertTrue("the surface switched itself off for this frame", surface.segs.isEmpty())
        assertEquals(1, Containment.failureCount(Feature.FRETS))
        // the board itself still draws and takes taps
        val bmp = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
    }

    // ── theme overlay

    private class ThrowingPrefs(private val base: SharedPreferences) : SharedPreferences by base {
        var reads = 0
        override fun getString(key: String?, defValue: String?): String? { reads++; throw IllegalStateException("prefs gone") }
    }

    @Test fun `theme overlay - a throwing theme read hands back the plain prefs and trips after three`() {
        val p = ThrowingPrefs(prefs)
        repeat(Containment.LIMIT) { assertSame(p, ThemeApply.overlay(ctx, p)) }
        assertTrue(Containment.isDisabled(Feature.THEME_OVERLAY))
        val reads = p.reads
        assertSame(p, ThemeApply.overlay(ctx, p))
        assertEquals("a tripped overlay does not touch the theme code", reads, p.reads)
    }

    @Test fun `theme overlay - a board still builds when the overlay is broken`() {
        val p = ThrowingPrefs(prefs)
        // applyPrefs reads other keys from the overlay result; the throwing getString is only for the theme id read, so
        // route the board through the real prefs after the failed overlay.
        assertSame(p, ThemeApply.overlay(ctx, p))
        NativeKeyboardView(ctx).applyPrefs(prefs)
        NativeLandscapeKeyboardView(ctx).applyPrefs(prefs)
    }

    // ── extension tab

    private class Host(val onGesture: () -> ExtGestureContext) : FakeToolsHost() {
        override fun extensionGesture(readText: Boolean): ExtGestureContext = onGesture()
    }

    private fun tabManifest() = ExtTestKit.minimalManifest("com.example.note", "1.0.0", listOf("typed:read")).also {
        it.getJSONObject("contributes").getJSONArray("action").getJSONObject(0).put("template", "Note: {{typed}}")
        it.getJSONObject("contributes").getJSONArray("toolsTab").getJSONObject(0).put("title", "Note").put("icon", "N")
            .put("ui", org.json.JSONArray("""[{"type":"button","label":"Insert note","action":"hi","primary":true}]"""))
    }

    private fun texts(v: View, out: MutableList<TextView> = ArrayList()): List<TextView> {
        if (v is TextView) out += v
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    private fun panel(host: ToolsHost): NativeToolsPanel {
        val p = NativeToolsPanel(ctx, host)
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        return p
    }

    @Test fun `extension tab - a throwing host on a tap shows the failure line, the panel survives, then the tab goes away`() {
        val store = ExtensionStore.forContext(ctx)
        store.install(ExtTestKit.readOk(ExtTestKit.packageBytes(tabManifest())), ExtSource.SIDELOAD, "fan-made")
        store.setEnabled("com.example.note", true)
        ExtensionRegistry.resetForTest()
        val p = panel(Host { throw IllegalStateException("host gone") })
        p.open("ext:com.example.note:t")
        val current = NativeToolsPanel::class.java.getDeclaredField("currentTabView").also { it.isAccessible = true }.get(p) as View
        assertTrue(current is ExtensionToolsTabView)
        repeat(Containment.LIMIT) { texts(current).first { it.text == "Insert note" }.performClick() }   // must not throw
        assertTrue(texts(current).any { it.text == ctx.getString(R.string.ext_msg_failed) })
        assertTrue(Containment.isDisabled(Feature.EXTENSION_TAB))
        // switched off: the panel no longer lists the extension's tab and opening it shows the placeholder
        val again = panel(Host { ExtGestureContext(false, "x", null) }); again.open("clip")
        assertFalse(again.navTabIds().any { it.startsWith("ext:") })
        again.open("ext:com.example.note:t")
    }

    @Test fun `extension tab - a throwing registry snapshot read cannot stop the panel opening`() {
        ExtensionRegistry.setSource(ThrowingSource())
        val p = panel(Host { ExtGestureContext(false, "x", null) })
        repeat(Containment.LIMIT + 1) { p.open("clip") }   // must not throw
        assertTrue(Containment.isDisabled(Feature.EXTENSION_TAB))
        p.open("clip")
    }

    // ── thumbnails

    @Test fun `thumbnails - a throwing ready callback is contained and a tripped loader answers with placeholders`() {
        val dir = File(ctx.filesDir, "stickers").also { it.mkdirs() }
        val f = File(dir, "a.png")
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, f.outputStream())
        val loader = StickerThumbnailLoader(ctx)
        repeat(Containment.LIMIT) { i ->
            loader.load("a.png", 8 + i) { error("view gone") }
            val end = System.nanoTime() + 5_000_000_000L
            while (Containment.failureCount(Feature.THUMBNAILS) <= i && System.nanoTime() < end) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10)
            }
        }
        assertTrue(Containment.isDisabled(Feature.THUMBNAILS))
        var got: Bitmap? = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        loader.load("a.png", 99) { got = it }
        assertEquals("a tripped loader answers synchronously with the placeholder", null, got)
        loader.shutdown()
    }

    // ── thumbnail loaders survive a detach/re-attach

    @Test fun `sticker loader - loading after a detach rebuilds the executor instead of throwing out of onDraw`() {
        val dir = File(ctx.filesDir, "stickers").also { it.mkdirs() }
        Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, File(dir, "b.png").outputStream())
        val loader = StickerThumbnailLoader(ctx)
        loader.shutdown()                       // onDetachedFromWindow
        var got: Bitmap? = null
        loader.load("b.png", 8) { got = it }    // the view drew again after re-attaching
        val end = System.nanoTime() + 5_000_000_000L
        while (got == null && System.nanoTime() < end) { org.robolectric.shadows.ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        assertTrue("the thumbnail still loads after a re-attach", got != null)
        loader.shutdown()
    }
}
