package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import xyz.mdhv.clackpad.llama.LlamaCppEngine
import java.io.File

/**
 * Downloadable on-device LLM, second runtime: raw `.gguf` files run via the
 * llama.cpp port in `:llama-native` (see that module for the native side).
 *
 * SAME PUBLIC SHAPE as [LocalModelAi] deliberately (modelFile/isDownloaded/
 * enabled/rewrite/complete/reset with matching signatures) — call sites in
 * HorizKeebService/SettingsActivity that already know how to drive
 * [LocalModelAi] need only check which format is active and call the
 * matching object, rather than learning a second interface shape.
 *
 * "Clackpad keeps one local model at a time" (the existing coverflow's own
 * confirm-dialog copy) still holds with two runtimes: [modelFile] uses a
 * DIFFERENT extension (`local.gguf`, vs [LocalModelAi]'s `local.task`), and
 * SettingsActivity's download path deletes whichever file ISN'T the one it's
 * about to fetch — see that class's `activeLocalFormat()`. So exactly one of
 * `LocalModelAi.isDownloaded` / `LocalGgufAi.isDownloaded` is ever true.
 *
 * PRIVACY: identical guarantee to [LocalModelAi] — once the model file is
 * present, nothing here ever touches the network; text is processed locally
 * and not logged. See [LlamaCppEngine]'s kdoc for the native-side half of
 * that guarantee.
 */
object LocalGgufAi {
    private val main = Handler(Looper.getMainLooper())

    fun modelFile(ctx: Context): File = File(ctx.getExternalFilesDir(null), "models/local.gguf")
    fun isDownloaded(ctx: Context): Boolean = modelFile(ctx).let { it.exists() && it.length() > 1_000_000L }

    /** Enabled only when the toggle is on AND a model is actually present —
     *  mirrors [LocalModelAi.enabled] exactly, including reuse of the SAME
     *  `localmodel_enabled` pref: only one of [LocalModelAi]/[LocalGgufAi]
     *  ever has a file present at once, so one shared "use my local model"
     *  toggle correctly describes either runtime. */
    fun enabled(ctx: Context, p: SharedPreferences): Boolean =
        p.getBoolean("localmodel_enabled", false) && isDownloaded(ctx)

    /**
     * Cheap, static, UI-time check — does this DEVICE'S ABI even have a
     * chance of running the native engine? `:llama-native` is deliberately
     * arm64-v8a-only (see its build.gradle.kts): on an armeabi-v7a-only
     * device there is no `libclackpad-llama.so` in the APK at all, and no
     * amount of retrying [LlamaCppEngine.isAvailable] will change that.
     * Checked BEFORE offering a `.gguf` catalogue tile as downloadable, so a
     * 32-bit device sees an honest "not usable on this device" rather than
     * a download that would silently fail to ever produce output.
     */
    fun deviceAbiSupported(): Boolean = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    private fun systemFor(tone: String): String = when (tone) {
        "shorten"   -> "Rewrite the message to be much shorter while keeping its meaning."
        "formal"    -> "Rewrite the message in a professional, formal tone."
        "casual"    -> "Rewrite the message in a relaxed, friendly, casual tone."
        "elaborate" -> "Expand the message with a little more detail, keeping the meaning."
        "grammar"   -> "Fix spelling and grammar without changing meaning or tone."
        else        -> "Rephrase the message to read better while keeping meaning and tone."
    }

    /** The system prompt of a rewrite. With the "use my frequent words" switch off (the default) it is exactly the text it always was;
     *  with it on, [AnalyticsBoost.vocabularyHint] adds one sentence naming the user's own words. On-device only: see [RemoteAi]. */
    internal fun rewritePrompt(tone: String): String = "${systemFor(tone)} Reply with ONLY the rewritten text." + AnalyticsBoost.vocabularyHint()

    internal fun completePrompt(): String =
        "Continue the following text naturally with a SHORT continuation (a few words to one sentence). Reply with ONLY the continuation." + AnalyticsBoost.vocabularyHint()

    fun rewrite(ctx: Context, text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        run(ctx, rewritePrompt(tone), text, onResult, onError)

    fun complete(ctx: Context, context: String, onResult: (String) -> Unit, onError: (String) -> Unit) =
        run(ctx, completePrompt(), context, onResult, onError)

    private fun run(ctx: Context, systemPrompt: String, userPrompt: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val f = modelFile(ctx)
        if (!f.exists()) { onError("model not downloaded"); return }
        if (!deviceAbiSupported()) { onError("local GGUF inference isn't available on this device"); return }
        LlamaCppEngine.getInstance(ctx).complete(
            modelPath = f.absolutePath,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxTokens = 256,
            callbackExecutor = { r -> main.post(r) },
            onResult = onResult,
            onError = onError
        )
    }

    /** Release the loaded model (e.g. after the user deletes or swaps it).
     *  Unlike [LocalModelAi.reset] this takes a [Context] — [LlamaCppEngine]
     *  is a per-process singleton keyed off one, and every real call site
     *  (SettingsActivity, HorizKeebService) already has one to hand, so
     *  there's no reason to thread a second "prime this object first"
     *  requirement through the API just to match a no-arg shape. */
    fun reset(ctx: Context) {
        runCatching { LlamaCppEngine.getInstance(ctx).unload() }
    }
}
