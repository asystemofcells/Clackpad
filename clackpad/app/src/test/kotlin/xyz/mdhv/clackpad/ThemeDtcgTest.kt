package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ThemePack.fromDtcg] against Hyle's REAL token files (src/test/resources/hyle-tokens/, copied verbatim from
 * mbaliga/Hyle-Design-System tokens/, Apache-2.0), and the shipped samples under clackpad/extensions-catalog/themes.
 */
class ThemeDtcgTest {

    private fun resource(name: String) = javaClass.getResource("/hyle-tokens/$name")!!.readText()
    /** Hyle's token files have disjoint top-level groups, so merging is a plain union (the script does the same). */
    private val tokens: String by lazy {
        val merged = JSONObject()
        for (f in listOf("color", "control", "dimension", "motion", "shadow", "typography")) {
            val o = JSONObject(resource("$f.json"))
            for (k in o.keys()) merged.put(k, o.get(k))
        }
        merged.toString()
    }
    private fun catalog(rel: String) = File("../extensions-catalog/themes/$rel")

    @Test fun `hyle radiant imports with every token landing where mapped`() {
        val r = ThemePack.fromDtcg(tokens, catalog("mappings/hyle-radiant.mapping.json").readText())
        assertTrue(r.errors.toString(), r.ok)
        assertEquals(emptyList<String>(), r.warnings)
        val p = r.pack!!
        assertEquals("hyle-radiant", p.id)
        assertEquals(0xFF121212.toInt(), p.palette.surface)           // color.palette.field.raised
        assertEquals(0xFFECE8E4.toInt(), p.palette.ink)               // color.palette.ink.pure
        assertEquals(0xFF8E7BFF.toInt(), p.palette.accent)            // color.palette.accent.violet
        assertEquals(0xFFE5564B.toInt(), p.palette.danger)
        assertEquals(0xFFC7EF9E.toInt(), p.motion.tint)               // provenance.native = RadiantHues.RADIUM
        assertEquals("radiant", p.motion.finish)
        assertEquals(300, p.motion.calmMs)                            // duration.calm
        assertEquals("sans", p.type.family)                           // 'Archivo Variable', ... -> sans
        assertEquals(ThemePack.Parametric("raised", 8f, .25f, 0f), p.keys.parametric)  // radius.md, shadow.md blur 8/32
        assertEquals("soft", p.resolvedKeyStyle())
        // hairline was rgba(255,255,255,.14): folded over the canvas, never left translucent in an override
        assertTrue(p.toPrefOverrides().values.none { it is String && it.startsWith("rgba") })
    }

    @Test fun `hyle reflective resolves aliases and square caps`() {
        val r = ThemePack.fromDtcg(tokens, catalog("mappings/hyle-reflective.mapping.json").readText())
        assertTrue(r.errors.toString(), r.ok)
        assertEquals(emptyList<String>(), r.warnings)
        val p = r.pack!!
        assertEquals(0xFF212128.toInt(), p.palette.surface)           // control.surface-raised
        assertEquals(0xFFDDDBD6.toInt(), p.palette.ink)               // control.screen-ink
        assertEquals("mono", p.type.family)
        assertEquals("sharp", p.resolvedKeyStyle())                   // radius.none = 0
        val o = p.toPrefOverrides()
        assertEquals("none", o["space_anim"]); assertEquals("none", o["key_light_effect"])
    }

    @Test fun `aliases are followed and cycles do not hang`() {
        val doc = """{"a":{"${'$'}value":"{b}","${'$'}type":"color"},"b":{"${'$'}value":"{a}","${'$'}type":"color"},
            "c":{"${'$'}value":"{d}","${'$'}type":"color"},"d":{"${'$'}value":"#102030","${'$'}type":"color"}}"""
        val m = """{"meta":{"id":"cyc","name":"C"},"map":{"palette.accent":"c","palette.ink":"a"}}"""
        val r = ThemePack.fromDtcg(doc, m)
        assertTrue(r.ok)
        assertEquals(0xFF102030.toInt(), r.pack!!.palette.accent)
        assertNotNull(r.warnings.single { it.contains("could not be converted") })
    }

    @Test fun `missing tokens warn instead of failing and bad packs still fail validation`() {
        val m = """{"meta":{"id":"gap","name":"G"},"map":{"palette.accent":"color.nope"}}"""
        val r = ThemePack.fromDtcg(tokens, m)
        assertTrue(r.ok); assertTrue(r.warnings.single().contains("not found"))
        // a mapping that yields an out-of-bounds radius is rejected by the same validator
        val big = """{"meta":{"id":"big","name":"B"},"map":{"keys.style.radius":"radius.full"}}"""
        val b = ThemePack.fromDtcg(tokens, big)
        assertFalse(b.ok); assertTrue(b.errors.single().startsWith("keys.style.radius"))
    }

    @Test fun `unusable inputs are errors`() {
        assertFalse(ThemePack.fromDtcg("nope", "{}").ok)
        assertFalse(ThemePack.fromDtcg("{}", "nope").ok)
    }

    @Test fun `the shipped samples are what the script and the importer both produce`() {
        for (n in listOf("radiant", "reflective")) {
            val shipped = ThemeParser.parseBundle(catalog("hyle-$n.cptheme").readBytes())
            assertTrue("$n: ${shipped.errors}", shipped.ok)
            assertEquals("$n: shipped sample is stale, rerun scripts/hyle_tokens_to_theme.mjs", shipped.pack,
                ThemePack.fromDtcg(tokens, catalog("mappings/hyle-$n.mapping.json").readText()).pack)
        }
    }
}
