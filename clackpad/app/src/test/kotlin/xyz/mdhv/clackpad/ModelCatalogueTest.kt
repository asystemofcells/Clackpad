package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model-catalogue coverflow (task #18, extended for the GGUF runtime port) —
 * [ModelCatalogue.formatOf] is the one piece of `ModelCatalogue.kt` that's
 * pure string logic (no JSON, no Android `Context`), so it's the one piece
 * unit-tested on the plain JVM. `parseTiles`/`loadTiles` need `org.json`,
 * which is stub-only on this project's plain-JVM test classpath (see
 * `ModelCatalogue.kt`'s kdoc) — those are exercised by the app actually
 * running instead (§ MANUAL_TEST_CHECKLIST).
 */
class ModelCatalogueTest {

    @Test
    fun `dot-task hfFile is TASK format`() {
        assertEquals(ModelCatalogue.Format.TASK, ModelCatalogue.formatOf("gemma2-2b-it-cpu-int8.task", null))
    }

    @Test
    fun `dot-task match is case-insensitive`() {
        assertEquals(ModelCatalogue.Format.TASK, ModelCatalogue.formatOf("Model.TASK", null))
    }

    @Test
    fun `dot-gguf hfFile is GGUF format`() {
        // Every GGUF entry in today's bundled catalogue is exactly this shape,
        // and — unlike before the llama.cpp port — GGUF is now a real,
        // runtime-supported format, not the "everything is unusable" case.
        assertEquals(ModelCatalogue.Format.GGUF, ModelCatalogue.formatOf("qwen2.5-1.5b-instruct-q4_k_m.gguf", null))
    }

    @Test
    fun `unrecognized extension is UNKNOWN format`() {
        assertEquals(ModelCatalogue.Format.UNKNOWN, ModelCatalogue.formatOf("readme.md", null))
    }

    @Test
    fun `falls back to downloadUrl when hfFile is absent`() {
        assertEquals(ModelCatalogue.Format.TASK, ModelCatalogue.formatOf(null, "https://example.com/models/gemma.task"))
        assertEquals(ModelCatalogue.Format.GGUF, ModelCatalogue.formatOf(null, "https://example.com/models/llama.gguf"))
    }

    @Test
    fun `ignores a query string or fragment after the extension`() {
        assertEquals(ModelCatalogue.Format.TASK, ModelCatalogue.formatOf(null, "https://example.com/gemma.task?download=true"))
        assertEquals(ModelCatalogue.Format.GGUF, ModelCatalogue.formatOf(null, "https://example.com/llama.gguf#section"))
    }

    @Test
    fun `both null is UNKNOWN format`() {
        assertEquals(ModelCatalogue.Format.UNKNOWN, ModelCatalogue.formatOf(null, null))
    }

    @Test
    fun `hfFile takes priority over downloadUrl when both present`() {
        // hfFile says .task, downloadUrl (e.g. a redirector) doesn't carry the
        // real extension — trust the more specific field.
        assertEquals(ModelCatalogue.Format.TASK, ModelCatalogue.formatOf("model.task", "https://example.com/dl?id=123"))
    }

    @Test
    fun `runtimeSupported mirrors format being known`() {
        assertTrue(makeEntry(format = "x.gguf").runtimeSupported)
        assertTrue(makeEntry(format = "x.task").runtimeSupported)
        assertFalse(makeEntry(format = "x.bin").runtimeSupported)
    }

    private fun makeEntry(format: String): ModelCatalogue.Entry = ModelCatalogue.Entry(
        id = "test", name = "Test", kind = "LLM_GGUF", params = null, quant = null,
        sizeBytes = 1_000_000L, downloadUrl = "https://example.com/$format",
        hfRepo = null, hfFile = null, policySafe = true, license = null, note = ""
    )
}
