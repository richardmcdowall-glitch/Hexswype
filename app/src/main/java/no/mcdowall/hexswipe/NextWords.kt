package no.mcdowall.hexswipe

import java.io.InputStream
import kotlin.math.ln

/**
 * Word prediction from the two words before the cursor.
 *
 * Starter phrases (assets/ngrams_*.txt) hold, for each one- or two-word context,
 * the likeliest next words with their probabilities. "<s>" marks a sentence start.
 * Your own word pairs and three-word phrases are learned as you type and outrank
 * the starter lists after two or three uses.
 */
class NextWords(english: InputStream, norwegian: InputStream) {
    private val models = listOf(
        HashMap<String, List<Pair<String, Float>>>(80000),   // English
        HashMap<String, List<Pair<String, Float>>>(20000)    // Norwegian
    )
    private val learned = HashMap<String, HashMap<String, Int>>()   // "a" or "a b" -> next word -> uses
    private var entries = 0

    init {
        for ((lang, input) in listOf(english, norwegian).withIndex()) {
            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val parts = line.substring(tab + 1).split(' ')
                    val list = ArrayList<Pair<String, Float>>(parts.size / 2)
                    var i = 0
                    while (i + 1 < parts.size) {
                        parts[i + 1].toFloatOrNull()?.let { list += parts[i] to it }
                        i += 2
                    }
                    models[lang][line.substring(0, tab)] = list
                }
            }
        }
    }

    /**
     * How likely each word is to come next after [prev2] [prev1] (lower case, "<s>" = sentence
     * start). Three-word phrases count fully, two-word phrases 40 %, your own phrases most.
     */
    fun scores(prev2: String?, prev1: String?, norwegian: Boolean): Map<String, Float> {
        val out = HashMap<String, Float>()
        if (prev1 == null) return out
        val m = models[if (norwegian) 1 else 0]
        val tri = if (prev2 != null) "$prev2 $prev1" else null
        if (tri != null) m[tri]?.forEach { (w, p) -> out[w] = (out[w] ?: 0f) + p }
        m[prev1]?.forEach { (w, p) -> out[w] = (out[w] ?: 0f) + 0.4f * p }
        if (tri != null) learned[tri]?.forEach { (w, c) -> out[w] = (out[w] ?: 0f) + 0.5f * c }
        learned[prev1]?.forEach { (w, c) -> out[w] = (out[w] ?: 0f) + 0.35f * c }
        out.remove("<s>")
        return out
    }

    fun suggest(prev2: String?, prev1: String?, limit: Int, norwegian: Boolean): List<String> =
        scores(prev2, prev1, norwegian).entries.sortedByDescending { it.value }.take(limit).map { it.key }

    fun learn(prev2: String?, prev1: String?, next: String) {
        if (prev1 == null || next.isEmpty()) return
        bump(prev1, next)
        if (prev2 != null) bump("$prev2 $prev1", next)
        if (entries > 8000) trim()
    }

    private fun bump(ctx: String, next: String) {
        val m = learned.getOrPut(ctx) { HashMap() }
        if (!m.containsKey(next)) entries++
        m[next] = (m[next] ?: 0) + 1
    }

    /** Drop phrases used only once when the store gets big. */
    private fun trim() {
        for (m in learned.values) m.entries.removeIf { it.value <= 1 }
        learned.entries.removeIf { it.value.isEmpty() }
        entries = learned.values.sumOf { it.size }
    }

    fun save(): String {
        val sb = StringBuilder()
        for ((ctx, m) in learned) for ((w, c) in m) sb.append(ctx).append('\t').append(w).append('\t').append(c).append('\n')
        return sb.toString()
    }

    fun load(s: String) {
        for (line in s.split('\n')) {
            val t = line.split('\t')
            if (t.size == 3) {
                val c = t[2].toIntOrNull() ?: continue
                learned.getOrPut(t[0]) { HashMap() }[t[1]] = c
                entries++
            } else {
                // older format: "word next count"
                val p = line.split(' ')
                if (p.size != 3) continue
                val c = p[2].toIntOrNull() ?: continue
                learned.getOrPut(p[0]) { HashMap() }[p[1]] = c
                entries++
            }
        }
    }

    /** How strongly the words before the cursor re-rank each kind of guess (tuned on held-out text). */
    object Weights {
        var complete = 2.0f
        var swipe = 1.0f
        var correct = 0.6f
    }

    companion object {
        private val TOKEN = Regex("\\p{L}+(?:'\\p{L}+)?|[.!?\\n]")

        /**
         * The two words before the end of [text], lower case: (word before last, last word).
         * "<s>" stands for a sentence start, so "Hi. How" gives ("<s>", "how").
         */
        fun context(text: String): Pair<String?, String?> {
            val window = text.takeLast(160)
            val toks = TOKEN.findAll(window).map { it.value }.toList()
            val words = ArrayList<String>(2)
            var boundary = false
            for (t in toks.asReversed()) {
                if (t.length == 1 && t[0] in ".!?\n") { boundary = true; break }
                words += t.lowercase()
                if (words.size == 2) break
            }
            if (words.size < 2 && text.length <= 160) boundary = true   // reached the start of the text
            return when (words.size) {
                0 -> if (boundary) "<s>" to "<s>" else null to null
                1 -> (if (boundary) "<s>" else null) to words[0]
                else -> words[1] to words[0]
            }
        }

        /** Extra rank for a word the context makes likely (0 when it doesn't). */
        fun bonus(scores: Map<String, Float>, word: String): Float {
            val p = scores[word] ?: return 0f
            return ln(1f + 40f * p)
        }
    }
}
