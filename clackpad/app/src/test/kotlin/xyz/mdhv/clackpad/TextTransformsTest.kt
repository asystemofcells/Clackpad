package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Test vectors derived directly from `assets/keyboard.html`'s
 * `xformWords`/`xformCamel`/`xformPascal`/`xformSnake`/`xformKebab`/
 * `xformTitle`/`TRANSFORMS` (~12393-12417) — each case is hand-traced
 * against those exact JS expressions, not just "whatever Kotlin produces".
 */
class TextTransformsTest {

    // ── words() / camel / pascal / snake / kebab / title ────────────────

    @Test
    fun `words splits camelCase, whitespace, underscore and hyphen`() {
        assertEquals(listOf("get", "User", "Name"), TextTransforms.words("getUserName"))
        assertEquals(listOf("hello", "world"), TextTransforms.words("hello_world"))
        assertEquals(listOf("hello", "world"), TextTransforms.words("hello-world"))
        assertEquals(listOf("hello", "world"), TextTransforms.words("  hello   world  "))
    }

    @Test
    fun `camel matches xformCamel`() {
        assertEquals("getUserName", TextTransforms.camel("get_user_name"))
        assertEquals("helloWorld", TextTransforms.camel("Hello World"))
        assertEquals("hello", TextTransforms.camel("Hello"))
    }

    @Test
    fun `pascal matches xformPascal`() {
        assertEquals("GetUserName", TextTransforms.pascal("get_user_name"))
        assertEquals("HelloWorld", TextTransforms.pascal("hello world"))
    }

    @Test
    fun `snake matches xformSnake`() {
        assertEquals("get_user_name", TextTransforms.snake("getUserName"))
        assertEquals("hello_world", TextTransforms.snake("Hello World"))
    }

    @Test
    fun `kebab matches xformKebab`() {
        assertEquals("get-user-name", TextTransforms.kebab("getUserName"))
    }

    @Test
    fun `title matches xformTitle regex behaviour`() {
        // t.replace(/\w\S*/g,w=>w[0].toUpperCase()+w.slice(1).toLowerCase())
        assertEquals("Hello World", TextTransforms.title("hello world"))
        assertEquals("Hello World", TextTransforms.title("HELLO WORLD"))
        // \w\S* matches the WHOLE "don't" as one token (apostrophe is \S),
        // so only its first letter is capitalized, matching xformTitle exactly.
        assertEquals("Don't Stop", TextTransforms.title("don't stop"))
    }

    // ── TRANSFORMS map entries (case group) ──────────────────────────────

    @Test
    fun `upper and lower`() {
        assertEquals("HELLO", TextTransforms.apply("upper", "hello"))
        assertEquals("hello", TextTransforms.apply("lower", "HELLO"))
    }

    @Test
    fun `constant is upper-cased snake_case`() {
        assertEquals("GET_USER_NAME", TextTransforms.apply("constant", "getUserName"))
    }

    // ── Lines group ───────────────────────────────────────────────────────

    @Test
    fun `trim collapses trailing-3-newlines and strips h-tab edges per line`() {
        assertEquals("a\nb", TextTransforms.trim("  a  \n  b  "))
        assertEquals("a\n\nb", TextTransforms.trim("a\n\n\n\nb"))
    }

    @Test
    fun `sortLines sorts by default string order`() {
        assertEquals("apple\nbanana\ncherry", TextTransforms.sortLines("cherry\napple\nbanana"))
    }

    @Test
    fun `dedupeLines keeps first occurrence order`() {
        assertEquals("a\nb\nc", TextTransforms.dedupeLines("a\nb\na\nc\nb"))
    }

    @Test
    fun `joinLines trims each line and drops blanks`() {
        assertEquals("a b c", TextTransforms.joinLines("  a  \n\n  b  \n  c  "))
    }

    // ── Encode / Decode group ─────────────────────────────────────────────

    @Test
    fun `uriEncodeComponent matches encodeURIComponent's unreserved set`() {
        assertEquals("hello%20world", TextTransforms.uriEncodeComponent("hello world"))
        assertEquals("a-_.!~*'()", TextTransforms.uriEncodeComponent("a-_.!~*'()"))
        assertEquals("%3D%26%2B", TextTransforms.uriEncodeComponent("=&+"))
        // multi-byte UTF-8: '€' -> E2 82 AC
        assertEquals("%E2%82%AC", TextTransforms.uriEncodeComponent("€"))
    }

    @Test
    fun `uriDecodeComponent round-trips uriEncodeComponent and leaves a literal plus alone`() {
        val original = "hello world & more=1+1"
        assertEquals(original, TextTransforms.uriDecodeComponent(TextTransforms.uriEncodeComponent(original)))
        assertEquals("1+1", TextTransforms.uriDecodeComponent("1+1")) // NOT space-decoded, unlike form encoding
    }

    @Test
    fun `urldec falls back to the original text on a malformed escape`() {
        // doTransform's try/catch: apply() must never throw, always fall back.
        assertEquals("100%", TextTransforms.apply("urldec", "100%"))
        assertEquals("bad%zz", TextTransforms.apply("urldec", "bad%zz"))
    }

    @Test
    fun `base64 round-trips UTF-8 text, including non-ASCII`() {
        val original = "Hello, 世界! 🎉"
        val encoded = TextTransforms.apply("b64enc", original)
        assertEquals(original, TextTransforms.apply("b64dec", encoded!!))
    }

    @Test
    fun `b64dec falls back to the original text on invalid base64`() {
        assertEquals("not-base64!!", TextTransforms.apply("b64dec", "not-base64!!"))
    }

    @Test
    fun `jsonfmt pretty-prints with 2-space indent`() {
        // org.json's JSONObject does not preserve insertion order the way
        // JS's JSON.parse/JSON.stringify do (see TextTransforms.jsonPrettyPrint's
        // own doc) — this library version iterates keys alphabetically.
        val out = TextTransforms.apply("jsonfmt", """{"b":2,"a":1}""")
        assertEquals("{\n  \"a\": 1,\n  \"b\": 2\n}", out)
    }

    @Test
    fun `jsonfmt pretty-prints a top-level array too`() {
        val out = TextTransforms.apply("jsonfmt", """[1,2,3]""")
        assertEquals("[\n  1,\n  2,\n  3\n]", out)
    }

    @Test
    fun `jsonfmt falls back to the original text on invalid or non-object-array JSON`() {
        assertEquals("not json", TextTransforms.apply("jsonfmt", "not json"))
        assertEquals("{", TextTransforms.apply("jsonfmt", "{"))
        assertEquals("[1,2", TextTransforms.apply("jsonfmt", "[1,2"))
    }

    // ── table shape ───────────────────────────────────────────────────────

    @Test
    fun `TRANSFORM_GROUPS references only keys present in TRANSFORMS`() {
        for ((_, keys) in TextTransforms.GROUPS) {
            for (k in keys) assertTrue("unknown transform key '$k'", TextTransforms.TRANSFORMS.containsKey(k))
        }
    }

    @Test
    fun `GROUPS has the same 3 categories in the same order as TRANSFORM_GROUPS`() {
        assertEquals(listOf("Case", "Lines", "Encode / Decode"), TextTransforms.GROUPS.map { it.first })
        assertEquals(17, TextTransforms.TRANSFORMS.size)
    }

    @Test
    fun `apply returns null for an unknown key, mirroring doTransform's early return`() {
        assertNull(TextTransforms.apply("no-such-transform", "x"))
    }
}
