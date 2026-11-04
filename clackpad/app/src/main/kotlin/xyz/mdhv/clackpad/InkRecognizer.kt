package xyz.mdhv.clackpad

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.recognition.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.recognition.Ink
import org.json.JSONObject

/**
 * Draw mode — on-device handwriting → text (ML Kit Digital Ink Recognition).
 *
 * The model can only ever download via ML Kit's `RemoteModelManager`, which
 * is itself Play-services-backed — so on a Play-less device this already
 * degrades to permanent (graceful) failure.
 *
 * PRIVACY: recognition runs on-device. The language model is downloaded once from
 * Google's model host on first use (that download is the only network touch); after
 * that everything is local and no ink or text leaves the device.
 */
object InkRecognizer {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var ready = false

    private val model: DigitalInkRecognitionModel by lazy {
        val id = DigitalInkRecognitionModelIdentifier.fromLanguageTag("en-US")!!
        DigitalInkRecognitionModel.builder(id).build()
    }

    /** payload = {"w":..,"h":..,"strokes":[[[x,y,t],...],...]} from the draw canvas. */
    fun recognize(ctx: Context, payload: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        val ink = runCatching { buildInk(payload) }.getOrNull()
        if (ink == null) { main.post { onError("parse") }; return }
        ensureModel(ctx) {
            if (!it) { main.post { onError("download") }; return@ensureModel }   // model unavailable (offline / no Play Services)
            runCatching {
                val recognizer = DigitalInkRecognition.getClient(
                    DigitalInkRecognizerOptions.builder(model).build())
                recognizer.recognize(ink)
                    .addOnSuccessListener { result ->
                        val text = result.candidates.firstOrNull()?.text ?: ""
                        main.post { if (text.isBlank()) onError("blank") else onResult(text) }
                    }
                    .addOnFailureListener { main.post { onError("recognize") } }
            }.onFailure { main.post { onError("recognize") } }
        }
    }

    /** Pre-download the handwriting model so the first Recognize tap isn't a silent wait. */
    fun warm(ctx: Context) { runCatching { ensureModel(ctx) { } } }

    private fun ensureModel(ctx: Context, cb: (Boolean) -> Unit) {
        if (ready) { cb(true); return }
        runCatching {
            val mm = RemoteModelManager.getInstance()
            mm.isModelDownloaded(model).addOnSuccessListener { downloaded ->
                if (downloaded) { ready = true; cb(true) }
                else {
                    // P2.5 — this SDK (ML Kit Digital Ink) opens the actual connection
                    // internally; mm.download(...) is the earliest hook this app's code
                    // has, so the audit witness fires right before calling it (there is
                    // no finer-grained "request about to fire" callback ML Kit exposes
                    // here — unlike AiEngine's DownloadCallback.onDownloadStarted).
                    NetworkAudit.record(ctx, "InkRecognizer.modelDownload", "google-mlkit-digitalink-model-host")
                    // P2.5b — light the on-keyboard indicator; matching stop() is in
                    // BOTH listeners below so it can never get stuck lit.
                    NetworkIndicator.start()
                    mm.download(model, DownloadConditions.Builder().build())
                        .addOnSuccessListener { NetworkIndicator.stop(); ready = true; cb(true) }
                        .addOnFailureListener { NetworkIndicator.stop(); cb(false) }
                }
            }.addOnFailureListener { cb(false) }
        }.onFailure { cb(false) }
    }

    private fun buildInk(payload: String): Ink {
        val root = JSONObject(payload)
        val strokes = root.getJSONArray("strokes")
        val inkBuilder = Ink.builder()
        for (s in 0 until strokes.length()) {
            val pts = strokes.getJSONArray(s)
            val sb = Ink.Stroke.builder()
            for (p in 0 until pts.length()) {
                val pt = pts.getJSONArray(p)
                sb.addPoint(Ink.Point.create(pt.getDouble(0).toFloat(), pt.getDouble(1).toFloat()))
            }
            inkBuilder.addStroke(sb.build())
        }
        return inkBuilder.build()
    }
}
