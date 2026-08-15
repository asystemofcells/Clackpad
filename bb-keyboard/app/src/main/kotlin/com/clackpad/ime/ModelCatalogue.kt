package com.clackpad.ime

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
        val note: String
    ) {
        /** Can Clackpad's `LocalModelAi` (MediaPipe `LlmInference`) actually
         *  load this entry once downloaded? See [isTaskCompatible]. */
        val taskCompatible: Boolean get() = isTaskCompatible(hfFile, downloadUrl)
    }

    /**
     * Pure, JVM-testable (no JSON, no Android) — does this entry's filename
     * look like a MediaPipe `.task` bundle, the ONLY format Clackpad's
     * `LocalModelAi`/`LlmInference.createFromOptions` can load? Every entry
     * in Nooz's `ai-catalogue` today is a raw `.gguf` (for llama.cpp, a
     * runtime Clackpad does not have and this task explicitly does not add),
     * so this returns `false` for all of them right now — that's a real
     * extension check, not a hardcoded `false`, specifically so a future
     * `.task` catalogue entry starts showing as a real one-click download
     * automatically, without touching this file. See ARCHITECTURE_NOTES for
     * the full "format mismatch" case.
     */
    fun isTaskCompatible(hfFile: String?, downloadUrl: String?): Boolean {
        val name = (hfFile ?: downloadUrl ?: "").substringBefore('?').substringBefore('#')
        return name.endsWith(".task", ignoreCase = true)
    }

    /**
     * Loads `models_catalogue.json` from assets and filters to what the
     * coverflow shows as tiles:
     *  - `kind == "LLM_GGUF"` — Clackpad's local-model feature is text
     *    rewrite/complete only; Nooz's `SD_IMAGE`/`TTS_ONNX` entries are
     *    irrelevant to it and would only confuse a picker for AI text tools.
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
            if (o.optString("kind") != "LLM_GGUF") continue
            if (!o.optBoolean("policySafe", false)) continue
            if (o.isNull("downloadUrl")) continue
            val url = o.optString("downloadUrl", "")
            if (url.isBlank()) continue
            out.add(
                Entry(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    kind = o.optString("kind"),
                    params = o.optString("params", "").ifBlank { null },
                    quant = o.optString("quant", "").ifBlank { null },
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    downloadUrl = url,
                    hfRepo = o.optString("hfRepo", "").ifBlank { null },
                    hfFile = o.optString("hfFile", "").ifBlank { null },
                    policySafe = o.optBoolean("policySafe", false),
                    note = o.optString("note", "")
                )
            )
        }
        return out
    }
}
