package no.mcdowall.hexswipe

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max

/**
 * Shape-and-location matcher (a light version of SHARK2, Zhai & Kristensson).
 *
 * Every dictionary word has an "ideal" path: the line through its key centres.
 * A finger path is resampled to N points and compared with each candidate:
 *  - location distance: mean gap between matching points (key units)
 *  - shape distance: same, after centring and scaling both paths
 * Score = Gaussian likelihood of both distances + word frequency.
 * Parameters were tuned by simulation on this exact hex layout.
 */
class SwipeDecoder(private val lex: Lexicon, private val keyPos: Map<Char, Pair<Float, Float>>) {

    private class Entry(
        val lexIndex: Int,
        val loc: FloatArray,      // resampled template, x0 y0 x1 y1 ...
        val length: Float,
        val fx: Float, val fy: Float,
        val lx: Float, val ly: Float
    )

    private val entries = ArrayList<Entry>(80000)

    init {
        for (i in lex.words.indices) add(i)
    }

    /** Make lexicon word [i] swipeable. */
    fun add(i: Int) {
        val word = lex.words[i]
        val pts = ArrayList<Float>()
        for (c in word) {
            val p = keyPos[c] ?: continue          // skip apostrophes etc.
            val n = pts.size
            if (n >= 2 && pts[n - 2] == p.first && pts[n - 1] == p.second) continue
            pts += p.first; pts += p.second
        }
        if (pts.size < 4) return                    // needs at least two different keys
        val raw = pts.toFloatArray()
        entries += Entry(i, resample(raw), pathLength(raw), raw[0], raw[1], raw[raw.size - 2], raw[raw.size - 1])
    }

    /** [path] is x0 y0 x1 y1 ... in key units. Returns best words first. */
    fun decode(
        path: FloatArray, limit: Int = 4, lang: Int = Lexicon.EN or Lexicon.NO,
        context: Map<String, Float> = emptyMap(), weight: Float = 0f
    ): List<String> {
        if (path.size < 4) return emptyList()
        val g = resample(path)
        val gs = normalise(g)
        val gl = pathLength(path)
        val sx = path[0]; val sy = path[1]
        val ex = path[path.size - 2]; val ey = path[path.size - 1]

        val best = ArrayList<Pair<Float, Int>>()
        for (k in 0 until entries.size) {
            val e = entries[k]
            if (hypot(e.fx - sx, e.fy - sy) > END_RADIUS) continue
            if (hypot(e.lx - ex, e.ly - ey) > END_RADIUS) continue
            if (abs(e.length - gl) > max(1.5f, 0.5f * gl)) continue
            val loc = meanDist(g, e.loc)
            val shp = meanDist(gs, normalise(e.loc))
            val score = -(loc * loc) / (2 * SIGMA_LOC * SIGMA_LOC) -
                (shp * shp) / (2 * SIGMA_SHAPE * SIGMA_SHAPE) +
                BETA * lex.score(e.lexIndex) * LN10
            best += score to e.lexIndex
        }
        best.sortByDescending { it.first }
        // the words before the cursor re-rank the closest shapes ("for"/"før" after "takk")
        if (weight > 0f && context.isNotEmpty() && best.size > 1) {
            val top = best.take(25).map { (s, i) -> (s + weight * NextWords.bonus(context, lex.words[i])) to i }
                .sortedByDescending { it.first }
            for (k in top.indices) best[k] = top[k]
        }
        val out = ArrayList<String>()
        for ((k, pair) in best.withIndex()) {
            val w = lex.words[pair.second]
            // the top word may be from either language; alternatives come from the active one
            if (k > 0 && !lex.inLang(pair.second, lang)) continue
            if (w !in out) out += w
            if (out.size >= limit) break
        }
        return out
    }

    companion object {
        const val N = 32
        const val SIGMA_LOC = 0.30f
        const val SIGMA_SHAPE = 0.35f
        const val BETA = 0.30f
        const val END_RADIUS = 1.0f
        private val LN10 = ln(10f)

        fun pathLength(p: FloatArray): Float {
            var d = 0f
            var i = 2
            while (i < p.size) { d += hypot(p[i] - p[i - 2], p[i + 1] - p[i - 1]); i += 2 }
            return d
        }

        /** Resample a polyline to N evenly spaced points. */
        fun resample(p: FloatArray): FloatArray {
            val out = FloatArray(N * 2)
            val m = p.size / 2
            val cum = FloatArray(m)
            for (i in 1 until m) cum[i] = cum[i - 1] + hypot(p[2 * i] - p[2 * i - 2], p[2 * i + 1] - p[2 * i - 1])
            val total = cum[m - 1]
            if (m == 1 || total < 1e-6f) {
                for (i in 0 until N) { out[2 * i] = p[0]; out[2 * i + 1] = p[1] }
                return out
            }
            var j = 0
            for (i in 0 until N) {
                val t = total * i / (N - 1)
                while (j < m - 2 && cum[j + 1] < t) j++
                val seg = cum[j + 1] - cum[j]
                val f = if (seg < 1e-9f) 0f else (t - cum[j]) / seg
                out[2 * i] = p[2 * j] + f * (p[2 * j + 2] - p[2 * j])
                out[2 * i + 1] = p[2 * j + 1] + f * (p[2 * j + 3] - p[2 * j + 1])
            }
            return out
        }

        fun normalise(p: FloatArray): FloatArray {
            var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            var cx = 0f; var cy = 0f
            for (i in 0 until N) {
                val x = p[2 * i]; val y = p[2 * i + 1]
                cx += x; cy += y
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            cx /= N; cy /= N
            val s = max(max(maxX - minX, maxY - minY), 1e-3f)
            val out = FloatArray(N * 2)
            for (i in 0 until N) {
                out[2 * i] = (p[2 * i] - cx) / s
                out[2 * i + 1] = (p[2 * i + 1] - cy) / s
            }
            return out
        }

        private fun meanDist(a: FloatArray, b: FloatArray): Float {
            var d = 0f
            for (i in 0 until N) d += hypot(a[2 * i] - b[2 * i], a[2 * i + 1] - b[2 * i + 1])
            return d / N
        }
    }
}
