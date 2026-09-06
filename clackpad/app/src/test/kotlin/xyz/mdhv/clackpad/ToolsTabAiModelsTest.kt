package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * item6-b — pure JVM tests for [AiModelsJson.parse] (no Android, no
 * Robolectric: see that object's own doc for why this test can run on the
 * plain JVM — `app/build.gradle.kts`'s `testImplementation("org.json:json:
 * ...")` already puts a real `org.json` on this classpath for exactly this
 * kind of test).
 */
class ToolsTabAiModelsTest {

    @Test
    fun `blank input yields empty list, not a crash`() {
        assertTrue(AiModelsJson.parse("").isEmpty())
        assertTrue(AiModelsJson.parse("   ").isEmpty())
    }

    @Test
    fun `malformed json yields empty list, not a crash`() {
        assertTrue(AiModelsJson.parse("not json").isEmpty())
        assertTrue(AiModelsJson.parse("{\"oops\":true}").isEmpty())
        assertTrue(AiModelsJson.parse("[1,2,3]").isEmpty())
    }

    @Test
    fun `a missing state parses as locked`() {
        val out = AiModelsJson.parse("""[{"mono":"Ge","name":"Gemini Nano","tag":"On-device"}]""")
        assertEquals(1, out.size)
        assertEquals(AiModelChip("Ge", "Gemini Nano", "On-device", state = "locked", pct = 0), out[0])
    }

    @Test
    fun `a missing pct parses as zero`() {
        val out = AiModelsJson.parse("""[{"mono":"Gm","name":"Gemma","tag":"Download","state":"downloading"}]""")
        assertEquals(0, out[0].pct)
        assertEquals("downloading", out[0].state)
    }

    @Test
    fun `pct is clamped to 0 to 100`() {
        val over = AiModelsJson.parse("""[{"mono":"Gm","name":"Gemma","tag":"Download","state":"downloading","pct":250}]""")
        assertEquals(100, over[0].pct)
        val under = AiModelsJson.parse("""[{"mono":"Gm","name":"Gemma","tag":"Download","state":"downloading","pct":-5}]""")
        assertEquals(0, under[0].pct)
    }

    @Test
    fun `every special state round-trips`() {
        val json = """
            [
              {"mono":"Gm","name":"Gemma","tag":"Download","state":"downloaded_off"},
              {"mono":"Ph","name":"Phi","tag":"Download","state":"downloading","pct":43},
              {"mono":"Ai","name":"OpenAI","tag":"API key","state":"key_off"},
              {"mono":"An","name":"Anthropic","tag":"API key","state":"needs_key"}
            ]
        """.trimIndent()
        val out = AiModelsJson.parse(json)
        assertEquals(4, out.size)
        assertEquals("downloaded_off", out[0].state)
        assertEquals("downloading", out[1].state)
        assertEquals(43, out[1].pct)
        assertEquals("key_off", out[2].state)
        assertEquals("needs_key", out[3].state)
    }

    @Test
    fun `an entry missing both mono and name is dropped, not a crash`() {
        val out = AiModelsJson.parse("""[{"tag":"Download"},{"mono":"Ge","name":"Gemini Nano","tag":"On-device"}]""")
        assertEquals(1, out.size)
        assertEquals("Gemini Nano", out[0].name)
    }

    @Test
    fun `full-catalogue-shaped json round-trips in order`() {
        // Same shape HorizKeebService.buildAiModelsJson() actually produces.
        val json = """
            [
              {"mono":"Ge","name":"Gemini Nano","tag":"On-device"},
              {"mono":"Gm","name":"Gemma","tag":"Download"},
              {"mono":"Ph","name":"Phi","tag":"Download"},
              {"mono":"Ll","name":"Llama","tag":"Download"},
              {"mono":"Qw","name":"Qwen","tag":"Download"},
              {"mono":"Mi","name":"Mistral","tag":"Download"},
              {"mono":"Ai","name":"OpenAI","tag":"API key"},
              {"mono":"An","name":"Anthropic","tag":"API key"},
              {"mono":"GA","name":"Google AI","tag":"API key"},
              {"mono":"Gr","name":"Groq","tag":"API key"},
              {"mono":"OR","name":"OpenRouter","tag":"API key"}
            ]
        """.trimIndent()
        val out = AiModelsJson.parse(json)
        assertEquals(11, out.size)
        assertEquals(ToolsTabAi::class, ToolsTabAi::class) // sanity: same module/package
        assertEquals("Gemini Nano", out[0].name)
        assertEquals("OpenRouter", out[10].name)
        out.forEach { assertEquals("locked", it.state) }
    }
}
