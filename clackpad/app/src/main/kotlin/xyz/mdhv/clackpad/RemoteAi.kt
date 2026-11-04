package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Optional "bring your own LLM" path.
 *
 * Calls a user-supplied OpenAI-compatible chat-completions endpoint with the
 * user's own API key, to power AI Rewrite / Complete on devices that lack
 * on-device Gemini Nano (or when the user simply prefers their own model).
 *
 * PRIVACY: strictly opt-in. Nothing here runs unless the user has enabled BYO-AI
 * AND entered an endpoint + key in Settings. The endpoint/key/model live only in
 * local SharedPreferences and are never logged. Text is sent ONLY to the exact
 * endpoint the user configured, only when they tap an AI action.
 */
object RemoteAi {
    private val main = Handler(Looper.getMainLooper())

    data class Config(val endpoint: String, val key: String, val model: String)

    private fun systemFor(tone: String): String = when (tone) {
        "shorten"   -> "Rewrite the user's message to be much shorter while keeping its meaning. Reply with ONLY the rewritten text."
        "formal"    -> "Rewrite the user's message in a professional, formal tone. Reply with ONLY the rewritten text."
        "casual"    -> "Rewrite the user's message in a relaxed, friendly, casual tone. Reply with ONLY the rewritten text."
        "elaborate" -> "Expand the user's message with a little more detail, keeping the meaning. Reply with ONLY the rewritten text."
        "grammar"   -> "Fix spelling and grammar in the user's message without changing meaning or tone. Reply with ONLY the corrected text."
        else        -> "Rephrase the user's message to read better while keeping the meaning and tone. Reply with ONLY the rewritten text."
    }

    fun rewrite(ctx: Context, cfg: Config, text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        chat(ctx, cfg, systemFor(tone), text, 0.6, onResult, onError)

    fun complete(ctx: Context, cfg: Config, context: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        chat(ctx, cfg, "Continue the user's text naturally with a SHORT continuation (a few words up to one sentence). Reply with ONLY the continuation — no quotes, no preamble.",
            context, 0.7, onResult, onError)

    /** targetLangName is a plain display name (e.g. "Spanish"), not a BCP-47 tag. */
    fun translate(ctx: Context, cfg: Config, text: String, targetLangName: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        chat(ctx, cfg, "Detect the language of the user's message and translate it to $targetLangName. " +
            "If it is already in $targetLangName, reply with it unchanged. Reply with ONLY the translated text — no quotes, no preamble, no explanation.",
            text, 0.3, onResult, onError)

    private fun chat(
        ctx: Context, cfg: Config, system: String, user: String, temp: Double,
        onResult: (String) -> Unit, onError: (String) -> Unit
    ) {
        if (cfg.endpoint.isBlank() || cfg.key.isBlank()) {
            main.post { onError("set your AI endpoint & key in Settings") }; return
        }
        Thread {
            // P2.5b — light the on-keyboard network indicator for exactly the span
            // of the real HTTP request. start() happens right before the earliest
            // possible failure inside the try, and the outer finally guarantees a
            // matching stop() no matter how the request finishes (success, HTTP
            // error, thrown exception) — it can never get stuck lit.
            val res = try {
                runCatching {
                    NetworkIndicator.start()
                    // P2.5 — runtime audit witness, debug builds only (BuildConfig.CLACKPAD_DEBUG_METRICS
                    // gate lives inside NetworkAudit.record itself). Logged BEFORE the request fires,
                    // host only — never the full endpoint (which may embed a path/query) or the key/body.
                    NetworkAudit.record(ctx, "RemoteAi.chat", runCatching { URL(cfg.endpoint).host }.getOrDefault("(unparsable)"))
                    val con = (URL(cfg.endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        // A redirect would re-send the Authorization header (the user's key) to whatever host it names.
                        instanceFollowRedirects = false
                        connectTimeout = 12_000; readTimeout = 30_000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json")
                        setRequestProperty("Authorization", "Bearer ${cfg.key}")
                    }
                    val body = JSONObject().apply {
                        put("model", cfg.model.ifBlank { "gpt-4o-mini" })
                        put("temperature", temp)
                        put("messages", JSONArray().apply {
                            put(JSONObject().put("role", "system").put("content", system))
                            put(JSONObject().put("role", "user").put("content", user))
                        })
                    }.toString()
                    con.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                    val code = con.responseCode
                    val stream = if (code in 200..299) con.inputStream else con.errorStream
                    val resp = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                    if (code !in 200..299) throw RuntimeException("HTTP $code")
                    JSONObject(resp).getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").getString("content").trim()
                }
            } finally {
                NetworkIndicator.stop()
            }
            main.post {
                res.fold(
                    { out -> if (out.isBlank()) onError("empty response") else onResult(out) },
                    { e -> onError(e.message ?: "request failed") }
                )
            }
        }.start()
    }

    fun configFrom(p: SharedPreferences) = Config(
        endpoint = SecretPrefs.get(p, "byo_endpoint").trim(),
        key = SecretPrefs.get(p, "byo_key").trim(),
        model = p.getString("byo_model", "")?.trim() ?: ""
    )

    /** True only when the user has switched BYO-AI on AND provided an endpoint + key. */
    fun enabled(p: SharedPreferences): Boolean =
        p.getBoolean("byo_enabled", false) &&
            SecretPrefs.get(p, "byo_endpoint").isNotBlank() &&
            SecretPrefs.get(p, "byo_key").isNotBlank()
}
