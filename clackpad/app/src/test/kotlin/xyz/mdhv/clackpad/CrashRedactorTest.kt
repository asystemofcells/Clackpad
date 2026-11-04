package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What may not appear in a crash report: keys, folder addresses, paths, quoted free text. Pure; no Android. */
class CrashRedactorTest {
    private fun r(s: String, secrets: List<String> = emptyList()) = CrashRedactor.redact(s, secrets)

    @Test fun `an exact secret is removed wherever it appears, in any shape`() {
        val out = r("boom with weird-KEY_value.123 inside and again weird-KEY_value.123", listOf("weird-KEY_value.123"))
        assertFalse(out.contains("weird-KEY"))
        assertEquals(2, Regex(Regex.escape(CrashRedactor.MASK)).findAll(out).count())
    }

    @Test fun `exact secrets are removed from stack frames too`() {
        val out = r("\tat com.x.Y.z(Y.kt:1) // sk-live-123456789012", listOf("sk-live-123456789012"))
        assertFalse(out.contains("sk-live"))
    }

    @Test fun `key shaped tokens are masked without being told about them`() {
        for (t in listOf(
            "sk-proj-abcdefghijklmnop1234", "AIzaSyA-abcdefghijklmnopqrstuvwxyz1", "Bearer abc.def.ghi-jkl",
            "api_key=hunter2hunter2", "token: abc123", "Authorization: Basic Zm9vOmJhcg==",
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dBjftJeZ4CVP",
            "0123456789abcdef0123456789abcdef0123456789abcdef",
        )) {
            val out = r("java.io.IOException: request failed ($t)")
            assertTrue("$t leaked: $out", out.contains(CrashRedactor.MASK))
            assertFalse("$t leaked: $out", out.contains(t.substringAfterLast(' ').substringAfter('=').takeIf { it.length > 8 } ?: "\u0000"))
        }
    }

    @Test fun `a url keeps its host and loses its query`() {
        val out = r("java.io.IOException: https://api.tenor.com/v2/search?q=cat&key=ABCDEFG failed")
        assertTrue(out.contains("https://api.tenor.com/v2/search?"))
        assertFalse(out.contains("ABCDEFG")); assertFalse(out.contains("q=cat"))
    }

    @Test fun `a vault folder address and a file address are masked`() {
        val out = r("SecurityException: Permission Denial: content://com.android.externalstorage.documents/tree/primary%3AVault%2FPrivate and file:///sdcard/Notes/secret.md")
        assertFalse(out.contains("Vault")); assertFalse(out.contains("secret.md"))
        assertTrue(out.contains("content://$MASK_"))
    }

    @Test fun `app private paths and shared storage paths lose everything after the directory`() {
        val out = r("java.io.FileNotFoundException: /data/user/0/xyz.mdhv.clackpad/files/notes/My bank pin.md: open failed: ENOENT")
        assertFalse(out.contains("bank pin")); assertTrue(out.contains("/data/user/0/xyz.mdhv.clackpad/files/"))
        val sd = r("java.io.IOException: /storage/emulated/0/Documents/Journal/2026.md")
        assertFalse(sd.contains("Journal"))
    }

    @Test fun `quoted free text, input strings, JSON fragments and Value-of-type are masked`() {
        assertFalse(r("""java.lang.IllegalArgumentException: no such word "correct horse battery"""").contains("horse"))
        assertFalse(r("java.lang.NumberFormatException: For input string: \"my private text\"").contains("private"))
        assertFalse(r("org.json.JSONException: Value my typed sentence of type java.lang.String cannot be converted to JSONObject").contains("typed"))
        assertFalse(r("org.json.JSONException: Unterminated object at character 15 of {\"note\":\"dear diary").contains("diary"))
    }

    @Test fun `an exception message line is length capped but a frame line is not`() {
        val long = "x".repeat(500)
        assertTrue(r("java.lang.IllegalStateException: $long").length <= CrashRedactor.MAX_LINE + 1)
        val frame = "\tat a.b.C.d(C.kt:1)" + "y".repeat(300)
        assertEquals(frame, r(frame))
    }

    @Test fun `ordinary diagnostic text survives`() {
        val s = "java.lang.IllegalStateException: index 5 out of range for length 3\n\tat xyz.mdhv.clackpad.HorizKeebService.onKey(HorizKeebService.kt:123)\nCaused by: java.lang.NullPointerException"
        assertEquals(s, r(s))
    }

    @Test fun `the word token on its own does not eat the next word`() {
        assertEquals("java.lang.IllegalStateException: Unexpected token here", r("java.lang.IllegalStateException: Unexpected token here"))
    }

    private companion object { const val MASK_ = "[redacted]" }
}
