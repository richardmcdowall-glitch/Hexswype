package no.mcdowall.hexswipe

/**
 * One possible mistake in a text: characters [start, end), a short reason, and the
 * replacement for that span (null = nothing to suggest; "" = delete it).
 */
data class Issue(val start: Int, val end: Int, val what: String, val fix: String?, val word: String? = null)

/**
 * On-device proofreading for English and Norwegian: unknown words and likely typos,
 * doubled words, common mix-ups, spacing and punctuation slips, missing capitals,
 * and unclosed brackets or quotes. Rules are tuned to flag only likely mistakes.
 */
class Proofreader(
    private val lex: Lexicon,
    private val corrector: Corrector,
    private val known: (String) -> Boolean      // your own words
) {
    private class Rule(val re: Regex, val group: Int, val fix: String, val what: String)

    // (?U) makes \b treat æ ø å as letters
    private fun ci(p: String) = Regex("(?U)$p", RegexOption.IGNORE_CASE)

    private val english = listOf(
        Rule(ci("\\b(your)\\s+(welcome|not|going|right|wrong|so|very|being|doing|kidding|sure)\\b"), 1, "you're", "your → you're"),
        Rule(ci("\\b(its)\\s+(a|been|not|going|very|so|too|just|ok|okay|fine|time|about|getting|raining|over)\\b"), 1, "it's", "its → it's"),
        Rule(ci("\\b(it's)\\s+(own)\\b"), 1, "its", "it's → its"),
        Rule(ci("\\b(?:more|less|better|worse|rather|bigger|smaller|faster|slower|older|younger|larger|higher|lower|longer|shorter|easier|harder|other)\\s+(then)\\b"), 1, "than", "then → than"),
        Rule(ci("\\b(there)\\s+(own|car|cars|house|home|kids|children|friends|family|parents|job|names?)\\b"), 1, "their", "there → their"),
        Rule(ci("\\b(their|they're)\\s+(is|are|was|were)\\b"), 1, "there", "→ there"),
        Rule(ci("\\b(?:could|would|should|must|might)\\s+(of)\\b"), 1, "have", "of → have"),
        Rule(ci("\\b(?:turn|switch|take|log|sign|kick|drop|show)\\s+(of)\\b"), 1, "off", "of → off"),
        Rule(ci("\\b(loose)\\s+(weight|my|your|his|her|the)\\b"), 1, "lose", "loose → lose"),
        Rule(ci("\\b(alot)\\b"), 1, "a lot", "alot → a lot")
    )

    private val norwegian = listOf(
        Rule(ci("\\b(?:prøve|prøver|prøvde|begynne|begynner|begynte|slutte|slutter|sluttet|glemme|glemte|huske|husk|husket|pleier|pleide|klarer|klarte|liker|likte|elsker|hater|ønsker|håper|for|uten|ved)\\s+(og)\\s+(?:\\p{L}+e|gå|stå|forstå|se|ha|få|bo|nå|slå|tro|bli|si|ta)\\b"), 1, "å", "og → å"),
        Rule(ci("\\b(imorgen|igår|idag|ikveld|ifjor)\\b"), 1, "", "skrives i to ord"),
        Rule(ci("\\b(?:til|med|for|av|om|hos|fra|mot|etter|blant)\\s+(de)\\b(?!\\s+(?:som|andre|fleste|to|tre|fire|nye|gamle|beste|store|små|siste|første|neste|samme|her|der))"), 1, "dem", "de → dem"),
        Rule(Regex("(?U)(?:^|[.!?]\\s+)(Dem|dem)\\s+(?:er|har|kan|skal|vil|var|hadde|må|blir|kommer|sier)\\b"), 1, "De", "dem → de"),
        Rule(ci("\\b(når)\\s+(?:jeg|du|han|hun|vi|de|det|man)\\s+(?:var|hadde|kom|gikk|bodde|fikk|ble|traff|flyttet)\\b"), 1, "da", "når → da (past)")
    )

    private val wordRe = Regex("\\p{L}+(?:'\\p{L}+)*")

    fun check(text: String, norwegian: Boolean): List<Issue> {
        val out = ArrayList<Issue>()
        val lang = if (norwegian) Lexicon.NO else Lexicon.EN
        val hasCapitals = text.any { it.isUpperCase() }

        // words: unknown words and likely typos
        for (m in wordRe.findAll(text)) {
            val w = m.value
            if (inLinkOrAddress(text, m.range.first, m.range.last)) continue
            if (w.length > 1 && w.all { !it.isLetter() || it.isUpperCase() }) continue     // HSØ, NAV
            if (w.drop(1).any { it.isUpperCase() }) continue                              // iPhone
            val lower = w.lowercase()
            if (known(lower)) continue
            val start = sentenceStart(text, m.range.first)
            if (w[0].isUpperCase() && !start) continue                                    // a name
            if (w.length == 1) continue
            if (lex.contains(lower)) {
                corrector.correct(lower, lang)?.let { out += Issue(m.range.first, m.range.last + 1, "Possible typo", matchCase(it, w), lower) }
            } else {
                val fix = corrector.correct(lower, lang)?.let { matchCase(it, w) }
                out += Issue(m.range.first, m.range.last + 1, "Unknown word", fix, lower)
            }
        }

        // the same word twice
        for (m in Regex("(?U)\\b(\\p{L}+)(\\s+)(\\1)\\b", RegexOption.IGNORE_CASE).findAll(text)) {
            val w = m.groupValues[1].lowercase()
            if (w == "had" || w == "that") continue
            val g2 = m.groups[2]!!.range
            out += Issue(g2.first, m.range.last + 1, "Repeated word", "")
        }

        // common mix-ups
        for (r in if (norwegian) this.norwegian else english) {
            for (m in r.re.findAll(text)) {
                val g = m.groups[r.group] ?: continue
                val fix = if (r.fix.isEmpty()) "i " + g.value.substring(1).lowercase() else r.fix
                out += Issue(g.range.first, g.range.last + 1, r.what, matchCase(fix, g.value))
            }
        }

        // spacing and punctuation
        for (m in Regex("[ \\t]+(?=[,.!?;:](?![)(DPp/\\\\-]))").findAll(text)) {
            if (m.range.first == 0 || text[m.range.first - 1] == '\n') continue
            out += Issue(m.range.first, m.range.last + 1, "Space before punctuation", "")
        }
        for (m in Regex("(?<=\\p{L})([,;])(?=\\p{L})").findAll(text)) {
            if (inLinkOrAddress(text, m.range.first, m.range.last)) continue
            out += Issue(m.range.first, m.range.last + 1, "Space after ${m.value}", m.value + " ")
        }
        for (m in Regex("(?<=\\p{Ll}{2})([.!?])(?=\\p{Lu})").findAll(text)) {
            if (inLinkOrAddress(text, m.range.first, m.range.last)) continue
            out += Issue(m.range.first, m.range.last + 1, "Space after ${m.value}", m.value + " ")
        }
        for (m in Regex("([!?,;:])\\1+|(?<!\\.)\\.\\.(?!\\.)").findAll(text)) {
            out += Issue(m.range.first, m.range.last + 1, "Repeated punctuation", m.value.take(1))
        }
        for (m in Regex("(?<=\\S) {2,}(?=\\S)").findAll(text)) {
            out += Issue(m.range.first, m.range.last + 1, "Double space", " ")
        }

        // capitals (skipped for texts written all in lower case on purpose)
        if (hasCapitals) {
            for (m in Regex("(?:^|[.!?][ \\t]+|\\n[ \\t]*)(\\p{Ll})").findAll(text)) {
                val g = m.groups[1]!!.range
                if (inLinkOrAddress(text, g.first, g.first)) continue
                out += Issue(g.first, g.last + 1, "Capital letter", text[g.first].uppercase())
            }
        }
        if (!norwegian) {
            for (m in Regex("(?U)\\bi(?='(?:m|ll|ve|d)\\b|\\b)").findAll(text)) {
                if (m.range.first > 0 && text[m.range.first - 1] in "'-") continue
                out += Issue(m.range.first, m.range.first + 1, "Capital I", "I")
            }
        }

        // brackets and quotes
        val opens = text.count { it == '(' }
        val closes = text.count { it == ')' }
        if (opens > closes) out += Issue(text.length, text.length, "Unclosed (", ")")
        if (text.count { it == '"' } % 2 == 1) {
            val q = text.lastIndexOf('"')
            out += Issue(q, q + 1, "Unpaired quote", null)
        }

        // in text order, one issue per spot
        out.sortWith(compareBy<Issue> { it.start }.thenBy { it.end })
        val kept = ArrayList<Issue>()
        for (i in out) if (kept.isEmpty() || i.start >= kept.last().end && !(i.start == kept.last().start)) kept += i
        return kept
    }

    private fun sentenceStart(text: String, at: Int): Boolean {
        var i = at - 1
        while (i >= 0 && (text[i] == ' ' || text[i] == '\t' || text[i] == '"' || text[i] == '(')) i--
        return i < 0 || text[i] in ".!?\n"
    }

    /** Inside a web address, e-mail address or @handle: leave it alone. */
    private fun inLinkOrAddress(text: String, from: Int, to: Int): Boolean {
        var a = from
        var b = to
        while (a > 0 && !text[a - 1].isWhitespace()) a--
        while (b < text.length - 1 && !text[b + 1].isWhitespace()) b++
        val chunk = text.substring(a, b + 1)
        return chunk.contains('@') || chunk.contains("://") || chunk.startsWith("www.") ||
            Regex("\\.[a-z]{2,4}(/|$)").containsMatchIn(chunk)      // site.no, mail.com/…
    }

    private fun matchCase(fix: String, like: String): String =
        if (like.isNotEmpty() && like[0].isUpperCase() && fix.isNotEmpty()) fix.replaceFirstChar { it.uppercaseChar() } else fix
}
