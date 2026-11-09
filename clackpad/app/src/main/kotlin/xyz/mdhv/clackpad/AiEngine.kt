package xyz.mdhv.clackpad

import android.content.Context
import android.os.Build
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.MoreExecutors
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.proofreading.Proofreader
import com.google.mlkit.genai.proofreading.ProofreaderOptions
import com.google.mlkit.genai.proofreading.Proofreading
import com.google.mlkit.genai.proofreading.ProofreadingRequest
import com.google.mlkit.genai.rewriting.Rewriter
import com.google.mlkit.genai.rewriting.RewriterOptions
import com.google.mlkit.genai.rewriting.Rewriting
import com.google.mlkit.genai.rewriting.RewritingRequest
import com.google.mlkit.nl.smartreply.SmartReply
import com.google.mlkit.nl.smartreply.SmartReplySuggestionResult
import com.google.mlkit.nl.smartreply.TextMessage

/**
 * Phase 5 — on-device AI layer: real ML Kit GenAI (AICore/Gemini Nano) +
 * ML Kit Smart Reply. BYO-AI (`RemoteAi`) and the downloadable local model
 * (`LocalModelAi`) are unaffected; callers already check those first and
 * only reach this class as the last resort.
 *
 * PRIVACY: every call here runs entirely on-device. No input text or model
 * output is logged, persisted, or transmitted. The Play Store data-safety
 * declaration ("no data collected / shared") must stay true — do not add any
 * networked telemetry to this file.
 *
 * Capability model:
 *  - GenAI Rewriting / Proofreading (5b) are backed by Gemini Nano via AICore
 *    and only run on supported chipsets. We gate on ML Kit's own
 *    checkFeatureStatus() (the source of truth), with a chipset allowlist as a
 *    fast pre-check so we never spin up the client on hardware that can't run it.
 *  - Smart Reply (5c) is a classic on-device model that runs almost anywhere.
 *  - Next-word prediction (5a) currently uses the classical dictionary in
 *    keyboard.html; Gemini Nano augmentation is a future AICore generic-inference
 *    drop-in (no stable ML Kit next-word API yet).
 *
 * Unsupported devices fall back gracefully and the AI UI hides itself
 * (keyboard.html gates all AI surfaces on CFG.aiAvailable).
 */
class AiEngine private constructor(appContext: Context) {

    private val ctx = appContext.applicationContext

    private val rewriter: Rewriter by lazy {
        Rewriting.getClient(
            RewriterOptions.builder(ctx)
                .setOutputType(RewriterOptions.OutputType.REPHRASE)
                .setLanguage(RewriterOptions.Language.ENGLISH)
                .build()
        )
    }
    private val proofreader: Proofreader by lazy {
        Proofreading.getClient(
            ProofreaderOptions.builder(ctx)
                .setLanguage(ProofreaderOptions.Language.ENGLISH)
                .build()
        )
    }

    /** aipredict-leaks-smartreply-client — [smartReply] used to call
     *  `SmartReply.getClient()` fresh on every invocation and never close
     *  it; `SmartReplyGenerator` is `Closeable` and holds native/model
     *  resources, so that was fine only while the only call sites were rare,
     *  explicit user actions (the AI-complete chip tap, the tools panel).
     *  Now that [smartReply] also backs the automatic REST-state prediction
     *  in `NativeTypingEngine.candidates()` — reached after every committed
     *  word — a fresh, unclosed generator per call would leak one per word
     *  typed for the life of the IME process. One lazily-created instance,
     *  reused for every call and released once from [closeSmartReply] at
     *  service teardown. A plain nullable + manual lazy-init (rather than
     *  `by lazy`, which [rewriter]/[proofreader] use) so [closeSmartReply]
     *  can tell "never created" apart from "created" without reflection,
     *  and so closing it actually clears the slot instead of leaving a
     *  `by lazy` delegate that would just silently recreate on next use. */
    @Volatile private var smartReplyClientRef: com.google.mlkit.nl.smartreply.SmartReplyGenerator? = null
    private fun smartReplyClient(): com.google.mlkit.nl.smartreply.SmartReplyGenerator =
        smartReplyClientRef ?: synchronized(this) {
            smartReplyClientRef ?: SmartReply.getClient().also { smartReplyClientRef = it }
        }

    /** Per-output-type rewriter (REPHRASE/SHORTEN/PROFESSIONAL/FRIENDLY/ELABORATE). */
    private fun rewriterFor(type: Int): Rewriter =
        Rewriting.getClient(
            RewriterOptions.builder(ctx)
                .setOutputType(type)
                .setLanguage(RewriterOptions.Language.ENGLISH)
                .build()
        )

    // ── 5b. Rewrite / Tone ──────────────────────────────────────────────────
    /** tone ∈ rephrase|shorten|formal|casual|elaborate ; grammar uses [proofread]. */
    fun rewrite(text: String, tone: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (text.isBlank()) { onError("nothing to rewrite"); return }
        val type = when (tone) {
            "shorten"  -> RewriterOptions.OutputType.SHORTEN
            "formal"   -> RewriterOptions.OutputType.PROFESSIONAL
            "casual"   -> RewriterOptions.OutputType.FRIENDLY
            "elaborate" -> RewriterOptions.OutputType.ELABORATE
            else        -> RewriterOptions.OutputType.REPHRASE
        }
        val client = runCatching { rewriterFor(type) }.getOrElse { onError("unavailable"); return }
        ensureReady(
            check = { client.checkFeatureStatus() },
            download = { client.downloadFeature(it) },
            onReady = {
                runCatching {
                    val req = RewritingRequest.builder(text).build()
                    Futures.addCallback(client.runInference(req), object : FutureCallback<Any> {
                        override fun onSuccess(result: Any?) {
                            val out = extractText(result)
                            if (out.isNullOrBlank()) onError("no output") else onResult(out)
                        }
                        override fun onFailure(t: Throwable) { onError(t.message ?: "inference failed") }
                    }, MoreExecutors.directExecutor())
                }.onFailure { onError(it.message ?: "inference failed") }
            },
            onUnavailable = { onError("model unavailable on this device") }
        )
    }

    // ── 5b. Fix grammar ─────────────────────────────────────────────────────
    fun proofread(text: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (text.isBlank()) { onError("nothing to fix"); return }
        ensureReady(
            check = { proofreader.checkFeatureStatus() },
            download = { proofreader.downloadFeature(it) },
            onReady = {
                runCatching {
                    val req = ProofreadingRequest.builder(text).build()
                    Futures.addCallback(proofreader.runInference(req), object : FutureCallback<Any> {
                        override fun onSuccess(result: Any?) {
                            val out = extractText(result)
                            if (out.isNullOrBlank()) onError("no output") else onResult(out)
                        }
                        override fun onFailure(t: Throwable) { onError(t.message ?: "inference failed") }
                    }, MoreExecutors.directExecutor())
                }.onFailure { onError(it.message ?: "inference failed") }
            },
            onUnavailable = { onError("model unavailable on this device") }
        )
    }

    // ── 5c. Smart reply / sentence complete ─────────────────────────────────
    /** Returns up to 3 suggested continuations for the given preceding text. */
    fun smartReply(precedingText: String, onResult: (List<String>) -> Unit) {
        val text = precedingText.trim()
        if (text.isEmpty()) { onResult(emptyList()); return }
        runCatching {
            // Treat the user's text as the incoming message so the model proposes
            // a natural continuation/reply. Timestamp is fixed (no clock dependency).
            val convo = listOf(TextMessage.createForRemoteUser(text, 0L, "u"))
            smartReplyClient().suggestReplies(convo)
                .addOnSuccessListener { res: SmartReplySuggestionResult ->
                    if (res.status == SmartReplySuggestionResult.STATUS_SUCCESS)
                        onResult(res.suggestions.map { it.text }.take(3))
                    else onResult(emptyList())
                }
                .addOnFailureListener { onResult(emptyList()) }
        }.onFailure { onResult(emptyList()) }
    }

    /** Releases the shared SmartReply client if one was ever created, and
     *  clears the slot so a stray call after teardown creates (and leaks) a
     *  fresh one rather than throwing on a closed instance. Call once from
     *  the IME's own teardown (`HorizKeebService.onDestroy`). */
    fun closeSmartReply() {
        synchronized(this) {
            smartReplyClientRef?.let { runCatching { it.close() } }
            smartReplyClientRef = null
        }
    }

    // ── capability detection ────────────────────────────────────────────────
    /** Async source-of-truth check; caches the result for the sync [isSupported]. */
    fun checkSupport(onResult: (Boolean) -> Unit) {
        if (!chipsetEligible()) { cachedSupported = false; onResult(false); return }
        runCatching {
            Futures.addCallback(rewriter.checkFeatureStatus(), object : FutureCallback<Int> {
                override fun onSuccess(status: Int?) {
                    val ok = status == FeatureStatus.AVAILABLE || status == FeatureStatus.DOWNLOADABLE ||
                        status == FeatureStatus.DOWNLOADING
                    cachedSupported = ok
                    onResult(ok)
                }
                override fun onFailure(t: Throwable) { cachedSupported = false; onResult(false) }
            }, MoreExecutors.directExecutor())
        }.onFailure { cachedSupported = false; onResult(false) }
    }

    /**
     * Run [onReady] once the feature model is on device. Triggers a one-time
     * download when DOWNLOADABLE; reports [onUnavailable] when the device can't
     * run it. All wrapped so a missing/incompatible AICore degrades gracefully.
     */
    private fun ensureReady(
        check: () -> com.google.common.util.concurrent.ListenableFuture<Int>,
        download: (com.google.mlkit.genai.common.DownloadCallback) -> Unit,
        onReady: () -> Unit,
        onUnavailable: () -> Unit
    ) {
        runCatching {
            Futures.addCallback(check(), object : FutureCallback<Int> {
                override fun onSuccess(status: Int?) {
                    when (status) {
                        FeatureStatus.AVAILABLE -> onReady()
                        FeatureStatus.DOWNLOADABLE, FeatureStatus.DOWNLOADING ->
                            runCatching {
                                download(object : com.google.mlkit.genai.common.DownloadCallback {
                                    // P2.5 — this SDK (ML Kit GenAI) opens the actual connection
                                    // internally; there is no call site in this file to wrap "before
                                    // the request fires" the way RemoteAi/downloadModel are wrapped.
                                    // onDownloadStarted is the earliest hook ML Kit exposes, so that's
                                    // where the audit witness fires — after-the-fact from the wire's
                                    // perspective, but the earliest this app's code can observe it.
                                    override fun onDownloadStarted(bytesToDownload: Long) {
                                        NetworkAudit.record(ctx, "AiEngine.downloadFeature", "google-mlkit-genai-model-host")
                                        // P2.5b — light the on-keyboard indicator; matching stop()
                                        // is in BOTH terminal callbacks below so it can never get
                                        // stuck lit (ML Kit guarantees exactly one of the two fires
                                        // after onDownloadStarted).
                                        NetworkIndicator.start()
                                    }
                                    override fun onDownloadProgress(totalBytesDownloaded: Long) {}
                                    override fun onDownloadCompleted() { NetworkIndicator.stop(); onReady() }
                                    override fun onDownloadFailed(e: com.google.mlkit.genai.common.GenAiException) { NetworkIndicator.stop(); onUnavailable() }
                                })
                            }.onFailure { onUnavailable() }
                        else -> onUnavailable()
                    }
                }
                override fun onFailure(t: Throwable) { onUnavailable() }
            }, MoreExecutors.directExecutor())
        }.onFailure { onUnavailable() }
    }

    /** Fast pre-check: Gemini Nano needs API 31+ and a flagship-class SoC. */
    private fun chipsetEligible(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        val soc = (Build.SOC_MODEL ?: "").uppercase()
        val man = (Build.SOC_MANUFACTURER ?: "").uppercase()
        // Snapdragon 8 Elite (SM8750), Dimensity 9400 (MT6991), Exynos 2500 — plus
        // forward-compat: any later Qualcomm/MediaTek/Samsung flagship. ML Kit's
        // checkFeatureStatus() is the real gate; this only avoids needless work.
        return soc.contains("SM8") || soc.contains("MT6991") || soc.contains("MT6993") ||
            soc.contains("EXYNOS 25") || soc.contains("S5E97") ||
            man.contains("QUALCOMM") || man.contains("MEDIATEK") || man.contains("SAMSUNG")
    }

    /** Best-effort extraction of the output string from a GenAI result object. */
    private fun extractText(result: Any?): String? {
        if (result == null) return null
        // Try common shapes across beta result types via light reflection so a
        // signature change in the beta SDK can't break the build or crash here.
        return runCatching {
            val m = result.javaClass.methods
            // getResults(): List<*> whose elements expose getText()/text
            m.firstOrNull { it.name == "getResults" && it.parameterCount == 0 }?.let { gm ->
                val list = gm.invoke(result) as? List<*>
                val first = list?.firstOrNull()
                if (first != null) {
                    val tm = first.javaClass.methods.firstOrNull { it.name == "getText" || it.name == "getResult" }
                    (tm?.invoke(first) as? CharSequence)?.toString()?.let { return@runCatching it }
                }
            }
            // getText()/getResult()/getRewrittenText() directly on the result
            m.firstOrNull { it.name in setOf("getText", "getResult", "getRewrittenText", "getCorrectedText") && it.parameterCount == 0 }
                ?.invoke(result) as? CharSequence
        }.getOrNull()?.toString() ?: result.toString().takeIf { it.isNotBlank() && !it.contains("@") }
    }

    companion object {
        @Volatile private var instance: AiEngine? = null
        @Volatile private var cachedSupported = false

        fun get(context: Context): AiEngine =
            instance ?: synchronized(this) {
                instance ?: AiEngine(context).also { instance = it }
            }

        /** Sync gate used to build config JSON. False until [checkSupport] resolves. */
        fun isSupported(@Suppress("UNUSED_PARAMETER") context: Context): Boolean = cachedSupported
    }
}
