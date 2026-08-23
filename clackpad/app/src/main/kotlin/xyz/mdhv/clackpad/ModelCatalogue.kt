package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Model-catalogue coverflow (task #18) — loads the bundled, offline snapshot
 * of Nooz's `ai-catalogue/models.json`
 * (`bb-keyboard/app/src/main/assets/models_catalogue.json`) and filters it
 * down to what `SettingsActivity`'s coverflow actually offers as tiles.
 *
 * NO NETWORK ACCESS ANYWHERE IN THIS FILE — this is an `ctx.assets.open(...)`
 * read of a file bundled in the APK. `scripts/audit_network_calls.sh`'s
 * allowlist is intentionally NOT touched by this task: nothing here opens a
 * connection or a socket, and this file names no network-capable API at all
 * (not even in a comment), so it was never a candidate match for that
 * script's grep in the first place. See `docs/ARCHITECTURE_NOTES.md`'s
 * "Model catalogue" section and `scripts/refresh_model_catalogue.sh` for how
 * the bundled JSON
 * itself gets updated (a manual, human-reviewed step — never at runtime).
 */
object ModelCatalogue {
    private const val ASSET_PATH = "models_catalogue.json"

    /** Which on-device runtime a catalogue entry's file needs. [UNKNOWN]
     *  means neither of Clackpad's two local-model runtimes can load it —
     *  the honest "not usable" case, not a bug in this enum. */
    enum class Format { GGUF, TASK, UNKNOWN }

    data class Entry(
        val id: String,
        val name: String,
        val kind: String,
        val params: String?,
        val quant: String?,
        val sizeBytes: Long,
        val downloadUrl: String,
        val hfRepo: String?,
        val hfFile: String?,
        val policySafe: Boolean,
        val license: String?,
        val note: String
    ) {
        /** [formatOf]'s result for this entry — see that function's kdoc. */
        val format: Format get() = formatOf(hfFile, downloadUrl)

        /** Does Clackpad have a RUNTIME (format support) for this entry at
         *  all? Pure format check — does NOT account for a specific
         *  device's ABI (a GGUF entry can be [format] == GGUF and still be
         *  unusable on an armeabi-v7a device; see
         *  `LocalGgufAi.deviceAbiSupported()` for that separate, Android-
         *  dependent check, applied where this entry is actually about to
         *  be offered as a download). */
        val runtimeSupported: Boolean get() = format != Format.UNKNOWN
    }

    /**
     * Pure, JVM-testable (no JSON, no Android) — which of Clackpad's two
     * local-model runtimes, if either, can load a file with this name?
     * `.gguf` runs via the `:llama-native` llama.cpp port (`LocalGgufAi`);
     * `.task` runs via MediaPipe LLM Inference (`LocalModelAi`). Anything
     * else is [Format.UNKNOWN] — an honest "Clackpad can't load this" rather
     * than silently guessing.
     */
    fun formatOf(hfFile: String?, downloadUrl: String?): Format {
        val name = (hfFile ?: downloadUrl ?: "").substringBefore('?').substringBefore('#')
        return when {
            name.endsWith(".gguf", ignoreCase = true) -> Format.GGUF
            name.endsWith(".task", ignoreCase = true) -> Format.TASK
            else -> Format.UNKNOWN
        }
    }

    /**
     * Loads `models_catalogue.json` from assets and filters to what the
     * coverflow shows as tiles:
     *  - `kind == "LLM_GGUF" || kind == "LLM_TASK"` — Clackpad's local-model
     *    feature is text rewrite/complete only; Nooz's `SD_IMAGE`/`TTS_ONNX`
     *    entries are irrelevant to it and would only confuse a picker for AI
     *    text tools. `LLM_TASK` is not one of Nooz's own `kind` values — it's
     *    this catalogue's own addition for the hand-curated `.task` entries
     *    Nooz's GGUF-only catalogue has none of (see
     *    `docs/ARCHITECTURE_NOTES.md`'s "Local GGUF inference" section for
     *    how those were sourced and verified).
     *  - `policySafe == true` — official/licensed releases only. Nooz's
     *    "abliterated" community remixes are excluded; this app doesn't ask
     *    the user to opt into that distinction anywhere else in the AI
     *    section, so a one-click picker defaults to the safe half rather
     *    than silently offering both side by side.
     *  - `downloadUrl != null` — nothing to download otherwise; per Nooz's
     *    own honesty rules a null `downloadUrl` means "no verified mirror
     *    yet" and must never be coerced into a fake "downloadable" tile.
     * Returns an empty list (never throws) if the asset is missing or
     * malformed — a coverflow with zero tiles is a visible, honest empty
     * state, not a crash.
     */
    fun loadTiles(ctx: Context): List<Entry> = runCatching {
        val raw = ctx.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseTiles(raw)
    }.getOrDefault(emptyList())

    /** The parse+filter core of [loadTiles], split out only so a future
     *  Robolectric/instrumented test could feed it a fixture string directly
     *  — plain JVM unit tests can't exercise this today because `org.json`
     *  is a stub-only class on the plain JVM test classpath (no Android
     *  runtime, no Robolectric in this project — see
     *  docs/ARCHITECTURE_NOTES.md's "what's unit-tested vs not" note). The
     *  genuinely pure logic ([isTaskCompatible] here, and all of
     *  `ModelFitVerdict`) IS unit-tested; this JSON-shape filter is exercised
     *  by the app actually running (§ MANUAL_TEST_CHECKLIST). */
    fun parseTiles(raw: String): List<Entry> {
        val root = JSONObject(raw)
        val arr = root.optJSONArray("models") ?: JSONArray()
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val kind = o.optString("kind")
            if (kind != "LLM_GGUF" && kind != "LLM_TASK") continue
            if (!o.optBoolean("policySafe", false)) continue
            if (o.isNull("downloadUrl")) continue
            val url = o.optString("downloadUrl", "")
            if (url.isBlank()) continue
            out.add(
                Entry(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    kind = kind,
                    params = o.optString("params", "").ifBlank { null },
                    quant = o.optString("quant", "").ifBlank { null },
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    downloadUrl = url,
                    hfRepo = o.optString("hfRepo", "").ifBlank { null },
                    hfFile = o.optString("hfFile", "").ifBlank { null },
                    policySafe = o.optBoolean("policySafe", false),
                    license = o.optString("license", "").ifBlank { null },
                    note = o.optString("note", "")
                )
            )
        }
        return out
    }
}
