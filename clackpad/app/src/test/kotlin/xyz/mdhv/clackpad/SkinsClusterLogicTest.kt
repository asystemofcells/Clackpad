package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Pure-logic pins for the "skins cluster" fixes (item3-a through item3-h, item3-f,
 * item3-x1) that don't need a Canvas to verify — reached via reflection since
 * [KeycapPainter]/[CasePainter]/[NativeTrackpad] keep this logic `private` (it's an
 * implementation detail of the render path, not part of their public API). A full
 * pixel-level check of the same fixes lives in [SkinParityRenderTest] /
 * [NativeTrackpadRenderTest] (Robolectric render + `scripts/skin_parity_diff.py`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SkinsClusterLogicTest {

    private fun context() = RuntimeEnvironment.getApplication()

    private fun <T> callPrivate(target: Any, name: String, vararg args: Any?): T {
        val method = target.javaClass.declaredMethods.first { it.name == name && it.parameterCount == args.size }
        method.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return method.invoke(target, *args) as T
    }

    // ── item3-c: pressedDim — candy/jelly-space's ::before dim STACKS with the
    // generic .72 ancestor filter instead of standing alone. ────────────────────

    @Test
    fun pressedDim_candyStacksGenericWithOwnBefore() {
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "candy"))
        val dim = callPrivate<Float>(painter, "pressedDim", "candy", CapKind.LETTER)
        assertEquals(0.648f, dim, 1e-4f) // .72 (element) * .90 (::before)
    }

    @Test
    fun pressedDim_jellySpaceStacksGenericWithOwnBefore() {
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "jelly"))
        val dim = callPrivate<Float>(painter, "pressedDim", "jelly", CapKind.SPACE)
        assertEquals(0.6192f, dim, 1e-4f) // .72 (element) * .86 (::before)
    }

    @Test
    fun pressedDim_jellyLetterIsUnstacked() {
        // jelly LETTER/BKSP/ENTER declare `.pressed` directly on the ELEMENT (865-866),
        // out-specifying (not stacking with) the generic ancestor rule.
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "jelly"))
        val dim = callPrivate<Float>(painter, "pressedDim", "jelly", CapKind.LETTER)
        assertEquals(0.86f, dim, 1e-4f)
    }

    @Test
    fun pressedDim_softIsUnchanged() {
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "soft"))
        val dim = callPrivate<Float>(painter, "pressedDim", "soft", CapKind.LETTER)
        assertEquals(0.72f, dim, 1e-4f)
    }

    // ── item3-b: elementDim — the HOST element's own filter:brightness(), which
    // diverges from the cap-art dim for several styles. ─────────────────────────

    @Test
    fun elementDim_candyIsGenericNotOwnDim() {
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "candy"))
        // candy never redeclares `filter` on the element (778-779/796 are ::before-scoped)
        // — every kind falls through to the generic .72, NOT candy's own cap-art .90.
        assertEquals(0.72f, callPrivate<Float>(painter, "elementDim", "candy", CapKind.LETTER), 1e-4f)
        assertEquals(0.72f, callPrivate<Float>(painter, "elementDim", "candy", CapKind.SPACE), 1e-4f)
    }

    @Test
    fun elementDim_jellySpaceIsGenericButLetterIsOwn() {
        val painter = KeycapPainter(context(), SkinTheme(keyStyle = "jelly"))
        assertEquals(0.72f, callPrivate<Float>(painter, "elementDim", "jelly", CapKind.SPACE), 1e-4f)
        assertEquals(0.86f, callPrivate<Float>(painter, "elementDim", "jelly", CapKind.LETTER), 1e-4f)
        assertEquals(0.86f, callPrivate<Float>(painter, "elementDim", "jelly", CapKind.BKSP), 1e-4f)
    }

    @Test
    fun elementDim_otherStylesMatchTheirOwnPressedRule() {
        val painter = KeycapPainter(context(), SkinTheme())
        assertEquals(0.70f, callPrivate<Float>(painter, "elementDim", "sharp", CapKind.LETTER), 1e-4f)
        assertEquals(0.76f, callPrivate<Float>(painter, "elementDim", "jellybean", CapKind.LETTER), 1e-4f)
        assertEquals(0.74f, callPrivate<Float>(painter, "elementDim", "blocky", CapKind.LETTER), 1e-4f)
        assertEquals(0.85f, callPrivate<Float>(painter, "elementDim", "stone", CapKind.LETTER), 1e-4f)
        assertEquals(1.35f, callPrivate<Float>(painter, "elementDim", "holo", CapKind.LETTER), 1e-4f)
    }

    // ── item3-g/h: braille substitution + caselessness. ─────────────────────────

    @Test
    fun brailleFor_substitutesLettersCaselessly() {
        val painter = KeycapPainter(context(), SkinTheme())
        assertEquals("⠛", callPrivate<String>(painter, "brailleFor", "G")) // caps-on legend still maps
        assertEquals("⠛", callPrivate<String>(painter, "brailleFor", "g"))
        assertEquals("⠺", callPrivate<String>(painter, "brailleFor", "W"))
        assertEquals("⠟", callPrivate<String>(painter, "brailleFor", "q"))
    }

    @Test
    fun brailleFor_leavesNonLettersAlone() {
        val painter = KeycapPainter(context(), SkinTheme())
        assertEquals("5", callPrivate<String>(painter, "brailleFor", "5"))
        assertEquals(",", callPrivate<String>(painter, "brailleFor", ","))
    }

    // ── item3-d: chin skins — the raw-colour/gradient fallback and the fret table. ──

    @Test
    fun chinSkin_fretTableMatchesReferenceColours() {
        val painter = CasePainter(context(), SkinTheme(fretColorway = "violet"))
        val (fill, txt) = callPrivate<Pair<Fill, Int>>(painter, "fretChinFill")
        assertNotNull(fill)
        assertEquals(SkinTokens.hex("#ffffff"), txt) // non-silver/gold -> light text
    }

    @Test
    fun chinSkin_fretTableSilverGetsDarkText() {
        val painter = CasePainter(context(), SkinTheme(fretColorway = "silver"))
        val (_, txt) = callPrivate<Pair<Fill, Int>>(painter, "fretChinFill")
        assertEquals(SkinTokens.hex("#1a1a1a"), txt)
    }

    @Test
    fun chinSkin_textColorOverrideOnlyForMatchedSkins() {
        // A matched built-in skin or 'fret' declares its own engraved-text colour...
        val fretPainter = CasePainter(context(), SkinTheme(chinBg = "fret", fretColorway = "silver"))
        assertNotNull(callPrivate<Int?>(fretPainter, "chinSkinTextColor"))
        val leatherPainter = CasePainter(context(), SkinTheme(chinBg = "leather"))
        assertNotNull(callPrivate<Int?>(leatherPainter, "chinSkinTextColor"))
        // ...but a raw colour or custom image never touches `el.style.color` in
        // applyChinSkin, so the caller must fall back to its own cascade colour.
        val rawPainter = CasePainter(context(), SkinTheme(chinBg = "#8f1f14"))
        assertNull(callPrivate<Int?>(rawPainter, "chinSkinTextColor"))
    }

    // ── item3-e: chin sticker parsing defaults (x=.5,y=.5,s=1,r=0). ─────────────

    @Test
    fun chinStickers_parsesFieldsAndDefaults() {
        val json = "[{\"e\":\"⭐\",\"x\":0.3,\"y\":0.4,\"s\":1.2,\"r\":15},{\"e\":\"🔥\"}]"
        val painter = CasePainter(context(), SkinTheme(chinStickers = json))
        val list = callPrivate<List<Any>>(painter, "parseChinStickers", json)
        assertEquals(2, list.size)
        val cls = list[0].javaClass
        val eField = cls.getDeclaredField("emoji").apply { isAccessible = true }
        val xField = cls.getDeclaredField("x").apply { isAccessible = true }
        val sField = cls.getDeclaredField("s").apply { isAccessible = true }
        assertEquals("⭐", eField.get(list[0]))
        assertEquals(0.3f, xField.get(list[0]))
        // second sticker omits x/y/s/r entirely -> defaults .5/.5/1/0
        assertEquals(0.5f, xField.get(list[1]))
        assertEquals(1.0f, sField.get(list[1]))
    }

    @Test
    fun chinStickers_toleratesMalformedJson() {
        val painter = CasePainter(context(), SkinTheme())
        val list = callPrivate<List<Any>>(painter, "parseChinStickers", "not json")
        assertTrue(list.isEmpty())
    }

    // ── item3-f: trackball chrome ring colours. ─────────────────────────────────

    @Test
    fun trackballChromeColor_defaultsToSilver() {
        val trackpad = NativeTrackpad(context())
        assertEquals(android.graphics.Color.argb(77, 210, 210, 220), callPrivate<Int>(trackpad, "trackballChromeColor"))
    }

    @Test
    fun trackballChromeColor_appliesPrefToken() {
        val trackpad = NativeTrackpad(context())
        val prefs = context().getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putString("trackball_chrome", "gold").apply()
        trackpad.applyPrefs(prefs)
        assertEquals(android.graphics.Color.argb(102, 200, 155, 30), callPrivate<Int>(trackpad, "trackballChromeColor"))
    }
}
