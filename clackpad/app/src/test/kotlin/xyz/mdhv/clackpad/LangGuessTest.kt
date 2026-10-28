package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The language-spread heuristic: script first, then the English dictionary, then the second language's word list. Plain JVM. */
class LangGuessTest {
    private val english = setOf("the", "hello", "work", "was", "in")
    private val german = setOf("und", "nicht", "ich", "was", "in")      // "was" and "in" are in both lists: English wins
    private fun guess(w: String, lang2: String = "de") = LangGuess.of(w, { it in english }, lang2) { it in german }

    @Test fun `an english dictionary word is english`() = assertEquals("en", guess("hello"))

    @Test fun `a word in both lists is english, the language it most likely is`() = assertEquals("en", guess("was"))

    @Test fun `a second language word is that language when the user picked one`() {
        assertEquals("de", guess("nicht"))
        assertEquals("?", guess("nicht", lang2 = "off"))
    }

    @Test fun `a word no list knows is not recognised, never guessed`() = assertEquals(LangGuess.UNKNOWN, guess("zxqv"))

    @Test fun `script decides before any dictionary`() {
        assertEquals("script:Deva", guess("नमस्ते"))
        assertEquals("script:Cyrl", guess("привет"))
        assertEquals("script:Hani", guess("你好"))
        assertEquals("script:Kana", guess("ありがとう"))
        assertEquals("script:Hang", guess("안녕"))
        assertEquals("script:Arab", guess("مرحبا"))
        assertEquals("script:Grek", guess("γειά"))
        assertEquals("script:Hebr", guess("שלום"))
        assertEquals("script:Thai", guess("สวัสดี"))
    }

    @Test fun `a latin word with accents is still latin, not a script`() {
        assertNull(LangGuess.script("café"))
        assertNull(LangGuess.script("don't"))
        assertNull(LangGuess.script("123"))
    }

    @Test fun `a mixed word takes the first non-latin script`() = assertEquals("script:Cyrl", LangGuess.of("abcдеж", { true }, "off") { false })

    @Test fun `labels are plain language and honest about what a script is`() {
        assertEquals("English", LangGuess.label("en"))
        assertEquals("Hindi (romanised)", LangGuess.label("hi"))
        assertEquals("Deutsch", LangGuess.label("de"))
        assertEquals("Devanagari script", LangGuess.label("script:Deva"))
        assertTrue(LangGuess.label("?").startsWith("Not recognised"))
        assertEquals("zz", LangGuess.label("zz"))
    }
}
