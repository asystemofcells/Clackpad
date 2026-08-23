package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * CLACKPAD_BUILD_PLAN.md P2.5 — debug-only network-egress audit trail.
 *
 * "No new network egress. Ever." is the app's core differentiator. This
 * object is NOT a network guard by itself (see `scripts/audit_network_calls.sh`
 * for the static allowlist check that actually fails a build on a new call
 * site) — it is a *runtime witness*, wired into every real call site this
 * app's own code controls (`RemoteAi.kt`'s BYO-AI HTTP request,
 * `SettingsActivity.kt`'s local-model `DownloadManager` fetch) plus the two
 * ML Kit SDK-internal download paths this code can observe via their own
 * completion callbacks (`AiEngine.kt`'s GenAI feature download,
 * `InkRecognizer.kt`'s Digital Ink model download). See docs/BRIDGE.md and
 * docs/ARCHITECTURE_NOTES.md for which paths were and were not instrumentable
 * at the wire level, and why.
 *
 * Entirely gated on `BuildConfig.CLACKPAD_DEBUG_METRICS` (the existing P0.2
 * flag — on by default in debug builds, off in release): in release builds
 * [record] is a guaranteed no-op — it does not touch the ring buffer, does
 * not write to SharedPreferences, and does not log. This is a developer/QA
 * instrument, not a shipped feature, and must never become a place real user
 * text ends up — only a short site id + destination HOST (never full
 * URL/path/query, which could carry a BYO API key or similar) + a Kotlin
 * stack trace captured at the call site, before the request fires.
 *
 * Storage: a small in-memory ring buffer (fast, same-process reads for e.g. a
 * debug overlay) mirrored into the existing `"clackpad_prefs"`
 * SharedPreferences file under a new key, JSON-array-of-objects, capped at
 * [MAX_EVENTS] (oldest dropped first) — durable across process death so a
 * separate entry point (Settings, a future debug screen) can read it back.
 * This is the hand-off point for the P2.5b follow-up task: call [recent] or
 * [readPersisted] to get the log, [record] to add to it.
 */
object NetworkAudit {
    private const val PREFS = "clackpad_prefs"
    private const val KEY_LOG = "network_audit_log"
    private const val MAX_EVENTS = 50
    private const val TAG = "ClackNetworkAudit"

    /** One observed (or SDK-reported) outbound network event. [host] is a bare
     *  hostname only — never a full URL, path, query string, or request body. */
    data class NetworkEvent(
        val atMs: Long,
        val site: String,
        val host: String,
        val stack: String
    )

    private val ring = ArrayDeque<NetworkEvent>(MAX_EVENTS)

    /**
     * Records one network-egress event. No-ops entirely (including the
     * SharedPreferences write) unless `BuildConfig.CLACKPAD_DEBUG_METRICS` is
     * true. Call this immediately BEFORE the request actually fires.
     *
     * @param site a short stable identifier for the call site, e.g.
     *   `"RemoteAi.chat"`, `"LocalModelDownload"`, `"AiEngine.downloadFeature"`,
     *   `"InkRecognizer.modelDownload"` — used to group/filter events, not a
     *   free-text description.
     * @param host destination hostname only (e.g. `"api.openai.com"`), or a
     *   fixed descriptive tag like `"google-mlkit-model-host"` for SDK-internal
     *   paths where this code never sees the literal wire URL.
     */
    @Synchronized
    fun record(ctx: Context, site: String, host: String) {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        val stack = Thread.currentThread().stackTrace
            .asSequence()
            .drop(3) // drop getStackTrace()/record()/the caller's own wrapper frame
            .take(12)
            .joinToString("\n") { "  at $it" }
        val ev = NetworkEvent(System.currentTimeMillis(), site, host, stack)
        if (ring.size >= MAX_EVENTS) ring.removeFirst()
        ring.addLast(ev)
        persistLocked(ctx)
        android.util.Log.d(TAG, "$site -> $host\n$stack")
    }

    /** Most-recent-last snapshot of the in-memory ring buffer (fast, no prefs
     *  read). Empty in release builds (nothing is ever recorded into it). */
    @Synchronized
    fun recent(): List<NetworkEvent> = ring.toList()

    /**
     * Reloads the persisted log from SharedPreferences — use this from a
     * process/entry point (e.g. SettingsActivity) that didn't itself call
     * [record] and so can't rely on the in-memory [ring]. Never throws; a
     * missing/corrupt pref value yields an empty list.
     */
    fun readPersisted(ctx: Context): List<NetworkEvent> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LOG, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NetworkEvent(
                    atMs = o.optLong("at", 0L),
                    site = o.optString("site", ""),
                    host = o.optString("host", ""),
                    stack = o.optString("stack", "")
                )
            }
        }.getOrDefault(emptyList())
    }

    /** Clears both the in-memory buffer and the persisted log (e.g. a debug
     *  "clear log" action). Safe to call even when nothing was ever recorded. */
    @Synchronized
    fun clear(ctx: Context) {
        ring.clear()
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_LOG).apply()
    }

    /** Caller must hold the monitor (only called from within [record]/[clear]'s
     *  own `@Synchronized` methods). */
    private fun persistLocked(ctx: Context) {
        val arr = JSONArray()
        ring.forEach { e ->
            arr.put(
                JSONObject()
                    .put("at", e.atMs)
                    .put("site", e.site)
                    .put("host", e.host)
                    .put("stack", e.stack)
            )
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LOG, arr.toString()).apply()
    }
}
