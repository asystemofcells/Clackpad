package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInference.LlmInferenceOptions
import java.io.File

/**
 * Downloadable on-device LLM, run via MediaPipe LLM Inference.
 *
 * The user downloads (or imports) a `.task` model into app storage; inference then
 * runs entirely on-device — no network, on a far wider range of phones than the
 * flagship-only Gemini Nano path. PRIVACY: once the model file is present, nothing
 * here ever touches the network; text is processed locally and not logged.
 */
object LocalModelAi {
    private val main = Handler(Looper.getMainLooper())

    @Volatile private var engine: LlmInference? = null
    @Volatile private var loadedPath: String? = null

    /** Large model files live in app-specific external storage (no permission). */
    fun modelFile(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models/local.task")
    fun isDownloaded(ctx: Context): Boolean = modelFile(ctx).let { it.exists() && it.length() > 1_000_000L }

    /** Enabled only when the toggle is on AND a model is actually present. */
    fun enabled(ctx: Context, p: SharedPreferences): Boolean =
        p.getBoolean("localmodel_enabled", false) && isDownloaded(ctx)

    private fun systemFor(tone: String): String = when (tone) {
        "shorten"   -> "Rewrite the message to be much shorter while keeping its meaning."
        "formal"    -> "Rewrite the message in a professional, formal tone."
        "casual"    -> "Rewrite the message in a relaxed, friendly, casual tone."
        "elaborate" -> "Expand the message with a little more detail, keeping the meaning."
        "grammar"   -> "Fix spelling and grammar without changing meaning or tone."
        else        -> "Rephrase the message to read better while keeping meaning and tone."
    }

    /** The prompt of a rewrite: exactly the text it always was unless the "use my frequent words" switch is on (see [AnalyticsBoost]). */
    internal fun rewritePrompt(text: String, tone: String): String =
        "${systemFor(tone)} Reply with ONLY the rewritten text." + AnalyticsBoost.vocabularyHint() + "\n\nMessage:\n$text"

    internal fun completePrompt(context: String): String =
        "Continue the following text naturally with a SHORT continuation (a few words to one sentence). Reply with ONLY the continuation." +
            AnalyticsBoost.vocabularyHint() + "\n\n$context"

    fun rewrite(ctx: Context, text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        run(ctx, rewritePrompt(text, tone), onResult, onError)

    fun complete(ctx: Context, context: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        run(ctx, completePrompt(context), onResult, onError)

    /** targetLangName is a plain display name (e.g. "Spanish"), not a BCP-47 tag. */
    fun translate(ctx: Context, text: String, targetLangName: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        run(ctx, "Detect the language of the following text and translate it to $targetLangName. " +
            "If it is already in $targetLangName, reply with it unchanged. Reply with ONLY the translated text.\n\nText:\n$text", onResult, onError)

    @Synchronized
    private fun ensureEngine(ctx: Context): LlmInference? {
        val f = modelFile(ctx)
        if (!f.exists()) return null
        engine?.let { if (loadedPath == f.absolutePath) return it }
        return runCatching {
            val opts = LlmInferenceOptions.builder()
                .setModelPath(f.absolutePath)
                .setMaxTokens(640)
                .build()
            LlmInference.createFromOptions(ctx, opts)
        }.getOrNull()?.also { engine = it; loadedPath = f.absolutePath }
    }

    private fun run(ctx: Context, prompt: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        Thread {
            val out = runCatching {
                val e = ensureEngine(ctx) ?: throw RuntimeException("model not loaded")
                e.generateResponse(prompt)
            }
            main.post {
                out.fold(
                    { r -> if (r.isNullOrBlank()) onError("empty response") else onResult(r.trim()) },
                    { e -> onError(e.message ?: "inference failed") }
                )
            }
        }.start()
    }

    /** Release the loaded model (e.g. after the user deletes or swaps it). */
    @Synchronized
    fun reset() {
        runCatching { engine?.close() }
        engine = null; loadedPath = null
    }
}
