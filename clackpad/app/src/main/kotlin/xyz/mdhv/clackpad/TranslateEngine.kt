package xyz.mdhv.clackpad

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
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
