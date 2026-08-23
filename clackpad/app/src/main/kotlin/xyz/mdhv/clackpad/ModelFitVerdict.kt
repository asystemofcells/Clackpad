package xyz.mdhv.clackpad

/**
 * Model-catalogue coverflow (task #18) — pure, JVM-testable fit-verdict math.
 *
 * Deliberately has ZERO Android imports: every function here takes plain
 * `Long`/`Double` inputs (bytes, bytes, bytes) and returns a plain enum/
 * string, so `app/src/test/kotlin/.../ModelFitVerdictTest.kt` can exercise
 * the actual shipped thresholds on the JVM with no emulator/device and no
 * Robolectric. The Android-side callers (`SettingsActivity.kt`) are the only
 * place that touches `ActivityManager.getMemoryInfo`/`StatFs` — see
 * `docs/ARCHITECTURE_NOTES.md`'s "Model catalogue" section for where those
 * real device numbers get plugged in, and for the honesty case behind every
 * constant below.
 *
 * THRESHOLD PROVENANCE (read before changing a number):
 *  - [STORAGE_SAFETY_MARGIN_BYTES] is BORROWED VERBATIM from Nooz's own
 *    `StorageBudget.canDownload` default (`core/inference/.../ModelManager.kt`
 *    — `availableBytes - sizeBytes >= safetyMarginBytes`, `500L*1024*1024`
 *    default). Nooz's ai-catalogue consumer prior art has a real, shipped
 *    storage check to borrow from.
 *  - [RAM_OVERHEAD_BYTES] / [RAM_WEIGHT_MULTIPLIER] / [RAM_COMFORTABLE_FACTOR]
 *    are NOT borrowed from anywhere — Nooz's own recon was explicit that
 *    "no RAM check exists anywhere in the codebase" (grepped
 *    `LocalLlamaProvider.kt` too, nothing). There is no `ram` field in
 *    Nooz's `models.json` schema either. These three numbers are Clackpad's
 *    own conservative estimate, stated here so nobody mistakes them for a
 *    sourced fact: a Q4-quantized GGUF's weights load into RAM at roughly
 *    1:1 with their on-disk size; llama.cpp-style inference then needs
 *    headroom on top for the KV cache, activation buffers, and the model
 *    loader itself, which in community reports for 4-bit quants commonly
 *    runs 15-30% over the raw file size — [RAM_WEIGHT_MULTIPLIER] picks the
 *    middle of that range (1.2x) rather than the optimistic end, and
 *    [RAM_OVERHEAD_BYTES] (512 MB) is a flat allowance for the OS + this
 *    app's own baseline footprint, which is present whether or not a model
 *    is loaded. [RAM_COMFORTABLE_FACTOR] (1.5x the estimated minimum) is the
 *    "comfortably" line: enough slack that background apps/the OS aren't
 *    fighting the model for memory and getting OOM-killed. These are
 *    deliberately round, deliberately rounded UP (never claim something
 *    fits when it might not) — see ARCHITECTURE_NOTES for the full case.
 */
object ModelFitVerdict {

    enum class Verdict { FITS_COMFORTABLY, TIGHT, WONT_FIT }

    /** Borrowed verbatim from Nooz's `StorageBudget.canDownload` default. */
    const val STORAGE_SAFETY_MARGIN_BYTES: Long = 500L * 1024 * 1024

    /** Clackpad's own numbers — see the class kdoc's "THRESHOLD PROVENANCE". */
    const val RAM_OVERHEAD_BYTES: Long = 512L * 1024 * 1024
    const val RAM_WEIGHT_MULTIPLIER: Double = 1.2
    const val RAM_COMFORTABLE_FACTOR: Double = 1.5

    /** Conservative estimate of the RAM a model of [sizeBytes] on-disk needs
     *  to actually run — see the class kdoc. Always rounds up. */
    fun estimateMinRamBytes(sizeBytes: Long): Long =
        Math.ceil(sizeBytes * RAM_WEIGHT_MULTIPLIER).toLong() + RAM_OVERHEAD_BYTES

    /** Mirrors Nooz's `StorageBudget.canDownload`: is there enough free
     *  storage to download [sizeBytes] and still keep [safetyMarginBytes]
     *  of headroom afterward? */
    fun fitsStorage(
        sizeBytes: Long,
        availableStorageBytes: Long,
        safetyMarginBytes: Long = STORAGE_SAFETY_MARGIN_BYTES
    ): Boolean = availableStorageBytes - sizeBytes >= safetyMarginBytes

    /**
     * The three-state verdict a tile shows. Storage is checked first and is
     * an absolute gate — a model that can't even be downloaded is WONT_FIT
     * regardless of how much RAM the device has. Otherwise, RAM is compared
     * against [estimateMinRamBytes] and [RAM_COMFORTABLE_FACTOR] of it.
     */
    fun verdict(sizeBytes: Long, totalRamBytes: Long, availableStorageBytes: Long): Verdict {
        if (!fitsStorage(sizeBytes, availableStorageBytes)) return Verdict.WONT_FIT
        val minRam = estimateMinRamBytes(sizeBytes)
        val comfortableAt = Math.ceil(minRam * RAM_COMFORTABLE_FACTOR).toLong()
        return when {
            totalRamBytes >= comfortableAt -> Verdict.FITS_COMFORTABLY
            totalRamBytes >= minRam -> Verdict.TIGHT
            else -> Verdict.WONT_FIT
        }
    }

    fun label(v: Verdict): String = when (v) {
        Verdict.FITS_COMFORTABLY -> "Fits comfortably"
        Verdict.TIGHT -> "Tight fit"
        Verdict.WONT_FIT -> "Won't fit"
    }

    /** Short human-readable byte size (e.g. "1.1 GB"). Same shape as Nooz's
     *  `StorageBudget.humanReadable`, reimplemented here to keep this object
     *  dependency-free rather than reach across repos for a two-line helper. */
    fun humanBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unitIndex = -1
        while (value >= 1024 && unitIndex < units.lastIndex) {
            value /= 1024
            unitIndex++
        }
        return "%.1f %s".format(value, units[unitIndex.coerceAtLeast(0)])
    }
}
