package com.clackpad.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model-catalogue coverflow (task #18) — [ModelCatalogue.isTaskCompatible]
 * is the one piece of `ModelCatalogue.kt` that's pure string logic (no JSON,
 * no Android `Context`), so it's the one piece unit-tested on the plain JVM.
 * `parseTiles`/`loadTiles` need `org.json`, which is stub-only on this
 * project's plain-JVM test classpath (see `ModelCatalogue.kt`'s kdoc) — those
 * are exercised by the app actually running instead (§ MANUAL_TEST_CHECKLIST).
 */
class ModelCatalogueTest {

    @Test
    fun `dot-task hfFile is compatible`() {
        assertTrue(ModelCatalogue.isTaskCompatible("gemma2-2b-it-cpu-int8.task", null))
    }

    @Test
    fun `dot-task match is case-insensitive`() {
        assertTrue(ModelCatalogue.isTaskCompatible("Model.TASK", null))
    }

    @Test
    fun `dot-gguf hfFile is not compatible`() {
        // Every real entry in today's bundled catalogue is exactly this shape.
        assertFalse(ModelCatalogue.isTaskCompatible("qwen2.5-1.5b-instruct-q4_k_m.gguf", null))
    }

    @Test
    fun `falls back to downloadUrl when hfFile is absent`() {
        assertTrue(ModelCatalogue.isTaskCompatible(null, "https://example.com/models/gemma.task"))
        assertFalse(ModelCatalogue.isTaskCompatible(null, "https://example.com/models/llama.gguf"))
    }

    @Test
    fun `ignores a query string or fragment after the extension`() {
        assertTrue(ModelCatalogue.isTaskCompatible(null, "https://example.com/gemma.task?download=true"))
        assertTrue(ModelCatalogue.isTaskCompatible(null, "https://example.com/gemma.task#section"))
    }

    @Test
    fun `both null is not compatible`() {
        assertFalse(ModelCatalogue.isTaskCompatible(null, null))
    }

    @Test
    fun `hfFile takes priority over downloadUrl when both present`() {
        // hfFile says .task, downloadUrl (e.g. a redirector) doesn't carry the
        // real extension — trust the more specific field.
        assertTrue(ModelCatalogue.isTaskCompatible("model.task", "https://example.com/dl?id=123"))
    }
}
