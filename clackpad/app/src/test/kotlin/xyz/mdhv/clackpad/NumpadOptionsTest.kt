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
    private val defaults = """{"style":"classic","digits":"arimo","period":"period","del":"outline","haptic":"click"}"""

    @Test fun `nothing or garbage becomes the defaults`() {
        for (bad in listOf(null, "", "{}", "[]", "not json", "null", "\"x\"", "{", "[1,2")) assertEquals(bad, defaults, NumpadOptions.sanitize(bad))
    }

    @Test fun `known values are kept, in the canonical key order`() {
        val j = """{"haptic":"thock","style":"holo","del":"arrow","period":"comma","digits":"sora"}"""
        assertEquals("""{"style":"holo","digits":"sora","period":"comma","del":"arrow","haptic":"thock"}""", NumpadOptions.sanitize(j))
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
    }

    // ── PrefSanitizer ──
    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("numpad_test_${System.nanoTime()}", Context.MODE_PRIVATE)

    @Test fun `PrefSanitizer repairs a hand-edited options string and an unknown scope`() {
        val p = prefs()
        p.edit().putString(NumpadOptions.KEY_OPTIONS, """{"style":"holo","digits":"nope","x":1}""").putString(NumpadOptions.KEY_SCOPE, "everything").commit()
        val n = PrefSanitizer.sanitize(p)
        assertTrue(n >= 2)
        assertEquals("""{"style":"holo","digits":"arimo","period":"period","del":"outline","haptic":"click"}""", p.getString(NumpadOptions.KEY_OPTIONS, null))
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
