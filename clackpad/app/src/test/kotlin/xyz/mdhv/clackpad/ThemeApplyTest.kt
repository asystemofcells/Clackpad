package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
 * The application path of a theme pack: an inactive theme changes nothing (same SharedPreferences instance,
 * pixel-identical boards), an active one renders exactly what the same prefs written by hand would, in both
 * orientations, and Settings > Appearance > Theme drives it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1080dp-h2000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeApplyTest {

    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private val installed = ArrayList<String>()

    @Before fun setUp() { org.robolectric.shadows.ShadowChoreographer.setPaused(true); prefs.edit().clear().commit() }
    @After fun tearDown() { installed.forEach { ThemeStore.of(ctx).uninstall(it) } }

    private fun seed(vararg kv: Pair<String, Any>): SharedPreferences {
        val e = prefs.edit().clear()
        for ((k, v) in kv) when (v) { is String -> e.putString(k, v); is Boolean -> e.putBoolean(k, v) }
        e.commit()
        return prefs
    }

    private fun draw(v: View): Bitmap {
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
    private fun portrait(p: SharedPreferences) = pixels(draw(NativeKeyboardView(ctx).also { it.applyPrefs(p) }))
    private fun landscape(p: SharedPreferences) = pixels(draw(NativeLandscapeKeyboardView(ctx).also { it.applyPrefs(p) }))

    @Test fun `no theme, default and unknown ids hand the views the very same prefs`() {
        assertSame(prefs, ThemeApply.overlay(ctx, prefs))
        seed(ThemeStore.ACTIVE_KEY to "default"); assertSame(prefs, ThemeApply.overlay(ctx, prefs))
        seed(ThemeStore.ACTIVE_KEY to "no-such-theme"); assertSame(prefs, ThemeApply.overlay(ctx, prefs))
    }

    @Test fun `default theme is pixel-identical to no theme - portrait and landscape`() {
        val plain = seed(); val p0 = portrait(plain); val l0 = landscape(plain)
        val dflt = seed(ThemeStore.ACTIVE_KEY to "default")
        assertArrayEquals(p0, portrait(dflt)); assertArrayEquals(l0, landscape(dflt))
    }

    @Test fun `a built-in skin pack renders what the same prefs by hand render`() {
        val byHand = seed("key_style" to "stone", "colorway" to "black")
        val hp = portrait(byHand); val hl = landscape(byHand)
        val viaPack = seed(ThemeStore.ACTIVE_KEY to "stone")
        assertArrayEquals(hp, portrait(viaPack)); assertArrayEquals(hl, landscape(viaPack))
        assertFalse("stone must look different from the default board", hp.contentEquals(portrait(seed())))
    }

    @Test fun `candy and chalk packs match their by-hand prefs`() {
        assertArrayEquals(portrait(seed("key_style" to "candy", "colorway" to "silver")), portrait(seed(ThemeStore.ACTIVE_KEY to "candy")))
        assertArrayEquals(portrait(seed("key_style" to "chalk")), portrait(seed(ThemeStore.ACTIVE_KEY to "chalk")))
    }

    @Test fun `an imported pack is the user's prefs plus the pack's overrides - and only those`() {
        val bytes = File("../extensions-catalog/themes/hyle-radiant.cptheme").readBytes()
        assertTrue(ThemeStore.of(ctx).install(bytes).ok); installed += "hyle-radiant"
        // the user's own, unrelated choices stay; the pack's keys win
        val ov = ThemeRegistry.get("hyle-radiant")!!.overrides
        val all = ArrayList<Pair<String, Any>>().apply { add("glow_color" to "#FF0000"); ov.forEach { (k, v) -> add(k to v) } }
        // one SharedPreferences instance backs every seed(), so each render is taken before the next seed
        seed(*all.toTypedArray())
        val handP = portrait(prefs); val handL = landscape(prefs)
        seed("glow_color" to "#FF0000", ThemeStore.ACTIVE_KEY to "hyle-radiant")
        val packP = portrait(prefs); val packL = landscape(prefs)
        assertArrayEquals(handP, packP)
        assertArrayEquals(handL, packL)
        seed()
        assertFalse(packP.contentEquals(portrait(prefs)))
        // and the overlay reads through for anything the pack does not set
        seed("glow_color" to "#FF0000", "legend_style" to "blank", ThemeStore.ACTIVE_KEY to "hyle-radiant")
        val over = ThemeApply.overlay(ctx, prefs)
        assertEquals("blank", over.getString("legend_style", ""))
        assertEquals("#8E7BFF", over.getString("glow_color", "")?.uppercase())      // the pack's accent beats the user's red
        seed("batt_mid_color" to "#123456", "primary_color" to "#ABCDEF", ThemeStore.ACTIVE_KEY to "hyle-radiant")
        assertEquals("#E0941A", ThemeApply.overlay(ctx, prefs).getString("batt_mid_color", "")?.uppercase())   // set by the pack: wins
        assertEquals("", ThemeApply.overlay(ctx, prefs).getString("never_set_key", ""))
    }

    @Test fun `a pack that asks for reduced motion sets it, and one that does not leaves the user's setting`() {
        val on = """{"format":"clackpad-theme/1","id":"calm-x","name":"Calm","motion":{"reduce":true}}"""
        assertTrue(ThemeStore.of(ctx).install(on.toByteArray()).ok); installed += "calm-x"
        seed(ThemeStore.ACTIVE_KEY to "calm-x")
        assertTrue(ThemeApply.overlay(ctx, prefs).getBoolean("reduced_motion", false))
        val view = NativeLandscapeKeyboardView(ctx).also { it.applyPrefs(prefs) }
        assertTrue(view.reducedMotionForTest)
        seed(ThemeStore.ACTIVE_KEY to "stone", "reduced_motion" to true)
        assertTrue(ThemeApply.overlay(ctx, prefs).getBoolean("reduced_motion", false))
    }

    // ── Settings > Appearance > Theme ────────────────────────────────────────────────────

    private fun settings(): SettingsActivity {
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(ctx)
        prefs.edit().clear().putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(ctx, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return a
    }

    private fun appearance(a: SettingsActivity): LinearLayout {
        val show = SettingsActivity::class.java.getDeclaredMethod("showSection", String::class.java).also { it.isAccessible = true }
        show.invoke(a, "appearance"); shadowOf(Looper.getMainLooper()).idle()
        val f = SettingsActivity::class.java.getDeclaredField("contentHolder").also { it.isAccessible = true }
        return f.get(a) as LinearLayout
    }

    private fun all(v: View): Sequence<View> = sequence { yield(v); if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i))) }

    private fun pickerRow(holder: View, label: String): View =
        all(holder).first { it.isClickable && it.contentDescription?.toString() == label && it.parent is LinearLayout && (it.parent as View).tag == SettingsActivity.OPTION_TAG }

    @Test fun `the Theme picker lists built-ins, applies a tap, imports and deletes`() {
        val a = settings()
        var holder = appearance(a)
        val picker = all(holder).first { it.tag == SettingsActivity.OPTION_TAG && it is LinearLayout && it.childCount == ThemeRegistry.all().size }
        assertTrue("Theme picker row is one counted option", picker.tag == SettingsActivity.OPTION_TAG)
        for (name in listOf("Default", "Stone", "Candy", "Chalk")) assertNotNull(name, pickerRow(holder, name))
        assertTrue(all(holder).filterIsInstance<TextView>().any { it.text.toString() == "Import theme…" })
        // built-ins cannot be deleted from here
        assertTrue(all(pickerRow(holder, "Stone")).none { it.contentDescription?.toString()?.startsWith("Delete theme") == true })

        pickerRow(holder, "Candy").performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("candy", prefs.getString(ThemeStore.ACTIVE_KEY, ""))

        // an imported pack appears, becomes active, and can be deleted with a 48dp target
        assertTrue(ThemeStore.of(ctx).install(File("../extensions-catalog/themes/hyle-reflective.cptheme").readBytes()).ok); installed += "hyle-reflective"
        holder = appearance(a)
        val row = pickerRow(holder, "Hyle Reflective")
        val del = all(row).first { it.contentDescription?.toString() == "Delete theme Hyle Reflective" }
        assertTrue(del.isClickable)
        del.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST))
        val d = ctx.resources.displayMetrics.density
        assertTrue(del.measuredWidth >= (48 * d).toInt() && del.measuredHeight >= (48 * d).toInt())
        pickerRow(holder, "Hyle Reflective").performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("hyle-reflective", prefs.getString(ThemeStore.ACTIVE_KEY, ""))
        appearance(a)
        val del2 = all(appearance(a)).first { it.contentDescription?.toString() == "Delete theme Hyle Reflective" }
        del2.performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("default", prefs.getString(ThemeStore.ACTIVE_KEY, ""))   // the active pack fell back
        assertEquals(null, ThemeRegistry.get("hyle-reflective"))
    }
}
