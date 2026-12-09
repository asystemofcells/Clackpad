package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Numpad options JSON and scope: only known keys and values ever survive, in [NumpadOptions] and in [PrefSanitizer]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NumpadOptionsTest {
    private val defaults = """{"style":"classic","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"cyan"}"""

    @Test fun `nothing or garbage becomes the defaults`() {
        for (bad in listOf(null, "", "{}", "[]", "not json", "null", "\"x\"", "{", "[1,2")) assertEquals(bad, defaults, NumpadOptions.sanitize(bad))
    }

    @Test fun `known values are kept, in the canonical key order`() {
        val j = """{"glow":"amber","haptic":"thock","style":"holo","del":"arrow","period":"comma","digits":"sora"}"""
        assertEquals("""{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock","glow":"amber"}""", NumpadOptions.sanitize(j))
    }

    // ── glow colour ──
    @Test fun `glow takes a preset, accent or a custom #RRGGBB, stored upper-case, and roundtrips`() {
        for (v in listOf("cyan", "accent", "violet", "magenta", "amber", "green", "white")) {
            val j = NumpadOptions.with(null, "glow", v)
            assertEquals(v, NumpadOptions.valueOf(j, "glow")); assertTrue(NumpadOptions.isCanonical(j))
        }
        val custom = NumpadOptions.with(NumpadOptions.with(null, "style", "holo"), "glow", "#12ab9F")
        assertEquals("#12AB9F", NumpadOptions.valueOf(custom, "glow"))
        assertEquals("holo", NumpadOptions.valueOf(custom, "style"))
        assertTrue(NumpadOptions.isCanonical(custom))
        assertEquals(custom, NumpadOptions.sanitize(custom))
        assertEquals("#12AB9F", JSONObject(NumpadOptions.sanitize("""{"glow":"#12ab9f"}""")).getString("glow"))
    }

    @Test fun `glow junk is rejected, keeping the default or the previous colour`() {
        for (bad in listOf("#12345", "#1234567", "12AB9F", "#GGGGGG", " #12AB9F", "#12AB9F ", "rgb(1,2,3)", "red", "Cyan", "", "#fff", "<script>", "#12AB9F;x"))
            assertEquals(bad, "cyan", JSONObject(NumpadOptions.sanitize(JSONObject().put("glow", bad).toString())).getString("glow"))
        assertEquals("cyan", JSONObject(NumpadOptions.sanitize("""{"glow":1193046}""")).getString("glow"))
        val amber = NumpadOptions.with(null, "glow", "amber")
        for (bad in listOf("#12345", "nope", "#ZZZZZZ")) assertEquals(amber, NumpadOptions.with(amber, "glow", bad))
        // a hex colour is only a glow value, never another key's
        assertEquals("classic", NumpadOptions.valueOf(NumpadOptions.with(null, "style", "#FFFFFF"), "style"))
        assertFalse(NumpadOptions.isCanonical("""{"style":"classic","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"#abcdef"}"""))
    }

    @Test fun `glow colours resolve to opaque colours, accent follows the keyboard accent`() {
        assertEquals(0xFF37E6FF.toInt(), NumpadOptions.glowColor("cyan", null))
        assertEquals(0xFF12AB9F.toInt(), NumpadOptions.glowColor("#12AB9F", null))
        assertEquals(0xFFFF7AB6.toInt(), NumpadOptions.glowColor("accent", "#FF7AB6"))
        assertEquals(0xFF8E7BFF.toInt(), NumpadOptions.glowColor("accent", null))
        assertEquals(0xFF8E7BFF.toInt(), NumpadOptions.glowColor("accent", "not a colour"))
        for (p in NumpadOptions.GLOW_PRESETS.keys) assertTrue(p, p in NumpadOptions.SCHEMA.getValue("glow"))
        assertEquals("cyan", NumpadOptions.default("glow"))
    }

    @Test fun `every allowed value of every key survives`() {
        for ((k, vals) in NumpadOptions.SCHEMA) for (v in vals) {
            val o = JSONObject(NumpadOptions.sanitize(JSONObject().put(k, v).toString()))
            assertEquals("$k=$v", v, o.getString(k))
        }
    }

    @Test fun `unknown values, wrong types and unknown keys are dropped`() {
        val j = """{"style":"neon","digits":7,"period":null,"del":["x"],"haptic":"BUZZ","extra":"<script>","__proto__":{"a":1}}"""
        assertEquals(defaults, NumpadOptions.sanitize(j))
        val partly = NumpadOptions.sanitize("""{"style":"holo","digits":"comic sans","evil":true}""")
        val o = JSONObject(partly)
        assertEquals("holo", o.getString("style")); assertEquals("arimo", o.getString("digits"))
        assertEquals(NumpadOptions.SCHEMA.keys, o.keys().asSequence().toSet())
    }

    @Test fun `case matters and values are not trimmed`() {
        assertEquals(defaults, NumpadOptions.sanitize("""{"style":"Holo","digits":" inter"}"""))
    }

    @Test fun `an oversize string is refused before parsing`() {
        val big = """{"style":"holo","pad":"${"x".repeat(NumpadOptions.MAX_JSON)}"}"""
        assertEquals(defaults, NumpadOptions.sanitize(big))
    }

    @Test fun `sanitize is idempotent and isCanonical tells the two apart`() {
        val once = NumpadOptions.sanitize("""{"style":"holo"}""")
        assertEquals(once, NumpadOptions.sanitize(once))
        assertTrue(NumpadOptions.isCanonical(once)); assertFalse(NumpadOptions.isCanonical("""{"style":"holo"}""")); assertFalse(NumpadOptions.isCanonical(null))
    }

    @Test fun `with changes one key and refuses unknown ones`() {
        val a = NumpadOptions.with(null, "style", "holo")
        assertEquals("holo", NumpadOptions.valueOf(a, "style"))
        assertEquals(a, NumpadOptions.with(a, "style", "neon"))
        assertEquals(a, NumpadOptions.with(a, "bogus", "x"))
        assertEquals("thock", NumpadOptions.valueOf(NumpadOptions.with(a, "haptic", "thock"), "haptic"))
    }

    @Test fun `scope falls back to payment apps only`() {
        assertEquals("payment", NumpadOptions.scopeOf(null)); assertEquals("payment", NumpadOptions.scopeOf("everything"))
        for (s in NumpadOptions.SCOPES) assertEquals(s, NumpadOptions.scopeOf(s))
    }

    @Test fun `the page-facing lists match the Settings choices and the first value is the default`() {
        assertEquals(listOf("classic", "holo"), NumpadOptions.SCHEMA.getValue("style"))
        assertEquals(listOf("arimo", "inter", "dmsans", "figtree", "geist", "sora"), NumpadOptions.SCHEMA.getValue("digits"))
        assertEquals(listOf("period", "middot", "bullet", "comma"), NumpadOptions.SCHEMA.getValue("period"))
        assertEquals(listOf("outline", "solid", "arrow", "text"), NumpadOptions.SCHEMA.getValue("del"))
        assertEquals(setOf("off", "tick", "click", "thock"), NumpadOptions.SCHEMA.getValue("haptic").toSet())
        assertEquals("click", NumpadOptions.default("haptic"))
        assertEquals(listOf("cyan", "accent", "violet", "magenta", "amber", "green", "white"), NumpadOptions.SCHEMA.getValue("glow"))
    }

    // ── PrefSanitizer ──
    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("numpad_test_${System.nanoTime()}", Context.MODE_PRIVATE)

    @Test fun `PrefSanitizer repairs a hand-edited options string and an unknown scope`() {
        val p = prefs()
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","digits":"nope","x":1,"glow":"#abc"}""").putString(NumpadOptions.KEY_SCOPE, "everything").commit()
        val n = PrefSanitizer.sanitize(p)
        assertTrue(n >= 2)
        assertEquals("""{"style":"holo","digits":"arimo","period":"period","del":"outline","haptic":"click","glow":"cyan"}""", p.getString(NumpadOptions.KEY_OPTIONS, null))
        assertNull(p.getString(NumpadOptions.KEY_SCOPE, null))
    }

    @Test fun `PrefSanitizer upper-cases a hand-edited custom glow and keeps it`() {
        val p = prefs()
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","glow":"#a1b2c3"}""").commit()
        PrefSanitizer.sanitize(p)
        assertEquals("#A1B2C3", NumpadOptions.valueOf(p.getString(NumpadOptions.KEY_OPTIONS, null), "glow"))
        assertTrue(NumpadOptions.isCanonical(p.getString(NumpadOptions.KEY_OPTIONS, null)))
    }

    @Test fun `older five-key options gain the default glow and keep everything else`() {
        val old = """{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock"}"""
        assertEquals("""{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock","glow":"cyan"}""", NumpadOptions.sanitize(old))
    }

    @Test fun `PrefSanitizer drops an unknown scope on its own`() {
        val p = prefs()
        p.edit().putString(NumpadOptions.KEY_SCOPE, "everything").commit()
        PrefSanitizer.sanitize(p)
        assertNull(p.getString(NumpadOptions.KEY_SCOPE, null))
    }

    @Test fun `PrefSanitizer drops a wrong-typed options value and leaves valid ones alone`() {
        val p = prefs()
        p.edit().putInt(NumpadOptions.KEY_OPTIONS, 5).putString(NumpadOptions.KEY_SCOPE, "all").commit()
        PrefSanitizer.sanitize(p)
        assertFalse(p.contains(NumpadOptions.KEY_OPTIONS))
        assertEquals("all", p.getString(NumpadOptions.KEY_SCOPE, null))
        val good = NumpadOptions.with(null, "style", "holo")
        p.edit().putString(NumpadOptions.KEY_OPTIONS, good).commit()
        assertEquals(0, PrefSanitizer.sanitize(p))
        assertEquals(good, p.getString(NumpadOptions.KEY_OPTIONS, null))
    }
}
