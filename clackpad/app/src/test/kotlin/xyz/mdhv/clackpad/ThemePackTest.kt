package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parser, validator, contrast rules, limits and the pack -> pref mapping of `clackpad-theme/1`. Plain JVM. */
class ThemePackTest {

    private fun pack(body: String = "", id: String = "t1") =
        """{"format":"clackpad-theme/1","id":"$id","name":"T"${if (body.isEmpty()) "" else ",$body"}}"""

    private fun ok(json: String): ThemePack = ThemePack.parse(json).let { assertTrue(it.errors.toString(), it.ok); it.pack!! }
    private fun rejected(json: String): List<String> = ThemePack.parse(json).let { assertFalse("expected rejection", it.ok); it.errors }

    private fun zip(entries: Map<String, ByteArray>): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z -> for ((n, b) in entries) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bo.toByteArray()
    }

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)

    @Test fun `minimal pack parses and resolves to no overrides`() {
        val p = ok(pack())
        assertEquals("t1", p.id)
        assertTrue(p.toPrefOverrides().isEmpty())
    }

    @Test fun `wrong or missing format is rejected`() {
        assertTrue(rejected("""{"id":"abc","name":"x"}""").single().contains("unsupported format"))
        assertTrue(rejected("""{"format":"clackpad-theme/2","id":"abc","name":"x"}""").single().contains("unsupported format"))
        assertEquals(listOf("not valid JSON"), rejected("{nope"))
    }

    @Test fun `id and name rules`() {
        assertTrue(rejected(pack(id = "Bad Id")).any { it.startsWith("id:") })
        assertTrue(rejected(pack(id = "a")).any { it.startsWith("id:") })
        assertTrue(rejected("""{"format":"clackpad-theme/1","name":"x"}""").any { it.startsWith("id:") })
        assertTrue(rejected("""{"format":"clackpad-theme/1","id":"abc","name":"${"n".repeat(41)}"}""").any { it.startsWith("name:") })
        ok(pack(id = "a.b_c-1"))
    }

    @Test fun `unknown keys are ignored with a warning`() {
        val r = ThemePack.parse(pack(""""zzz":1,"palette":{"accent":"#8E7BFF","sparkle":"#fff"}"""))
        assertTrue(r.ok)
        assertTrue(r.warnings.contains("unknown key 'zzz' ignored"))
        assertTrue(r.warnings.contains("unknown key 'palette.sparkle' ignored"))
    }

    @Test fun `colour syntaxes`() {
        assertEquals(0xFF112233.toInt(), ThemeColor.parse("#123"))
        assertEquals(0xFF112233.toInt(), ThemeColor.parse("#112233"))
        assertEquals(0x80112233.toInt(), ThemeColor.parse("#11223380"))
        assertEquals(0x80112233.toInt(), ThemeColor.parse("rgba(17, 34, 51, 0.5)"))
        assertEquals(0xFF112233.toInt(), ThemeColor.parse("rgb(17,34,51)"))
        assertNull(ThemeColor.parse("red"))
        assertNull(ThemeColor.parse("#12"))
        assertNull(ThemeColor.parse("rgb(300,0,0)"))
        assertNull(ThemeColor.parse("url(http://x)"))
        assertTrue(rejected(pack(""""palette":{"accent":"chartreuse"}""")).single().contains("palette.accent"))
    }

    @Test fun `key style names and bounds`() {
        assertEquals("stone", ok(pack(""""keys":{"style":"stone"}""")).keys.style)
        assertTrue(rejected(pack(""""keys":{"style":"neon"}""")).single().startsWith("keys.style"))
        assertTrue(rejected(pack(""""keys":{"colorway":"pink"}""")).single().startsWith("keys.colorway"))
        assertTrue(rejected(pack(""""keys":{"fret":"red"}""")).single().startsWith("keys.fret"))
        val radiusTooBig = """"keys":{"style":{"type":"parametric","form":"flat","radius":17}}"""
        assertTrue(rejected(pack(radiusTooBig)).single().startsWith("keys.style.radius"))
        assertTrue(rejected(pack(""""keys":{"style":{"type":"parametric","form":"flat","radius":-1}}""")).single().startsWith("keys.style.radius"))
        assertTrue(rejected(pack(""""keys":{"style":{"type":"parametric","form":"flat","radius":4,"depth":1.5}}""")).single().startsWith("keys.style.depth"))
        assertTrue(rejected(pack(""""keys":{"style":{"type":"parametric","form":"blob","radius":4}}""")).any { it.startsWith("keys.style.form") })
        assertTrue(rejected(pack(""""keys":{"style":{"type":"parametric","form":"flat"}}""")).any { it.startsWith("keys.style.radius") })
    }

    @Test fun `parametric style quantises onto an existing renderer`() {
        fun style(form: String, r: Float, depth: Float = 0f, bevel: Float = 0f) =
            ThemeLimits.quantise(ThemePack.Parametric(form, r, depth, bevel))
        assertEquals("sharp", style("flat", 0f))
        assertEquals("sharp", style("flat", 3f))
        assertEquals("soft", style("flat", 8f))
        assertEquals("jelly", style("raised", 12f, depth = .8f))
        assertEquals("angled", style("raised", 2f, bevel = .9f))
        assertEquals("soft", style("raised", 6f, depth = .2f))
        val p = ok(pack(""""keys":{"style":{"type":"parametric","form":"flat","radius":0}}"""))
        assertEquals("sharp", p.toPrefOverrides()["key_style"])
    }

    @Test fun `ink below 4_5 on surface is auto-corrected, not rejected`() {
        val r = ThemePack.parse(pack(""""palette":{"surface":"#202020","ink":"#303030"}"""))
        assertTrue(r.ok)
        assertTrue(r.warnings.single { it.startsWith("palette.ink") }.contains("auto-corrected"))
        val p = r.pack!!
        assertTrue(AccentInk.contrast(p.palette.ink!!, p.palette.surface!!) >= 4.5)
    }

    @Test fun `good contrast is left alone`() {
        val r = ThemePack.parse(pack(""""palette":{"surface":"#121212","ink":"#ECE8E4"}"""))
        assertEquals(emptyList<String>(), r.warnings)
        assertEquals(0xFFECE8E4.toInt(), r.pack!!.palette.ink)
    }

    @Test fun `translucent ink is judged composited over the surface`() {
        // 18% white on near-black is not legible even though the base colour is white.
        val r = ThemePack.parse(pack(""""palette":{"surface":"#121212","ink":"rgba(255,255,255,0.18)"}"""))
        assertTrue(r.warnings.any { it.startsWith("palette.ink") })
        assertTrue(AccentInk.contrast(r.pack!!.palette.ink!!, 0xFF121212.toInt()) >= 4.5)
    }

    @Test fun `light ink on a light-board style is corrected for the key face`() {
        val r = ThemePack.parse(pack(""""keys":{"style":"chalk"},"palette":{"ink":"#F2F2F2"}"""))
        assertTrue(r.warnings.any { it.startsWith("legend ink") })
        assertTrue(AccentInk.contrast(r.pack!!.palette.ink!!, 0xFFF5F3ED.toInt()) >= 3.0)
        // and the same ink is fine on a dark-board style
        assertEquals(emptyList<String>(), ThemePack.parse(pack(""""keys":{"style":"soft"},"palette":{"ink":"#F2F2F2"}""")).warnings)
    }

    @Test fun `accent-ink that cannot be read on the accent is corrected`() {
        val r = ThemePack.parse(pack(""""palette":{"accent":"#8E7BFF","accent-ink":"#9A8CFF"}"""))
        assertTrue(r.warnings.any { it.startsWith("palette.accent-ink") })
        assertTrue(AccentInk.contrast(r.pack!!.palette.accentInk!!, 0xFF8E7BFF.toInt()) >= 3.0)
    }

    @Test fun `overrides use the keys the views read`() {
        val p = ok(pack("""
            "palette":{"accent":"#FF7AB6","ink":"#E9E4FF","surface":"#101018","danger":"#FF5C5C","success":"#54E0B0","warning":"#FFA43D"},
            "keys":{"style":"candy","colorway":"silver","fret":"gold","legend":"blank","roles":{"alt":"#CFE8FF","modifiers":"#3DA5FF","cursor":"#BFF3C8"}},
            "board":{"texture":"leather"},
            "motion":{"finish":"radiant","tint":"#C7EF9E","reduce":true}"""))
        val o = p.toPrefOverrides()
        assertEquals("#FF7AB6", o["glow_color"]); assertEquals("#FF7AB6", o["glide_color"])
        assertEquals("#E9E4FF", o["primary_color"]); assertEquals("#CFE8FF", o["alt_color"])
        assertEquals("#3DA5FF", o["caps_color"]); assertEquals("#BFF3C8", o["cursor_color"])
        assertEquals("#FF5C5C", o["batt_low_color"]); assertEquals("#FFA43D", o["batt_mid_color"]); assertEquals("#54E0B0", o["batt_high_color"])
        assertEquals("candy", o["key_style"]); assertEquals("silver", o["colorway"]); assertEquals("gold", o["fret_colorway"]); assertEquals("blank", o["legend_style"])
        assertEquals("leather", o["chin_bg"])  // an explicit texture wins over the surface colour
        assertEquals("pulse", o["space_anim"]); assertEquals("breathing", o["key_light_effect"]); assertEquals("#C7EF9E", o["key_light_color"])
        assertEquals(true, o["reduced_motion"])
        // every key is one the app actually reads, with the right value type
        for ((k, v) in o) assertTrue("$k", v is String || v is Boolean)
    }

    @Test fun `surface becomes the chin colour only when no board is given`() {
        assertEquals("#101018", ok(pack(""""palette":{"surface":"#101018"}""")).toPrefOverrides()["chin_bg"])
        assertEquals("#334455", ok(pack(""""palette":{"surface":"#101018"},"board":{"color":"#334455"}""")).toPrefOverrides()["chin_bg"])
    }

    @Test fun `reflective switches emission off and a pack never turns reduce motion off`() {
        val o = ok(pack(""""motion":{"finish":"reflective","reduce":false}""")).toPrefOverrides()
        assertEquals("none", o["space_anim"]); assertEquals("none", o["key_light_effect"])
        assertFalse(o.containsKey("reduced_motion"))
        assertTrue(rejected(pack(""""motion":{"finish":"molten"}""")).single().startsWith("motion.finish"))
        assertTrue(rejected(pack(""""motion":{"calm-ms":99999}""")).single().startsWith("motion.calm-ms"))
        assertTrue(rejected(pack(""""motion":{"reduce":"yes"}""")).single().startsWith("motion.reduce"))
    }

    @Test fun `type family is limited to the system families`() {
        assertEquals("mono", ok(pack(""""type":{"family":"mono"}""")).type.family)
        assertTrue(rejected(pack(""""type":{"family":"Comic Sans"}""")).single().startsWith("type.family"))
    }

    @Test fun `string fields are length and control-character checked`() {
        assertTrue(rejected(pack().replace("\"name\":\"T\"", "\"name\":\"a\\u0007b\"")).any { it.startsWith("name:") })
        assertTrue(rejected("""{"format":"clackpad-theme/1","id":"abc","name":"x","description":"${"d".repeat(141)}"}""").any { it.startsWith("description") })
    }

    @Test fun `oversize json is rejected`() {
        val big = pack(""""description":"x"""") + " ".repeat(ThemeLimits.MAX_JSON_BYTES)
        assertTrue(rejected(big).single().contains("larger"))
    }

    // ── bundles ──────────────────────────────────────────────────────────────────────────

    @Test fun `bare json bytes install like a bundle`() {
        assertTrue(ThemeParser.parseBundle(pack().toByteArray()).ok)
    }

    @Test fun `zip with a bundled chin image becomes a data uri override`() {
        val z = zip(mapOf("theme.json" to pack(""""board":{"image":"images/chin.png"}""").toByteArray(), "images/chin.png" to png))
        val r = ThemeParser.parseBundle(z)
        assertTrue(r.errors.toString(), r.ok)
        assertTrue((r.pack!!.toPrefOverrides()["chin_bg"] as String).startsWith("url(data:image/png;base64,"))
    }

    @Test fun `image limits and path rules`() {
        val j = pack(""""board":{"image":"images/chin.png"}""").toByteArray()
        val big = png + ByteArray(ThemeLimits.MAX_IMAGE_BYTES)
        assertTrue(ThemeParser.parseBundle(zip(mapOf("theme.json" to j, "images/chin.png" to big))).errors.single().contains("larger"))
        // exactly at the cap is fine
        val atCap = png + ByteArray(ThemeLimits.MAX_IMAGE_BYTES - png.size)
        assertTrue(ThemeParser.parseBundle(zip(mapOf("theme.json" to j, "images/chin.png" to atCap))).ok)
        // not an image
        assertTrue(ThemeParser.parseBundle(zip(mapOf("theme.json" to j, "images/chin.png" to "hello world, not png".toByteArray()))).errors.single().contains("PNG/JPEG/WebP"))
        // referenced but absent
        assertTrue(ThemeParser.parseBundle(zip(mapOf("theme.json" to j))).errors.single().contains("not in the bundle"))
        // URLs / traversal / absolute paths are never fetched or read
        for (bad in listOf("http://evil/x.png", "../x.png", "/etc/passwd", "images/../x.png", "file:///x.png", "data:image/png;base64,AAAA")) {
            val e = rejected(pack(""""board":{"image":"$bad"}"""))
            assertTrue(bad, e.single().startsWith("board.image"))
        }
    }

    @Test fun `zip hardening`() {
        val j = pack().toByteArray()
        // traversal names are never extracted and never read: ignored with a warning
        val r = ThemeParser.parseBundle(zip(mapOf("theme.json" to j, "../../evil.sh" to "x".toByteArray())))
        assertTrue(r.ok); assertTrue(r.warnings.any { it.contains("ignored") })
        // too many files
        val many = (1..ThemeLimits.MAX_ZIP_ENTRIES + 1).associate { "f$it.txt" to ByteArray(1) } + ("theme.json" to j)
        assertTrue(ThemeParser.parseBundle(zip(many)).errors.single().contains("too many files"))
        // no theme.json
        assertTrue(ThemeParser.parseBundle(zip(mapOf("readme.txt" to ByteArray(1)))).errors.single().contains("theme.json missing"))
        // a zip bomb (tiny archive, huge theme.json) stops at the cap
        val bomb = zip(mapOf("theme.json" to ByteArray(5_000_000) { ' '.code.toByte() }))
        assertTrue(bomb.size < ThemeLimits.MAX_BUNDLE_BYTES)
        assertTrue(ThemeParser.parseBundle(bomb).errors.single().contains("larger"))
        // whole file over the cap
        assertTrue(ThemeParser.parseBundle(ByteArray(ThemeLimits.MAX_BUNDLE_BYTES + 1)).errors.single().contains("larger"))
        // a truncated archive is an error, not a crash
        assertFalse(ThemeParser.parseBundle(zip(mapOf("theme.json" to j)).copyOf(20)).ok)
    }

    @Test fun `a pack contains data only - no field can carry code or a url`() {
        // The only string fields that reach the app are enumerated names, colours and bundle paths; anything else is ignored.
        val r = ThemePack.parse(pack(""""script":"alert(1)","palette":{"accent":"javascript:alert(1)"}"""))
        assertFalse(r.ok)
        assertTrue(r.errors.single().startsWith("palette.accent"))
    }

    @Test fun `a swatch is always available`() {
        assertNotNull(ok(pack()).swatchColor())
        assertEquals(0xFFFF7AB6.toInt(), ok(pack(""""palette":{"accent":"#FF7AB6"}""")).swatchColor())
    }
}
