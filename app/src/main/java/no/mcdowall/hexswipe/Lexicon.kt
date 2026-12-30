package no.mcdowall.hexswipe

import java.io.InputStream
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Word list, most common first. Holds both languages merged; the active
 * language ranks a little higher. [boost] adds what has been learned from use.
 */
class Lexicon(entries: List<Triple<String, Float, Int>>) {
    val words = ArrayList<String>(80000)
    val zipf = ArrayList<Float>(80000)          // Zipf frequency, ~1 (rare) to ~8 (very common)
    private val langs = ArrayList<Int>(80000)   // EN and/or NO bits
    val boost = HashMap<String, Float>()        // extra rank from your own use
    private val index = HashMap<String, Int>(120000)

    init {
        for ((w, z, l) in entries) add(w, z, l)
    }

    /** Adds a word; returns its index, or -1 if it was already there. Your own words count as both languages. */
    fun add(w: String, z: Float, lang: Int = EN or NO): Int {
        if (index.containsKey(w)) return -1
        index[w] = words.size
        words += w
        zipf += z
        langs += lang
        return words.size - 1
    }

    fun inLang(i: Int, lang: Int) = (langs[i] and lang) != 0

    fun contains(w: String) = index.containsKey(w)
    fun indexOf(w: String): Int = index[w] ?: -1
    fun zipfOf(w: String): Float? = index[w]?.let { score(it) }
    fun score(i: Int): Float = zipf[i] + (boost[words[i]] ?: 0f)

    /** Most likely [lang] words starting with [prefix] (lower case), excluding the prefix itself. */
    fun completions(
        prefix: String, limit: Int, lang: Int,
        context: Map<String, Float> = emptyMap(), weight: Float = 0f
    ): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val found = LinkedHashSet<Int>()
        for (i in 0 until words.size) {
            val w = words[i]
            if (w.length > prefix.length && w.startsWith(prefix) && inLang(i, lang)) {
                found += i
                if (found.size >= 60) break
            }
        }
        // words the sentence so far makes likely, even if they are rarer overall
        for (w in context.keys) {
            if (w.length > prefix.length && w.startsWith(prefix)) {
                val i = indexOf(w)
                if (i >= 0 && inLang(i, lang)) found += i
            }
        }
        return found.sortedByDescending { score(it) + weight * NextWords.bonus(context, words[it]) }
            .take(limit).map { words[it] }
    }

    companion object {
        const val EN = 1
        const val NO = 2

        fun read(input: InputStream): List<Pair<String, Float>> {
            val out = ArrayList<Pair<String, Float>>(40000)
            input.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val z = line.substring(tab + 1).toFloatOrNull() ?: continue
                    out += line.substring(0, tab) to z
                }
            }
            return out
        }

        /**
         * Both languages in one list; words from [other] rank [penalty] lower.
         * Each word is tagged with its language(s). Word lists borrow from each other
         * ("the" turns up in Norwegian text), so a word only counts for a language
         * if it isn't far more common in the other one.
         */
        fun merge(
            primary: List<Pair<String, Float>>, primaryLang: Int,
            other: List<Pair<String, Float>>, otherLang: Int,
            penalty: Float = 0.6f
        ): List<Triple<String, Float, Int>> {
            val zp = HashMap<String, Float>(60000)
            val zo = HashMap<String, Float>(60000)
            for ((w, f) in primary) if (!zp.containsKey(w)) zp[w] = f
            for ((w, f) in other) if (!zo.containsKey(w)) zo[w] = f
            val out = ArrayList<Triple<String, Float, Int>>(zp.size + zo.size)
            for (w in zp.keys + zo.keys) {
                val p = zp[w]
                val o = zo[w]
                var lang = 0
                if (p != null && (o == null || p > o - 1f)) lang = lang or primaryLang
                if (o != null && (p == null || o > p - 1f)) lang = lang or otherLang
                val z = maxOf(p ?: -99f, (o ?: -99f) - penalty)
                out += Triple(w, z, lang)
            }
            out.sortByDescending { it.second }
            return out
        }
    }
}

/**
 * Picks the most likely intended word for a typed word that isn't in the dictionary.
 *
 * Cost = weighted edit distance from typed to candidate, where hitting a
 * neighbouring hex key is a cheap mistake and a far-away key is an expensive one.
 * Score = -2 * cost + 0.5 * word frequency; the best score within the cost limit wins.
 */
class Corrector(private val lex: Lexicon, private val keyPos: Map<Char, Pair<Float, Float>>) {

    /**
     * Returns a better word, or null to leave [typed] (lower case) alone.
     * Words in the list are only changed when they look like a known slip:
     * a missing apostrophe (dont -> don't) or a rare spelling close to a far
     * more common word (teh -> the, recieve -> receive).
     */
    fun correct(
        typed: String, lang: Int = Lexicon.EN or Lexicon.NO,
        context: Map<String, Float> = emptyMap(), weight: Float = 0f
    ): String? {
        val typedZipf = lex.zipfOf(typed)
        val n = typed.length
        val limit = when {
            n <= 2 -> 0.3f
            n == 3 -> 0.6f
            n <= 6 -> 1.0f
            else -> 1.6f
        }
        var best: String? = null
        var bestScore = -Float.MAX_VALUE
        var bestZipf = 0f
        val count = lex.words.size
        for (i in 0 until count) {
            val w = lex.words[i]
            if (abs(w.length - n) > 2 || w == typed || !lex.inLang(i, lang)) continue
            val c = cost(typed, w, limit)
            if (c > limit) continue
            val z = lex.score(i)
            val score = -2f * c + 0.5f * z + weight * NextWords.bonus(context, w)
            if (score > bestScore) { bestScore = score; best = w; bestZipf = z }
        }
        if (best == null || typedZipf == null) return best
        val apostropheOnly = best.replace("'", "") == typed
        return when {
            apostropheOnly && bestZipf - typedZipf >= 1.0f -> best
            !apostropheOnly && typedZipf < 3.5f && bestZipf - typedZipf >= 2.0f -> best
            else -> null
        }
    }

    /** Up to [n] likely words for [typed] (lower case), best first – for the word-by-word review. */
    fun alternatives(typed: String, lang: Int, n: Int): List<String> {
        val len = typed.length
        val limit = if (len <= 3) 1.0f else if (len <= 6) 1.5f else 2.0f
        val found = ArrayList<Pair<String, Float>>()
        for (i in 0 until lex.words.size) {
            val w = lex.words[i]
            if (abs(w.length - len) > 2 || w == typed || !lex.inLang(i, lang)) continue
            val c = cost(typed, w, limit)
            if (c > limit) continue
            found += w to (-2f * c + 0.5f * lex.score(i))
        }
        return found.sortedByDescending { it.second }.take(n).map { it.first }
    }

    private fun sub(a: Char, b: Char): Float {
        if (a == b) return 0f
        val pa = keyPos[a] ?: return 1f
        val pb = keyPos[b] ?: return 1f
        val d = hypot(pa.first - pb.first, pa.second - pb.second)
        return when {
            d < 0.01f -> 0.2f      // same key: o/ø, a/å/æ
            d < 1.05f -> 0.5f      // neighbouring key
            else -> 1f
        }
    }

    /** Weighted Damerau-Levenshtein (adjacent swaps), stopping early once over [limit]. */
    fun cost(t: String, w: String, limit: Float): Float {
        val n = t.length
        val m = w.length
        var prev2 = FloatArray(m + 1)
        var prev = FloatArray(m + 1)
        var cur = FloatArray(m + 1)
        for (j in 1..m) prev[j] = prev[j - 1] + insCost(w, j - 1)
        var prevRowMin = 0f
        for (i in 1..n) {
            cur[0] = prev[0] + delCost(t, i - 1)
            var rowMin = cur[0]
            for (j in 1..m) {
                var v = min(
                    prev[j - 1] + sub(t[i - 1], w[j - 1]),
                    min(prev[j] + delCost(t, i - 1), cur[j - 1] + insCost(w, j - 1))
                )
                if (i > 1 && j > 1 && t[i - 1] == w[j - 2] && t[i - 2] == w[j - 1] && t[i - 1] != t[i - 2]) {
                    v = min(v, prev2[j - 2] + 0.6f)
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            // a swap can still reach back two rows, so stop only when both rows are over
            if (rowMin > limit && prevRowMin > limit) return Float.MAX_VALUE
            prevRowMin = rowMin
            val tmp = prev2; prev2 = prev; prev = cur; cur = tmp
        }
        return prev[m]
    }

    // a missed character in the typed word
    private fun insCost(w: String, j: Int): Float = when {
        w[j] == '\'' -> 0.2f                     // dont -> don't
        j > 0 && w[j] == w[j - 1] -> 0.5f        // missed double letter
        else -> 1f
    }

    // an extra character in the typed word
    private fun delCost(t: String, i: Int): Float =
        if (i > 0 && t[i] == t[i - 1]) 0.5f else 1f
}
