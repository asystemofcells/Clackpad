package xyz.mdhv.clackpad

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

/**
 * Inline translation (value-add): on-device NMT via ML Kit Translate, not
 * gated to flagship chipsets the way the Gemini Nano rewrite path is.
 * Detects the source language automatically so a single action works both
 * ways — translating what you're typing INTO a target language, or
 * translating incoming foreign text back into your own. Per-language-pair
 * models download on first use.
 *
 * PRIVACY: everything runs on-device once the model is downloaded; no text
 * is sent anywhere.
 */
object TranslateEngine {

    /** The [TranslateRemoteModel] for [targetLangTag], or `null` if ML Kit
     *  doesn't recognise the tag. */
    private fun targetModel(targetLangTag: String): TranslateRemoteModel? =
        TranslateLanguage.fromLanguageTag(targetLangTag)?.let { TranslateRemoteModel.Builder(it).build() }

    /**
     * item6-x1 — is the TARGET language's model already on disk? Deliberately
     * silent about the SOURCE side: ML Kit needs both, but the source is
     * auto-detected per request ([translate]'s own `LanguageIdentification`
     * call), so there is no fixed source model to report a state for — this
     * only ever answers for [targetLangTag], which is exactly what
     * `translateLangChips` has a fixed value to show a state for. Fails
     * closed to `false` (a query failure reads as "not ready" rather than a
     * false "ready" that could let a caller skip a needed download).
     */
    fun isTargetDownloaded(targetLangTag: String, onResult: (Boolean) -> Unit) {
        val model = targetModel(targetLangTag)
        if (model == null) { onResult(false); return }
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { models -> onResult(models.any { it.language == model.language }) }
            .addOnFailureListener { onResult(false) }
    }

    /**
     * item6-x1 — download just the TARGET pack, as its own explicit,
     * cancellable-by-navigating-away step — NOT hidden inside [translate]'s
     * request path (that's the whole point of this method: a pack fetch
     * should be a visible state, not a silent stall behind "Thinking…").
     * [translate] itself is UNCHANGED and still calls its own
     * `downloadModelIfNeeded` inline for the SOURCE pack (which cannot be
     * pre-fetched — the source language isn't known until the text is
     * identified) — this only ever pre-fetches the half that CAN be known
     * ahead of time.
     */
    fun ensureModel(targetLangTag: String, onReady: () -> Unit, onError: (String) -> Unit) {
        val model = targetModel(targetLangTag)
        if (model == null) { onError("unsupported target language"); return }
        RemoteModelManager.getInstance().download(model, DownloadConditions.Builder().build())
            .addOnSuccessListener { onReady() }
            .addOnFailureListener { e -> onError(e.message ?: "language pack download failed") }
    }

    /** item6-x1 — one query batched across every tag `translateLangChips`
     *  offers, rather than one `getDownloadedModels` call per tile. */
    fun downloadedTags(candidateTags: List<String>, onResult: (Set<String>) -> Unit) {
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java)
            .addOnSuccessListener { models ->
                val downloadedLangs = models.map { it.language }.toSet()
                onResult(candidateTags.filter { tag -> TranslateLanguage.fromLanguageTag(tag) in downloadedLangs }.toSet())
            }
            .addOnFailureListener { onResult(emptySet()) }
    }

    /** item6-x1 — the language-picker's own "Delete pack" action. */
    fun deleteModel(targetLangTag: String, onDone: () -> Unit) {
        val model = targetModel(targetLangTag)
        if (model == null) { onDone(); return }
        RemoteModelManager.getInstance().deleteDownloadedModel(model)
            .addOnCompleteListener { onDone() }
    }

    fun translate(text: String, targetLangTag: String, onResult: (String) -> Unit, onError: (String) -> Unit) {
        if (text.isBlank()) { onError("nothing to translate"); return }
        val target = TranslateLanguage.fromLanguageTag(targetLangTag)
        if (target == null) { onError("unsupported target language"); return }
        LanguageIdentification.getClient().identifyLanguage(text)
            .addOnSuccessListener { tag ->
                if (tag == "und") { onError("couldn't detect the language"); return@addOnSuccessListener }
                val source = TranslateLanguage.fromLanguageTag(tag)
                if (source == null) { onError("unsupported source language"); return@addOnSuccessListener }
                if (source == target) { onResult(text); return@addOnSuccessListener }
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(source)
                    .setTargetLanguage(target)
                    .build()
                val translator = Translation.getClient(options)
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener {
                        translator.translate(text)
                            .addOnSuccessListener { out -> onResult(out) }
                            .addOnFailureListener { e -> onError(e.message ?: "translation failed") }
                    }
                    .addOnFailureListener { e -> onError(e.message ?: "model download failed") }
            }
            .addOnFailureListener { e -> onError(e.message ?: "language detection failed") }
    }
}
