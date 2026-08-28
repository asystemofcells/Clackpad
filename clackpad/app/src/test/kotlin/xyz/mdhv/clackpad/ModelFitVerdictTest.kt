package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model-catalogue coverflow (task #18) — plain JUnit4 tests for
 * [ModelFitVerdict]'s pure math. No Android runtime, no Robolectric, no
 * device/emulator: every function under test takes plain `Long`/`Double`
 * bytes and returns a plain enum/string, by design (see the class kdoc's
 * "THRESHOLD PROVENANCE").
 *
 * Run with: `./gradlew testDebugUnitTest` (or plain `./gradlew test`).
 */
class ModelFitVerdictTest {

    private val oneGb = 1_000_000_000L
    private val margin = ModelFitVerdict.STORAGE_SAFETY_MARGIN_BYTES // 500 MB

    // ── estimateMinRamBytes ─────────────────────────────────────────────

    @Test
    fun `estimateMinRamBytes applies the documented multiplier and overhead`() {
        // ceil(1e9 * 1.2) + 512MB = 1,200,000,000 + 536,870,912
        val expected = 1_200_000_000L + ModelFitVerdict.RAM_OVERHEAD_BYTES
        assertEquals(expected, ModelFitVerdict.estimateMinRamBytes(oneGb))
    }

    @Test
    fun `estimateMinRamBytes of zero is exactly the flat overhead`() {
        assertEquals(ModelFitVerdict.RAM_OVERHEAD_BYTES, ModelFitVerdict.estimateMinRamBytes(0L))
    }

    // ── fitsStorage ─────────────────────────────────────────────────────

    @Test
    fun `fitsStorage is true at exactly the safety margin`() {
        assertTrue(ModelFitVerdict.fitsStorage(oneGb, oneGb + margin))
    }

    @Test
    fun `fitsStorage is false one byte under the safety margin`() {
        assertFalse(ModelFitVerdict.fitsStorage(oneGb, oneGb + margin - 1))
    }

    @Test
    fun `fitsStorage is false when the model itself does not fit at all`() {
        assertFalse(ModelFitVerdict.fitsStorage(oneGb, oneGb / 2))
    }

    // ── verdict: storage is an absolute gate ───────────────────────────

    @Test
    fun `verdict is WONT_FIT on storage alone even with unlimited RAM`() {
        val v = ModelFitVerdict.verdict(
            sizeBytes = oneGb,
            totalRamBytes = Long.MAX_VALUE,
            availableStorageBytes = oneGb / 2
        )
        assertEquals(ModelFitVerdict.Verdict.WONT_FIT, v)
    }

    // ── verdict: RAM tri-state (storage always generous here) ─────────

    @Test
    fun `verdict is WONT_FIT one byte under the minimum RAM estimate`() {
        val minRam = ModelFitVerdict.estimateMinRamBytes(oneGb)
        val v = ModelFitVerdict.verdict(oneGb, minRam - 1, availableStorageBytes = oneGb * 10)
        assertEquals(ModelFitVerdict.Verdict.WONT_FIT, v)
    }

    @Test
    fun `verdict is TIGHT at exactly the minimum RAM estimate`() {
        val minRam = ModelFitVerdict.estimateMinRamBytes(oneGb)
        val v = ModelFitVerdict.verdict(oneGb, minRam, availableStorageBytes = oneGb * 10)
        assertEquals(ModelFitVerdict.Verdict.TIGHT, v)
    }

    @Test
    fun `verdict is TIGHT one byte under the comfortable factor`() {
        val minRam = ModelFitVerdict.estimateMinRamBytes(oneGb)
        val comfortableAt = Math.ceil(minRam * ModelFitVerdict.RAM_COMFORTABLE_FACTOR).toLong()
        val v = ModelFitVerdict.verdict(oneGb, comfortableAt - 1, availableStorageBytes = oneGb * 10)
        assertEquals(ModelFitVerdict.Verdict.TIGHT, v)
    }

    @Test
    fun `verdict is FITS_COMFORTABLY at exactly the comfortable factor`() {
        val minRam = ModelFitVerdict.estimateMinRamBytes(oneGb)
        val comfortableAt = Math.ceil(minRam * ModelFitVerdict.RAM_COMFORTABLE_FACTOR).toLong()
        val v = ModelFitVerdict.verdict(oneGb, comfortableAt, availableStorageBytes = oneGb * 10)
        assertEquals(ModelFitVerdict.Verdict.FITS_COMFORTABLY, v)
    }

    @Test
    fun `verdict is FITS_COMFORTABLY for a small model on a generous device`() {
        // Qwen2.5-1.5B-instruct-q4 real catalogue size, a mid-range 8GB phone.
        val v = ModelFitVerdict.verdict(
            sizeBytes = 1_100_000_000L,
            totalRamBytes = 8L * 1024 * 1024 * 1024,
            availableStorageBytes = 64L * 1024 * 1024 * 1024
        )
        assertEquals(ModelFitVerdict.Verdict.FITS_COMFORTABLY, v)
    }

    @Test
    fun `verdict is WONT_FIT for a 14B model on a 4GB phone`() {
        // Qwen3-14B / Phi-4 real catalogue size, an entry-level 4GB phone.
        val v = ModelFitVerdict.verdict(
            sizeBytes = 9_000_000_000L,
            totalRamBytes = 4L * 1024 * 1024 * 1024,
            availableStorageBytes = 64L * 1024 * 1024 * 1024
        )
        assertEquals(ModelFitVerdict.Verdict.WONT_FIT, v)
    }

    // ── label / humanBytes ──────────────────────────────────────────────

    @Test
    fun `label covers all three verdicts with distinct honest text`() {
        val labels = ModelFitVerdict.Verdict.values().map { ModelFitVerdict.label(it) }
        assertEquals(3, labels.toSet().size)
        assertEquals("Won't fit", ModelFitVerdict.label(ModelFitVerdict.Verdict.WONT_FIT))
    }

    @Test
    fun `humanBytes formats gigabyte-scale sizes as X point Y GB`() {
        assertEquals("1.0 GB", ModelFitVerdict.humanBytes(1_100_000_000L))
    }

    @Test
    fun `humanBytes formats small sizes in bytes`() {
        assertEquals("500 B", ModelFitVerdict.humanBytes(500L))
    }
}
