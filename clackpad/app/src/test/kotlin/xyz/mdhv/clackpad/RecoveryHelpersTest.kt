package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.RecoveryHelpers.RecoveryItem
import xyz.mdhv.clackpad.RecoveryHelpers.parseRecoveryPayload
import xyz.mdhv.clackpad.RecoveryHelpers.recoveryCardState
import xyz.mdhv.clackpad.RecoveryHelpers.recoveryEmptyText
import xyz.mdhv.clackpad.RecoveryHelpers.recoveryEnabled

/**
 * Parity tests for [RecoveryHelpers] against the JavaScript it was ported
 * from.
 *
 * Every case below mirrors `tests/recovery-ui.test.js` — the `P8.1 recovery
 * UI helpers` block `scripts/extract_logic.mjs` carves out of
 * `keyboard.html` — case for case, in its order, with its names kept as
 * close as Kotlin naming allows. The masking rule is the reason that file
 * (and this one) exists: it is the one place in the feature where a
 * regression puts recovered plaintext on screen, or worse, into a screen
 * reader, without the user having asked for it.
 *
 * Two of the JS file's defensive cases have no Kotlin equivalent and are
 * deliberately not reproduced here — see the per-test notes below for why:
 * a `sensitive` field on the input object (Kotlin's [RecoveryItem] simply has
 * no such field to pass) and a `revealedIds` value that is some non-Set
 * object lacking `.has` (Kotlin's `Set<String>?` parameter rules that shape
 * out at compile time). Both are JS runtime-safety nets around its lack of
 * static typing, not behaviour this port needs to recreate.
 */
class RecoveryHelpersTest {

    private val secret = "my throwaway draft about something private"
    private fun item(id: String = "r1-0", text: String = secret): RecoveryItem =
        RecoveryItem(id = id, text = text, at = 1L, kind = "delete")

    /* ── masking ─────────────────────────────────────────────────────── */

    @Test
    fun `every entry is masked by default - there is no unmasked case`() {
        // JS parametrizes this over {}, {sensitive:false}, {sensitive:true} to
        // prove a `sensitive` field is never consulted. RecoveryItem has no
        // such field at all (the type system already enforces the invariant),
        // so a single case stands in for all three.
        val st = recoveryCardState(item(), emptySet())
        assertTrue(st.masked)
        assertEquals("••••••••••", st.body)
    }

    @Test
    fun `a masked card leaks no character of the text - body OR aria-label`() {
        // The aria-label half is the important one: a masked card that reads
        // its contents aloud defeats masking for exactly the user who most
        // depends on it.
        val st = recoveryCardState(item(), emptySet())
        assertTrue(st.masked)
        assertFalse(st.body.contains(secret))
        assertFalse(st.label.contains(secret))
        // Not just the whole string — no meaningful fragment either.
        for (word in secret.split(" ")) {
            assertFalse("label leaked \"$word\"", st.label.contains(word))
        }
        assertEquals("hidden recovered text, tap to reveal", st.label)
    }

    @Test
    fun `revealing is per-id, and only the revealed id unmasks`() {
        val revealed = setOf("r1-0")
        val shown = recoveryCardState(item(), revealed)
        assertFalse(shown.masked)
        assertEquals(secret, shown.body)
        assertTrue(shown.label.startsWith("restore text: "))
        // A different entry in the same panel session stays masked.
        val other = recoveryCardState(item(id = "r2-0"), revealed)
        assertTrue(other.masked)
        assertEquals("••••••••••", other.body)
    }

    @Test
    fun `a revealed card truncates its aria-label to 60 chars of text`() {
        val long = "x".repeat(500)
        val st = recoveryCardState(item(text = long), setOf("r1-0"))
        assertEquals("restore text: " + "x".repeat(60), st.label)
    }

    @Test
    fun `footer wording tells the user which gesture is live`() {
        assertTrue(recoveryCardState(item(), emptySet()).foot.contains("tap to reveal"))
        // Swipe-up restores even while masked — that is deliberate (restoring
        // a draft you never displayed is the point of masking), so the masked
        // footer must still advertise it.
        assertTrue(recoveryCardState(item(), emptySet()).foot.contains("swipe up restores"))
        assertTrue(recoveryCardState(item(), setOf("r1-0")).foot.contains("up restores · down deletes"))
    }

    @Test
    fun `an empty reveal set behaves as nothing revealed, not as a crash`() {
        // JS also tries `undefined`, `null` and a bare `{}` lacking `.has` —
        // all handled by the same `revealedIds && revealedIds.has && …` guard.
        // Kotlin's `Set<String>?` only admits the null/empty shapes; a `{}`
        // with no `.has` method cannot be expressed and needs no case here.
        for (bad in listOf<Set<String>?>(emptySet(), null)) {
            assertTrue(recoveryCardState(item(), bad).masked)
        }
    }

    /* ── payload parsing ─────────────────────────────────────────────── */

    @Test
    fun `a well-formed payload round-trips`() {
        val raw = """[
            {"id":"a","text":"one","at":1,"kind":"delete"},
            {"id":"b","text":"two","at":2,"kind":"leave"}
        ]"""
        val out = parseRecoveryPayload(raw)
        assertEquals(2, out.size)
        assertEquals(listOf("a", "b"), out.map { it.id })
    }

    @Test
    fun `a malformed payload degrades to empty, never throws`() {
        // The panel build must survive anything the bridge hands back —
        // including the "[]" that recoveryHistory() returns while a password
        // field is focused.
        val bad = listOf("", "[]", "not json", "{\"nope\":1}", "null", "\"a string\"", "[1,2,3]", null)
        for (raw in bad) {
            assertEquals("failed on ${raw.orEmpty()}", emptyList<RecoveryItem>(), parseRecoveryPayload(raw))
        }
    }

    @Test
    fun `entries missing an id or text are dropped, not rendered blank`() {
        // An entry with no id could never be revealed, deleted or restored
        // (all three key off it), and an entry with no text is a card
        // showing nothing.
        val raw = """[
            {"id":"ok","text":"keep me","at":1,"kind":"delete"},
            {"text":"no id","at":1},
            {"id":"no-text","at":1},
            {"id":"empty-text","text":"","at":1},
            null,
            "string entry"
        ]"""
        val out = parseRecoveryPayload(raw)
        assertEquals(1, out.size)
        assertEquals("ok", out[0].id)
    }

    /* ── on/off state ─────────────────────────────────────────────────── */

    @Test
    fun `only the two known windows read as ON - everything else is OFF`() {
        // Mirrors Kotlin's refreshRecoveryTtl(), which deliberately INVERTS
        // clipExpiryMillis()'s fail-to-a-default convention: for a store this
        // sensitive, an unrecognized value must fail to disabled.
        assertTrue(recoveryEnabled("60s"))
        assertTrue(recoveryEnabled("5m"))
        val off = listOf("off", "", null, "24h", "7d", "on", "true", "1h")
        for (win in off) {
            assertFalse("\"$win\" must read as off", recoveryEnabled(win))
        }
    }

    @Test
    fun `the empty-state names the window the user actually chose`() {
        assertTrue(recoveryEmptyText("60s").contains("60 seconds"))
        assertTrue(recoveryEmptyText("5m").contains("5 minutes"))
    }
}
