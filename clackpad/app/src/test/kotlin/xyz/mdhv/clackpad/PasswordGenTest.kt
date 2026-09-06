package xyz.mdhv.clackpad

import java.security.SecureRandom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Length + character-class guarantees for [PasswordGenerator]/[UsernameGen]/
 * [PwStrength], ported from `assets/keyboard.html`'s
 * `genRandomPassword`/`genPassphrase`/`genPin`/`genAnonUsername`/
 * `genNameUsernames`/`computePwStrength` (~7805-7909).
 *
 * Deliberately NOT asserting "every enabled class appears at least once" —
 * neither the JS nor this port guarantees that (each position is sampled
 * independently from the combined pool, same as the real product) — instead
 * asserting the guarantees that ARE real: exact length, and every character
 * drawn only from the enabled classes' pools.
 */
class PasswordGenTest {

    private val generator = PasswordGenerator(SecureRandom())

    // ── genRandomPassword ────────────────────────────────────────────────

    @Test
    fun `random password has the requested length`() {
        for (len in listOf(8, 16, 32, 64)) {
            val pw = generator.generate(PwOptions(mode = PwMode.RANDOM, length = len))
            assertEquals(len, pw.length)
        }
    }

    @Test
    fun `random password with only one charset uses only that charset`() {
        val upperOnly = generator.generate(
            PwOptions(mode = PwMode.RANDOM, length = 200, upper = true, lower = false, numbers = false, symbols = false),
        )
        assertTrue(upperOnly.all { it in PasswordGenerator.UPPER_NO_AMBIG })

        val numbersOnly = generator.generate(
            PwOptions(mode = PwMode.RANDOM, length = 200, upper = false, lower = false, numbers = true, symbols = false),
        )
        assertTrue(numbersOnly.all { it in PasswordGenerator.DIGITS_NO_AMBIG })
    }

    @Test
    fun `random password excludes visually-ambiguous characters`() {
        val pw = generator.generate(PwOptions(mode = PwMode.RANDOM, length = 500))
        val ambiguous = setOf('I', 'O', 'l', '0', '1')
        assertTrue(pw.none { it in ambiguous })
    }

    @Test
    fun `all four charsets off falls back to the lowercase pool, never an empty pool`() {
        val pw = generator.generate(
            PwOptions(mode = PwMode.RANDOM, length = 50, upper = false, lower = false, numbers = false, symbols = false),
        )
        assertEquals(50, pw.length)
        assertTrue(pw.all { it in PasswordGenerator.LOWER_NO_AMBIG })
    }

    @Test
    fun `random password only ever contains characters from the enabled pools`() {
        val opts = PwOptions(mode = PwMode.RANDOM, length = 300, upper = true, lower = true, numbers = true, symbols = true)
        val pool = (PasswordGenerator.UPPER_NO_AMBIG + PasswordGenerator.LOWER_NO_AMBIG +
            PasswordGenerator.DIGITS_NO_AMBIG + PasswordGenerator.SYMBOLS).toSet()
        val pw = generator.generate(opts)
        assertTrue(pw.all { it in pool })
    }

    // ── genPin ────────────────────────────────────────────────────────────

    @Test
    fun `pin has the requested length and is digits only`() {
        for (len in listOf(4, 6, 12)) {
            val pin = generator.generate(PwOptions(mode = PwMode.PIN, pinLen = len))
            assertEquals(len, pin.length)
            assertTrue(pin.all { it.isDigit() })
        }
    }

    // ── genPassphrase ─────────────────────────────────────────────────────

    @Test
    fun `passphrase has the requested word count separated by the chosen separator`() {
        val pw = generator.generate(
            PwOptions(mode = PwMode.PASSPHRASE, words = 4, addNumber = false, addSymbolSep = false),
        )
        val parts = pw.split("-")
        assertEquals(4, parts.size)
        for (p in parts) assertTrue(p.isNotEmpty())
    }

    @Test
    fun `passphrase capitalize toggle capitalizes every word`() {
        val pw = generator.generate(
            PwOptions(mode = PwMode.PASSPHRASE, words = 5, capitalize = true, addNumber = false),
        )
        for (word in pw.split("-")) {
            assertTrue("word '$word' should start uppercase", word[0].isUpperCase())
        }
    }

    @Test
    fun `passphrase addNumber appends a 2-digit number as the last segment`() {
        val pw = generator.generate(
            PwOptions(mode = PwMode.PASSPHRASE, words = 3, addNumber = true, addSymbolSep = false),
        )
        val last = pw.split("-").last()
        assertTrue(last.toIntOrNull() != null)
        assertTrue(last.toInt() in 10..99)
    }

    @Test
    fun `every passphrase word comes from PASSPHRASE_WORDS`() {
        val words = PasswordGenerator.PASSPHRASE_WORDS.toSet()
        val pw = generator.generate(PwOptions(mode = PwMode.PASSPHRASE, words = 6, capitalize = false, addNumber = false))
        for (w in pw.split("-")) assertTrue("'$w' not in PASSPHRASE_WORDS", w in words)
    }

    @Test
    fun `PASSPHRASE_WORDS is a large non-empty, 4-8 letter, lowercase-only list`() {
        assertTrue(PasswordGenerator.PASSPHRASE_WORDS.size > 1000)
        for (w in PasswordGenerator.PASSPHRASE_WORDS) {
            assertTrue("'$w' out of 4..8 length range", w.length in 4..8)
            assertTrue("'$w' not purely lowercase a-z", w.all { it in 'a'..'z' })
        }
    }

    // ── PwStrength ────────────────────────────────────────────────────────

    @Test
    fun `strength increases with random password length`() {
        val weak = PwStrength.compute(PwOptions(mode = PwMode.RANDOM, length = 8))
        val strong = PwStrength.compute(PwOptions(mode = PwMode.RANDOM, length = 64))
        val order = listOf("Weak", "Fair", "Strong", "Very Strong")
        assertTrue(order.indexOf(strong.label) >= order.indexOf(weak.label))
    }

    @Test
    fun `pin strength is capped and never exceeds Strong`() {
        val s = PwStrength.compute(PwOptions(mode = PwMode.PIN, pinLen = 12))
        assertTrue(s.label != "Very Strong")
    }

    // ── UsernameGen ───────────────────────────────────────────────────────

    @Test
    fun `anon username is adjective plus noun plus the requested digit count`() {
        val random = SecureRandom()
        val u0 = UsernameGen.anon(random, 0)
        assertTrue(UsernameGen.ADJ.any { u0.startsWith(it) })
        assertTrue(u0.none { it.isDigit() })

        val u2 = UsernameGen.anon(random, 2)
        val trailingDigits = u2.takeLastWhile { it.isDigit() }
        assertEquals(2, trailingDigits.length)
    }

    @Test
    fun `fromSeed returns empty for a blank seed`() {
        assertTrue(UsernameGen.fromSeed("", SecureRandom()).isEmpty())
        assertTrue(UsernameGen.fromSeed("   ", SecureRandom()).isEmpty())
    }

    @Test
    fun `fromSeed with a first and last name produces expected shapes`() {
        val cands = UsernameGen.fromSeed("Jane Doe", SecureRandom())
        assertFalse(cands.isEmpty())
        assertTrue(cands.any { it.startsWith("jane.doe") })
        assertTrue(cands.any { it.startsWith("jane_doe") })
    }

    @Test
    fun `fromSeed with a single word produces first-name-only shapes`() {
        val cands = UsernameGen.fromSeed("Jane", SecureRandom())
        assertFalse(cands.isEmpty())
        for (c in cands) assertTrue(c.startsWith("jane"))
    }
}
