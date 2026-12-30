package no.mcdowall.hexswipe

import kotlin.math.sqrt

/** Kinds of key on the hex grid. */
enum class KType {
    LETTER,      // a-z, æøå. Hold = number (if any).
    CHAR,        // symbol on the 123 page. Hold = alt symbol (if any).
    SPACE,
    SHIFT,
    DELETE,
    ENTER,
    SPLIT,       // two halves: tap top half = top, bottom half = bottom, hold = hold
    CALC,        // letters page: opens the floating calculator
    MODE,        // letters page: taps cycle & ( ), hold = symbol page
    MODE2,       // symbol pages: top half = other symbol page, bottom half = ABC
    ABC,         // back to letters
    SETTINGS,    // top-left edge: quick settings panel
    WORDS        // top-right edge: My words (learned words, My details) in the app
}

/**
 * One key. Positions are in "key units": the distance between two neighbouring
 * key centres in a row is 1.0, so the whole grid is 7 units wide.
 */
data class Key(
    val type: KType,
    val label: String,
    val cx: Float,
    val cy: Float,
    val hold: String? = null,
    val top: String? = null,
    val bottom: String? = null,
    val edge: Boolean = false,  // small half-key in an edge gap
    val alts: List<String> = emptyList()  // extra hold options -> hold opens a chooser
)

/**
 * The Typewise honeycomb. Pointy-top hexagons, 5 rows.
 * Rows 0, 2, 4 have 6 keys shifted half a key right; rows 1 and 3 have 7 keys.
 */
object HexLayout {
    val ROW = sqrt(3f) / 2f          // vertical distance between rows
    val R = 1f / sqrt(3f)            // hexagon centre-to-corner radius
    const val WIDTH = 7f
    val HEIGHT = 4 * ROW + 2 * R

    fun cy(row: Int) = R + row * ROW
    private fun offX(col: Int) = col + 1f      // rows 0, 2, 4
    private fun fullX(col: Int) = col + 0.5f   // rows 1, 3

    private fun letter(ch: String, x: Float, row: Int, hold: String? = null, vararg more: String) =
        Key(KType.LETTER, ch, x, cy(row), hold = hold, alts = more.toList())

    /**
     * Letter page. Hold a key for the small character shown on it:
     * ø on o, å/æ on a; other letters hold for their capital. Quick taps on o and a cycle letter, double, hold characters.
     */
    fun letters(): List<Key> {
        val k = mutableListOf<Key>()
        // Row 0: w e t y i o
        k += letter("w", offX(0), 0)
        k += letter("e", offX(1), 0)
        k += letter("t", offX(2), 0)
        k += letter("y", offX(3), 0)
        k += letter("i", offX(4), 0)
        k += letter("o", offX(5), 0, "ø")
        corners(k)
        // Row 1: q a r g u l p
        k += letter("q", fullX(0), 1)
        k += letter("a", fullX(1), 1, "å", "æ")
        k += letter("r", fullX(2), 1)
        k += letter("g", fullX(3), 1)
        k += letter("u", fullX(4), 1)
        k += letter("l", fullX(5), 1)
        k += letter("p", fullX(6), 1)
        // Row 2: [&@:] [🧮] f h [↔ space] [()"]   + shift / delete in the edge gaps
        k += Key(KType.CHAR, AT_CYCLE_KEY, offX(0), cy(2), hold = "\"\"")   // taps: @ then :, hold: "" pair
        k += Key(KType.CALC, "calc", offX(1), cy(2))                    // floating calculator
        k += letter("f", offX(2), 2)
        k += letter("h", offX(3), 2)
        k += Key(KType.SPACE, "", offX(4), cy(2))
        k += Key(KType.MODE, BRACKET_KEY, offX(5), cy(2), hold = "#€")   // taps: & then ( then ); hold: symbol page
        k += Key(KType.SHIFT, "⇧", 0.25f, cy(2), edge = true)
        k += Key(KType.DELETE, "⌫", 6.75f, cy(2), edge = true)
        // Row 3: z s d n m j k
        k += letter("z", fullX(0), 3)
        k += letter("s", fullX(1), 3)
        k += letter("d", fullX(2), 3)
        k += letter("n", fullX(3), 3)
        k += letter("m", fullX(4), 3)
        k += letter("j", fullX(5), 3)
        k += letter("k", fullX(6), 3)
        // Row 4: x c v b [, . ? !] [enter]
        k += letter("x", offX(0), 4)
        k += letter("c", offX(1), 4)
        k += letter("v", offX(2), 4)
        k += letter("b", offX(3), 4)
        k += punctKey()
        k += Key(KType.ENTER, "⏎", offX(5), cy(4))
        return k
    }

    private fun ch(s: String, x: Float, row: Int, hold: String? = null) = Key(KType.CHAR, s, x, cy(row), hold = hold)

    /** Two-half key: tap the top or bottom half, hold for [hold]. */
    private fun split(top: String, bottom: String, x: Float, row: Int, hold: String? = null) =
        Key(KType.SPLIT, bottom, x, cy(row), hold = hold, top = top, bottom = bottom)

    /** Punctuation key (left of Enter on every page): one tap . , two ? ; hold for ! or , (slide). */
    private fun punctKey() = Key(KType.CHAR, PUNCT_CYCLE_KEY, offX(4), cy(4), hold = "!", alts = listOf(","))

    const val PUNCT_CYCLE_KEY = ".?"

    /** ⚙ settings (top left) and 📖 My words (top right) in the edge gaps of the top row, like ⇧ and ⌫. */
    private fun corners(k: MutableList<Key>) {
        k += Key(KType.SETTINGS, "⚙", 0.25f, cy(0), edge = true)
        k += Key(KType.WORDS, "📖", 6.75f, cy(0), edge = true)
    }

    /**
     * Hold ↔: the number pad drawn over the letter keys (label → what it types), phone order.
     * Keys not listed fade out (tapping one goes back to letters), apart from 🧮 (calculator), space (ABC), ⌫, ⏎ and punctuation.
     */
    val PAD = mapOf(
        "w" to "+", "e" to "1", "t" to "2", "y" to "3", "i" to "4", "o" to "−",     // 1 – 4
        "q" to "(", "a" to ")", "r" to "5", "g" to "6", "u" to "7", "l" to "×", "p" to "/",   // 5 – 7
        "@:" to "£€$", "f" to "8", "h" to "9",          // 8 9   ("@:" is AT_CYCLE_KEY)
        "s" to "%", "d" to ".,", "n" to "0", "m" to "="   // 0
    )

    /** Hold 🧮 for Ctrl: these letters become shortcuts (id, symbol); the rest type as usual. */
    val CTRL = mapOf(
        "c" to ("copy" to "📋"), "x" to ("cut" to "✂️"), "v" to ("paste" to "📥"), "a" to ("selectall" to "▦"),
        "s" to ("search" to "🔍"), "t" to ("translate" to "🌐"),
        "h" to ("highlight" to "🖍️"), "k" to ("clips" to "🗂️"), "u" to ("case" to "🔠"), "e" to ("check" to "✓")
    )
    const val AT_CYCLE_KEY = "@:"
    const val BRACKET_KEY = "&()"

    /**
     * What quick taps on a key cycle through, or null for an ordinary key.
     * Letters with hold characters: letter, double letter, then the hold characters.
     */
    fun tapCycle(k: Key): List<String>? = when {
        k.label == PUNCT_CYCLE_KEY -> listOf(".", "?")
        k.label == AT_CYCLE_KEY -> listOf("@", ":")
        k.label == BRACKET_KEY -> listOf("&", "(", ")")
        k.type == KType.LETTER && k.hold != null ->
            listOf(k.label, k.label + k.label, k.hold) + k.alts
        else -> null
    }

    /** Middle row shared by both symbol pages: punctuation, spaces, page switch, shift gap, delete. */
    private fun symbolRow2(k: MutableList<Key>, a: Key, b: Key, pageKey: Key) {
        k += Key(KType.SPLIT, ".", offX(0), cy(2), hold = ":", top = ",", bottom = ".")
        k += Key(KType.SPACE, "", offX(1), cy(2))
        k += a
        k += b
        k += Key(KType.SPACE, "", offX(4), cy(2))
        k += pageKey
        k += Key(KType.SHIFT, "", 0.25f, cy(2), edge = true)   // inactive on symbol pages
        k += Key(KType.DELETE, "⌫", 6.75f, cy(2), edge = true)
    }

    /** 123 page, as on Typewise. */
    fun symbols(): List<Key> {
        val k = mutableListOf<Key>()
        corners(k)
        // Row 0: [~ ^] ! ? ; ' [> <]      (numbers come from the 🧮 pad)
        k += split("~", "^", offX(0), 0)
        listOf("!", "?", ";", "'").forEachIndexed { c, s -> k += ch(s, offX(c + 1), 0) }
        k += split(">", "<", offX(5), 0, "«")
        // Row 1: [€ $] [= +] 5 6 7 [[ (] [] )]
        k += split("€", "$", fullX(0), 1, "£")
        k += split("=", "+", fullX(1), 1, "·")
        listOf("\"", "«", "»").forEachIndexed { c, s -> k += ch(s, fullX(c + 2), 1) }
        k += split("[", "(", fullX(5), 1, "{")
        k += split("]", ")", fullX(6), 1, "}")
        // Row 2: punctuation, … ·
        symbolRow2(k, ch("…", offX(2), 2), ch("·", offX(3), 2),
            Key(KType.MODE2, "ABC", offX(5), cy(2), top = "¥?±", bottom = "ABC"))
        // Row 3: [° §] [— -] _ ¶ [` *] [| /] [¡ ¿]
        k += split("°", "§", fullX(0), 3)
        k += split("—", "-", fullX(1), 3)
        k += ch("_", fullX(2), 3)
        k += ch("¶", fullX(3), 3)
        k += split("`", "*", fullX(4), 3)
        k += split("|", "/", fullX(5), 3, "\\")
        k += split("¡", "¿", fullX(6), 3)
        // Row 4: & % @ # [¥?± / ABC] enter
        listOf("&", "%", "@", "#").forEachIndexed { c, s -> k += ch(s, offX(c), 4) }
        k += punctKey()
        k += Key(KType.ENTER, "⏎", offX(5), cy(4))
        return k
    }

    /** Second symbol page: maths and currency. */
    fun symbols2(): List<Key> {
        val k = mutableListOf<Key>()
        corners(k)
        // Row 0: maths
        listOf("±", "×", "÷", "≈", "≠", "√").forEachIndexed { c, s -> k += ch(s, offX(c), 0) }
        // Row 1: more maths
        listOf("≤", "≥", "∞", "π", "²", "³", "‰").forEachIndexed { c, s -> k += ch(s, fullX(c), 1) }
        // Row 2: punctuation, µ, …
        symbolRow2(k, ch("µ", offX(2), 2), ch("…", offX(3), 2),
            Key(KType.MODE2, "ABC", offX(5), cy(2), top = "123", bottom = "ABC"))
        // Row 3: currency
        listOf("£", "€", "$", "¥", "¢", "₹", "₿").forEachIndexed { c, s -> k += ch(s, fullX(c), 3) }
        // Row 4: © ® ™ •  [123 / ABC] enter
        listOf("©", "®", "™", "•").forEachIndexed { c, s -> k += ch(s, offX(c), 4) }
        k += punctKey()
        k += Key(KType.ENTER, "⏎", offX(5), cy(4))
        return k
    }

    /**
     * Which key is under (x, y)? Nearest centre on a hex lattice gives exactly
     * the hexagon cells. The edge half-keys only own their own gap.
     */
    fun hit(keys: List<Key>, x: Float, y: Float): Key? {
        if (y < -0.2f) return null
        val edges = keys.filter { it.edge }
        for (e in edges) {
            val inRow = y > e.cy - ROW / 2 && y < e.cy + ROW / 2
            val inGap = if (e.cx < 1f) x < 0.5f else x > WIDTH - 0.5f
            if (inRow && inGap) return e
        }
        var best: Key? = null
        var bd = Float.MAX_VALUE
        for (k in keys) {
            if (k.edge) continue
            val dx = k.cx - x
            val dy = k.cy - y
            val d = dx * dx + dy * dy
            if (d < bd) { bd = d; best = k }
        }
        return best
    }
}
