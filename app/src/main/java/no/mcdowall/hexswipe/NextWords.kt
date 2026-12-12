package no.mcdowall.hexswipe

import java.io.InputStream

/**
 * Next-word suggestions after a space.
 * Starts from common English and Norwegian word pairs; every pair you type is
 * learned and outranks the starter lists.
 */
class NextWords(english: InputStream, norwegian: InputStream) {
    private val starter = listOf(
        HashMap<String, MutableList<Pair<String, Float>>>(),   // English
        HashMap<String, MutableList<Pair<String, Float>>>()    // Norwegian
    )
    private val learned = HashMap<String, HashMap<String, Int>>()
    private var pairs = 0
    var changes = 0
        private set

    init {
        for ((lang, seed) in listOf(english, norwegian).withIndex()) seed.bufferedReader().useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                val sp = line.indexOf(' ')
                if (tab <= 0 || sp <= 0 || sp > tab) continue
                val weight = line.substring(tab + 1).toFloatOrNull() ?: continue
                starter[lang].getOrPut(line.substring(0, sp)) { ArrayList() } += line.substring(sp + 1, tab) to weight / 10f
            }
        }
    }

    /** The active language's starter pairs rank above the other language's. */
    fun suggest(prev: String, limit: Int, norwegianFirst: Boolean): List<String> {
        val scores = HashMap<String, Float>()
        val first = if (norwegianFirst) 1 else 0
        for (lang in 0..1) {
            val bonus = if (lang == first) 0.5f else 0f
            starter[lang][prev]?.forEach { (w, s) -> scores[w] = maxOf(scores[w] ?: 0f, s + bonus) }  // 0..1.5
        }
        learned[prev]?.forEach { (w, c) -> scores[w] = (scores[w] ?: 0f) + 1.5f + c } // yours win
        return scores.entries.sortedByDescending { it.value }.take(limit).map { it.key }
    }

    fun learn(prev: String, next: String) {
        val m = learned.getOrPut(prev) { HashMap() }
        if (!m.containsKey(next)) pairs++
        m[next] = (m[next] ?: 0) + 1
        changes++
        if (pairs > 4000) trim()
    }

    /** Drop pairs used only once when the store gets big. */
    private fun trim() {
        for (m in learned.values) m.entries.removeIf { it.value <= 1 }
        learned.entries.removeIf { it.value.isEmpty() }
        pairs = learned.values.sumOf { it.size }
    }

    fun save(): String {
        changes = 0
        val sb = StringBuilder()
        for ((a, m) in learned) for ((b, c) in m) sb.append(a).append(' ').append(b).append(' ').append(c).append('\n')
        return sb.toString()
    }

    fun load(s: String) {
        for (line in s.split('\n')) {
            val p = line.split(' ')
            if (p.size != 3) continue
            val c = p[2].toIntOrNull() ?: continue
            learned.getOrPut(p[0]) { HashMap() }[p[1]] = c
            pairs++
        }
    }
}
