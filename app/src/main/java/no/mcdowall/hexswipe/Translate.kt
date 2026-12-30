package no.mcdowall.hexswipe

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/**
 * Ctrl+T: works out whether the text is Norwegian or English and translates it to the other one,
 * with Google ML Kit on the phone (each language pack downloads once, about 30 MB).
 */
object Translate {
    private fun client(from: String, to: String): Translator = Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build()
    )
    private val noToEn by lazy { client(TranslateLanguage.NORWEGIAN, TranslateLanguage.ENGLISH) }
    private val enToNo by lazy { client(TranslateLanguage.ENGLISH, TranslateLanguage.NORWEGIAN) }
    private val ready = HashSet<Translator>()
    private val nordic = setOf("no", "nb", "nn", "da", "sv")

    /** [keyboardNo]: the EN/NO button, used when the text is too short to tell. */
    fun toOther(text: String, keyboardNo: Boolean, onStatus: (String) -> Unit, onDone: (String?) -> Unit) {
        LanguageIdentification.getClient().identifyLanguage(text)
            .addOnSuccessListener { code ->
                val fromNo = if (code == "und") keyboardNo else code in nordic
                run(if (fromNo) noToEn else enToNo, if (fromNo) "Norsk → English" else "English → norsk", text, onStatus, onDone)
            }
            .addOnFailureListener {
                run(if (keyboardNo) noToEn else enToNo, if (keyboardNo) "Norsk → English" else "English → norsk", text, onStatus, onDone)
            }
    }

    private fun run(t: Translator, label: String, text: String, onStatus: (String) -> Unit, onDone: (String?) -> Unit) {
        val go = {
            onStatus("🌐 $label…")
            t.translate(text).addOnSuccessListener { onDone(it) }.addOnFailureListener { onDone(null) }
            Unit
        }
        if (t in ready) { go(); return }
        onStatus("🌐 Getting $label (first time only)…")
        t.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener { ready += t; go() }
            .addOnFailureListener { onDone(null) }
    }
}
