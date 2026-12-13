package no.mcdowall.hexswipe

import com.google.mlkit.common.MlKitException
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.vision.digitalink.DigitalInkRecognition
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModel
import com.google.mlkit.vision.digitalink.DigitalInkRecognitionModelIdentifier
import com.google.mlkit.vision.digitalink.DigitalInkRecognizer
import com.google.mlkit.vision.digitalink.DigitalInkRecognizerOptions
import com.google.mlkit.vision.digitalink.Ink
import com.google.mlkit.vision.digitalink.RecognitionContext
import com.google.mlkit.vision.digitalink.WritingArea

/**
 * On-device handwriting recognition (Google ML Kit Digital Ink).
 * The language model downloads once per language (~20 MB), then works offline.
 */
class Handwriting {
    private var recognizer: DigitalInkRecognizer? = null
    private var tag: String? = null
    var ready = false
        private set

    /** Get the model for the active language; [status] gets a message, or null when ready. */
    fun prepare(norwegian: Boolean, status: (String?) -> Unit) {
        val tags = if (norwegian) listOf("nb", "no", "nb-NO") else listOf("en-GB", "en")
        val id = tags.firstNotNullOfOrNull { t ->
            try { DigitalInkRecognitionModelIdentifier.fromLanguageTag(t) } catch (_: MlKitException) { null }
        }
        if (id == null) { status("Handwriting isn't available for this language"); return }
        if (ready && tag == id.languageTag) { status(null); return }
        recognizer?.close()
        recognizer = null
        ready = false
        tag = id.languageTag
        val model = DigitalInkRecognitionModel.builder(id).build()
        val manager = RemoteModelManager.getInstance()
        manager.isModelDownloaded(model)
            .addOnSuccessListener { have ->
                if (have) {
                    start(model); status(null)
                } else {
                    status("Downloading handwriting model (once)…")
                    manager.download(model, DownloadConditions.Builder().build())
                        .addOnSuccessListener { start(model); status(null) }
                        .addOnFailureListener { status("Handwriting download failed – check connection") }
                }
            }
            .addOnFailureListener { status("Handwriting unavailable") }
    }

    private fun start(model: DigitalInkRecognitionModel) {
        recognizer = DigitalInkRecognition.getClient(DigitalInkRecognizerOptions.builder(model).build())
        ready = true
    }

    /**
     * [strokes]: each stroke is x, y, t triples (pixels, milliseconds).
     * [before]: text before the cursor, which helps recognition.
     */
    fun recognize(strokes: List<FloatArray>, before: String, width: Float, height: Float, done: (List<String>) -> Unit) {
        val r = recognizer ?: run { done(emptyList()); return }
        val ink = Ink.builder()
        for (s in strokes) {
            if (s.size < 3) continue
            val stroke = Ink.Stroke.builder()
            var i = 0
            while (i + 2 < s.size) {
                stroke.addPoint(Ink.Point.create(s[i], s[i + 1], s[i + 2].toLong()))
                i += 3
            }
            ink.addStroke(stroke.build())
        }
        val context = RecognitionContext.builder()
            .setPreContext(before.takeLast(20))
            .setWritingArea(WritingArea(width, height))
            .build()
        r.recognize(ink.build(), context)
            .addOnSuccessListener { result -> done(result.candidates.map { it.text }) }
            .addOnFailureListener { done(emptyList()) }
    }

    fun close() {
        recognizer?.close()
        recognizer = null
        ready = false
    }
}
