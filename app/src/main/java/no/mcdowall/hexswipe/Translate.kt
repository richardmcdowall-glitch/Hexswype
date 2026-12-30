package no.mcdowall.hexswipe

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions

/** Norwegian → English with Google ML Kit, on the phone (the language pack downloads once, ~30 MB). */
object Translate {
    private val client by lazy {
        Translation.getClient(
            TranslatorOptions.Builder()
                .setSourceLanguage(TranslateLanguage.NORWEGIAN)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
        )
    }
    private var ready = false

    fun noToEn(text: String, onStatus: (String) -> Unit, onDone: (String?) -> Unit) {
        val run = {
            client.translate(text)
                .addOnSuccessListener { onDone(it) }
                .addOnFailureListener { onDone(null) }
            Unit
        }
        if (ready) { run(); return }
        onStatus("🌐 Getting Norwegian → English (first time only)…")
        client.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { ready = true; run() }
            .addOnFailureListener { onDone(null) }
    }
}
