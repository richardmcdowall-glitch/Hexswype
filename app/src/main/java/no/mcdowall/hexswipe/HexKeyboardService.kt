package no.mcdowall.hexswipe

import android.Manifest
import android.app.SearchManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import java.util.concurrent.Executors
import kotlin.math.ln
import kotlin.math.min

class HexKeyboardService : InputMethodService(), KeyboardActions {

    private lateinit var view: HexKeyboardView
    private var norwegian = false          // active language: ranks first, sets voice language and "i" -> "I"
    private var symbols = false
    private var symbolPage2 = false
    private var emoji = false
    private var recentEmoji: List<String> = emptyList()
    private var shift = 0
    private var lastShiftTap = 0L
    private var lastSpace = 0L

    // swipe word currently shown as composing text (can still be swapped from the bar)
    private var composing: String? = null
    private var options: List<String> = emptyList()
    private var addedSpace = false
    private var restoreText: String? = null

    // one dictionary holding both languages, plus swipe decoder and corrector built on it
    private class LangData(val lex: Lexicon, val decoder: SwipeDecoder, val corrector: Corrector, val proof: Proofreader?)
    @Volatile private var data: LangData? = null
    private val loader = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // autocorrect + suggestions
    private var autocorrect = true
    private var fieldAllowsCorrection = true
    private var typedWord: String? = null                 // word the bar refers to ("" = next-word mode)
    private var typingOptions: List<String> = emptyList() // what each bar slot inserts
    private var lastCorrection: Triple<String, String, String>? = null  // typed, fixed, separator
    @Volatile private var generation = 0
    @Volatile private var fixCache: Pair<String, String?>? = null

    // learning
    private val learned = HashSet<String>()               // your own words: never corrected, swipeable
    private val usage = HashMap<String, Int>()            // how often you use each word
    private var nextWords: NextWords? = null
    private var lastWord: String? = null                  // previous word ("<s>" = sentence start), for learning phrases
    private var lastWord2: String? = null                 // the word before that
    private var unsaved = 0

    // smart punctuation: a space we can move after . , ! ? : ;
    private var spaceJustTyped = false


    // live delete drag
    private var dragBuffer: String? = null                // text before the cursor when the drag began
    private var dragDeleted = 0

    // clipboard history (last 10, skips anything marked sensitive)
    private val clips = ArrayList<String>()
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { captureClip() }

    // handwriting pad (hold Enter)
    private val hw = Handwriting()

    // voice typing
    private var recognizer: SpeechRecognizer? = null
    private var listening = false

    override fun onCreate() {
        super.onCreate()
        val p = prefs()
        norwegian = p.getBoolean("norwegian", false)
        // older versions kept learned words per language
        learned.addAll(p.getStringSet("learned_all", null) ?: emptySet())
        learned.addAll(p.getStringSet("learned_en", null) ?: emptySet())
        learned.addAll(p.getStringSet("learned_no", null) ?: emptySet())
        if (p.contains("learned_en") || p.contains("learned_no")) {
            // fold the old per-language lists into one, so words removed in 📖 My words stay removed
            p.edit().putStringSet("learned_all", HashSet(learned)).remove("learned_en").remove("learned_no").apply()
        }
        for (item in (p.getString("usage", "") ?: "").split(';')) {
            val c = item.lastIndexOf(':')
            if (c > 0) item.substring(c + 1).toIntOrNull()?.let { usage[item.substring(0, c)] = it }
        }
        recentEmoji = (p.getString("recent_emoji", "") ?: "").split(" ").filter { it.isNotEmpty() }
        clips.addAll((p.getString("clips", "") ?: "").split('\u001E').filter { it.isNotEmpty() }.take(10))
        try { getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(clipListener) } catch (_: Exception) {}
        loadData()
        loader.execute {
            val nw = NextWords(assets.open("ngrams_en.txt"), assets.open("ngrams_nb.txt"))
            nw.load(prefs().getString("bigrams", "") ?: "")
            main.post { nextWords = nw }
        }
    }

    private fun prefs() = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)

    companion object {
        /** Everyday search words the Unicode names lack (English and Norwegian). */
        private val EMOJI_WORDS: Map<String, List<String>> = mapOf(
            "😂" to listOf("lol", "laugh", "latter", "le"), "🤣" to listOf("lol", "laugh", "latter", "rofl"),
            "😀" to listOf("smile", "happy", "smil", "glad"), "😊" to listOf("smile", "happy", "smil", "glad", "blush"),
            "🙂" to listOf("smile", "smil"), "😍" to listOf("love", "elsker", "forelsket"), "🥰" to listOf("love", "elsker"),
            "😘" to listOf("kiss", "kyss"), "😢" to listOf("sad", "cry", "trist", "gråte"), "😭" to listOf("sad", "cry", "trist", "gråte"),
            "😡" to listOf("angry", "sint"), "😠" to listOf("angry", "sint"), "🤔" to listOf("think", "hmm", "tenke"),
            "😴" to listOf("sleep", "tired", "sove", "trøtt"), "🥳" to listOf("party", "fest", "bursdag", "birthday"),
            "😎" to listOf("cool", "kul"), "🙄" to listOf("eyeroll", "himle"), "😉" to listOf("wink", "blunk"),
            "👍" to listOf("ok", "yes", "like", "ja", "bra", "tommel"), "👎" to listOf("no", "nei", "dislike", "tommel"),
            "👌" to listOf("ok", "perfect", "perfekt"), "🙏" to listOf("thanks", "please", "takk", "pray"),
            "👏" to listOf("clap", "bravo", "klapp"), "💪" to listOf("strong", "gym", "sterk"), "👋" to listOf("hi", "bye", "hei", "hade", "wave"),
            "❤️" to listOf("heart", "love", "hjerte", "elsker", "red", "rød"), "💔" to listOf("heart", "broken", "hjerte", "knust"),
            "🔥" to listOf("fire", "hot", "lit", "brann", "ild"), "✨" to listOf("sparkle", "glitter"), "💯" to listOf("hundred", "100"),
            "✅" to listOf("done", "check", "yes", "ferdig", "ja"), "❌" to listOf("no", "wrong", "nei", "feil"),
            "🐶" to listOf("dog", "hund", "valp"), "🐱" to listOf("cat", "katt"), "🎉" to listOf("party", "fest", "gratulerer", "congrats"),
            "☕" to listOf("coffee", "kaffe"), "🍺" to listOf("beer", "øl", "pils"), "🍷" to listOf("wine", "vin"),
            "☀️" to listOf("sun", "sol"), "🌧️" to listOf("rain", "regn"), "❄️" to listOf("snow", "snø", "cold", "kald"),
            "🚲" to listOf("bike", "sykkel", "cycle"), "🚗" to listOf("car", "bil"), "🏠" to listOf("home", "house", "hjem", "hus"),
            "🎂" to listOf("birthday", "cake", "bursdag", "kake"), "🎄" to listOf("christmas", "jul", "tree", "juletre")
        )
    }

    // My words, edited in the app (📖): learned words and My details
    private var wordsRev = -1
    private var details: List<String> = emptyList()

    private fun reloadWordsIfChanged() {
        val p = prefs()
        val rev = p.getInt("words_rev", 0)
        if (rev == wordsRev) return
        val first = wordsRev < 0
        wordsRev = rev
        details = WordsActivity.DETAILS.mapNotNull { (key, _) -> p.getString(key, "")?.trim()?.takeIf { it.isNotEmpty() } }
        if (first) return                     // onCreate already loaded the learned words
        synchronized(learned) {
            learned.clear()
            learned.addAll(p.getStringSet("learned_all", null) ?: emptySet())
        }
        loadData()                            // rebuild so removed words are really gone
    }

    /** My details that start with what's being typed (2+ letters). */
    private fun detailsFor(word: String): List<String> {
        if (word.length < 2) return emptyList()
        return details.filter { it.length > word.length && it.startsWith(word, ignoreCase = true) }
    }

    private fun activeLang() = if (norwegian) Lexicon.NO else Lexicon.EN

    private fun boostFor(count: Int) = min(2f, 0.5f * (ln(1f + count) / ln(2f)))

    /** Build the merged dictionary in the background; the old one keeps working until it's ready. */
    private fun loadData() {
        val primaryNo = norwegian
        val learnedCopy = HashSet(learned)
        val usageCopy = HashMap(usage)
        loader.execute {
            val pos = HashMap<Char, Pair<Float, Float>>()
            for (k in HexLayout.letters()) if (k.type == KType.LETTER) pos[k.label[0]] = k.cx to k.cy
            // Norwegian letters live on hold, so a swipe passes over o / a for them.
            pos['ø'] = pos.getValue('o'); pos['å'] = pos.getValue('a'); pos['æ'] = pos.getValue('a')
            val en = assets.open("words_en.txt").use { Lexicon.read(it) }
            val no = assets.open("words_nb.txt").use { Lexicon.read(it) }
            val lex = Lexicon(
                if (primaryNo) Lexicon.merge(no, Lexicon.NO, en, Lexicon.EN)
                else Lexicon.merge(en, Lexicon.EN, no, Lexicon.NO)
            )
            for (w in learnedCopy) lex.add(w, 4.5f)
            for ((w, c) in usageCopy) lex.boost[w] = boostFor(c)
            val corrector = Corrector(lex, pos)
            val d = LangData(lex, SwipeDecoder(lex, pos), corrector,
                runCatching { Proofreader(lex, corrector) { w -> synchronized(learned) { w in learned } } }.getOrNull())
            main.post { if (norwegian == primaryNo) { data = d; fixCache = null } }
        }
    }

    /** Remember a word you kept (undo or picked your spelling): never corrected, can be swiped. */
    private fun learn(word: String) {
        if (word.isEmpty() || !learned.add(word)) return
        prefs().edit().putStringSet("learned_all", HashSet(learned)).apply()
        data?.let { d ->
            val i = d.lex.add(word, 4.5f)
            if (i >= 0) d.decoder.add(i)
        }
    }

    /** A word was finished: count it, learn the word pair, remember it for the next one. */
    private fun completed(word: String) {
        val lower = word.lowercase().trim('\'')
        if (lower.isEmpty() || !lower[0].isLetter()) return
        val d = data
        if (d != null && (d.lex.contains(lower) || lower in learned)) {
            val c = (usage[lower] ?: 0) + 1
            usage[lower] = c
            d.lex.boost[lower] = boostFor(c)
            nextWords?.learn(lastWord2, lastWord, lower)       // pair and three-word phrase
            unsaved++
            if (unsaved >= 15) saveLearning()
        }
        lastWord2 = lastWord
        lastWord = lower
    }

    private fun saveLearning() {
        unsaved = 0
        val top = usage.entries.sortedByDescending { it.value }.take(3000)
        val e = prefs().edit().putString("usage", top.joinToString(";") { "${it.key}:${it.value}" })
        nextWords?.let { e.putString("bigrams", it.save()) }
        e.apply()
    }

    override fun onCreateInputView(): View {
        view = HexKeyboardView(this, this)
        view.holdMs = prefs().getInt("hold_ms", 250).toLong()
        applyLayout()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // a restart of the same text box (some apps do this after a space) keeps the page you're on
        if (!restarting) {
            symbols = false
            emoji = false
        }
        composing = null
        options = emptyList()
        lastCorrection = null
        typedWord = null
        typingOptions = emptyList()
        lastWord = "<s>"; lastWord2 = "<s>"
        spaceJustTyped = false
        autocorrect = prefs().getBoolean("autocorrect", true)
        if (::view.isInitialized) view.holdMs = prefs().getInt("hold_ms", 250).toLong()
        val type = info?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        fieldAllowsCorrection = (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_URI
        val cls = type and InputType.TYPE_MASK_CLASS
        numericField = cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME
        applyLayout()
        updateAutoCaps()
        refreshTyping()
        padSpaces = prefs().getBoolean("pad_spaces", true)
        if (::view.isInitialized) {
            view.ctrl = 0
            view.cleanSpace = prefs().getBoolean("space_clean", true)
            if (numericField) view.numPad = true                 // number box: the number pad
        }
        reloadWordsIfChanged()
        main.postDelayed({ captureClip() }, 600)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopVoice()
        commitComposing()
        calcTyped = false
        emojiQuery = null
        stopReview()
        if (::view.isInitialized) { view.emojiSearch = null; view.emojiHits = emptyList(); view.menuPage = 0; view.handwriting = false; view.floatCard = 0; view.numPad = false; view.ctrl = 0 }
        if (unsaved > 0) saveLearning()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Cursor moved away from the swiped word: lock it in.
        if (composing != null && candidatesStart >= 0 &&
            (newSelStart != candidatesEnd || newSelEnd != candidatesEnd)) {
            commitComposing()
        } else if (composing == null) {
            refreshTyping()
        }
    }

    private fun applyLayout() {
        if (!::view.isInitialized) return
        view.keys = when {
            !symbols -> HexLayout.letters()
            symbolPage2 -> HexLayout.symbols2()
            else -> HexLayout.symbols()
        }
        view.emojiRecents = recentEmoji
        view.emojiMode = emoji
        view.languageLabel = if (emojiOn()) "😊" else if (norwegian) "NO" else "EN"
        view.shiftState = if (symbols) 0 else shift
        view.candidates = options
        view.highlightFirst = false
    }

    // ---------------------------------------------------------------- helpers

    private fun commitComposing() {
        val c = composing
        if (c != null) {
            currentInputConnection?.finishComposingText()
            completed(c)
        }
        composing = null
        options = emptyList()
        if (::view.isInitialized) { view.candidates = options; view.highlightFirst = false }
    }

    private fun updateAutoCaps() {
        if (shift == 2) return
        val ic = currentInputConnection
        val info = currentInputEditorInfo
        shift = if (ic != null && info != null && info.inputType != 0 &&
            ic.getCursorCapsMode(info.inputType) != 0) 1 else 0
        if (::view.isInitialized) view.shiftState = if (symbols) 0 else shift
    }

    private fun useShiftOnce() {
        if (shift == 1) shift = 0
    }

    private fun englishI(w: String) =
        if (!norwegian && (w == "i" || w.startsWith("i'"))) "I" + w.substring(1) else w

    private fun cased(word: String, cap: Boolean, all: Boolean): String {
        val w = englishI(word)
        return when {
            all -> w.uppercase()
            cap -> w.replaceFirstChar { it.uppercaseChar() }
            else -> w
        }
    }

    // ---------------------------------------------------------------- autocorrect + suggestions

    /** The tapped word just before the cursor, and the text before that word. */
    private fun wordBeforeCursor(): Pair<String, String>? =
        currentInputConnection?.getTextBeforeCursor(64, 0)?.toString()?.let { wordIn(it) }

    private fun wordIn(text: String): Pair<String, String>? {
        var i = text.length
        while (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] == '\'')) i--
        while (i < text.length && text[i] == '\'') i++
        val word = text.substring(i)
        if (word.isEmpty() || !word[0].isLetter()) return null
        return word to text.substring(0, i)
    }

    /** "word " just before the cursor (one space) -> "word", for next-word suggestions. */
    /** Next-word likelihoods given the text before the word being typed or swiped. */
    private fun contextScores(before: String): Map<String, Float> {
        val nw = nextWords ?: return emptyMap()
        val (p2, p1) = NextWords.context(before)
        // read from the background while learning may be writing: skip context rather than crash
        return try { nw.scores(p2, p1, norwegian) } catch (_: ConcurrentModificationException) { emptyMap() }
    }


    private fun atSentenceStart(before: String): Boolean {
        val t = before.trimEnd(' ', '\t')
        return t.isEmpty() || t.last() in ".!?\n"
    }

    /** Copy the capitalisation of [like] onto [word]; English "i" is always "I". */
    private fun matchCase(word: String, like: String): String {
        val w = englishI(word)
        return when {
            like.length > 1 && like.all { !it.isLetter() || it.isUpperCase() } -> w.uppercase()
            like[0].isUpperCase() -> w.replaceFirstChar { it.uppercaseChar() }
            else -> w
        }
    }

    /** What the typed word should become on space, or null to leave it. */
    private fun correctionFor(word: String, before: String, d: LangData): String? {
        if (!autocorrect || !fieldAllowsCorrection) return null
        if (word.any { it.isDigit() }) return null
        if (word.length > 1 && word.all { !it.isLetter() || it.isUpperCase() }) return null  // HSØ, NAV
        if (word.drop(1).any { it.isUpperCase() }) return null                            // iPhone
        val lower = word.lowercase()
        if (lower in learned) return null
        if (word[0].isUpperCase() && !atSentenceStart(before)) return null                // a name
        val fixed = d.corrector.correct(lower, activeLang(), contextScores(before), NextWords.Weights.correct)
            ?: lower.takeIf { !norwegian && (it == "i" || it.startsWith("i'")) }
            ?: return null
        val out = matchCase(fixed, word)
        return if (out == word) null else out
    }

    private fun cacheKey(word: String, before: String) = before.takeLast(3) + "|" + word

    private fun showTyping(word: String?, opts: List<String>, shown: List<String>, highlight: Boolean) {
        typedWord = word
        typingOptions = opts
        view.candidates = shown
        view.highlightFirst = highlight
    }

    /** Update the suggestion bar (work done off the UI thread). */
    /**
     * Update the suggestion bar shortly after typing pauses. Reading the text from the app is
     * slow in some apps (web pages), so several keystrokes share one read.
     */
    private val refreshNow = Runnable { doRefreshTyping() }

    private fun refreshTyping() {
        main.removeCallbacks(refreshNow)
        main.postDelayed(refreshNow, 45)
    }

    private fun doRefreshTyping() {
        if (!::view.isInitialized || composing != null || listening || proof != null) return
        val gen = ++generation
        val textBefore = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: ""
        // "=sum" before the cursor: show the answer (tap to put it in)
        if (!emoji) {
            val calc = Calculator.find(textBefore)
            if (calc != null) {
                val (token, result) = calc
                val expr = token.removePrefix("=").trim()
                showTyping(token, listOf(result, "$expr = $result"), listOf("= $result", "$expr = $result"), true)
                return
            }
        }
        val d = data
        if (d == null || !fieldAllowsCorrection || emoji) { showTyping(null, emptyList(), emptyList(), false); return }
        val wb = wordIn(textBefore)
        if (wb == null) {
            // after a space (or at the start): suggest the next word from the two words before
            val nw = nextWords
            val atGap = textBefore.isEmpty() || textBefore.last().isWhitespace()
            val (p2, p1) = NextWords.context(textBefore)
            if (!atGap || p1 == null || nw == null) { showTyping(null, emptyList(), emptyList(), false); return }
            val cap = shift > 0
            val next = nw.suggest(p2, p1, 3, norwegian).map { cased(it, cap, shift == 2) }
            showTyping("", next, next, false)
            return
        }
        val (word, before) = wb
        worker.execute {
            val lower = word.lowercase()
            val fix = correctionFor(word, before, d)
            fixCache = cacheKey(word, before) to fix
            val known = d.lex.contains(lower) || lower in learned
            val opts = ArrayList<String>()
            val shown = ArrayList<String>()
            fun add(value: String, label: String) {
                if (value !in opts && opts.size < 3) { opts += value; shown += label }
            }
            if (fix != null) add(fix, fix)
            add(word, if (known || fix == null) word else "“$word”")
            for (dt in detailsFor(word)) add(dt, "📇 $dt")      // My details: name, address, email …
            val ctx = contextScores(before)
            for (c in d.lex.completions(lower, 3, activeLang(), ctx, NextWords.Weights.complete)) add(matchCase(c, word), matchCase(c, word))
            main.post {
                if (gen != generation || composing != null || listening) return@post
                showTyping(word, opts, shown, fix != null)
            }
        }
    }

    /** Fix the word before the cursor, just before a space or punctuation [sep] is typed. */
    private fun applyCorrection(sep: String) {
        val ic = currentInputConnection ?: return
        val d = data ?: return
        val (word, before) = wordBeforeCursor() ?: return
        val key = cacheKey(word, before)
        val cached = fixCache
        val fix = if (cached != null && cached.first == key) cached.second else correctionFor(word, before, d)
        if (fix == null) { completed(word); return }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(fix, 1)
        ic.endBatchEdit()
        lastCorrection = Triple(word, fix, sep)
        completed(fix)
    }

    // ---------------------------------------------------------------- actions

    // ---------------------------------------------------------------- tap cycles + smart brackets

    // quick taps on one key cycle through its list (HexLayout.tapCycle): . ? ! · @ : · 0…9 · l ll ( )
    private var cycKey: Key? = null
    private var cycIndex = 0
    private var cycTime = 0L
    private var cycTail = ""          // what the last tap left before the cursor
    private var cycAfter = ""         // what it left after the cursor (a closing bracket)
    private var cycUpper = false
    private var cycAllCaps = false
    private var cycSpace = false      // smart punctuation moved a space after it ("word. ")

    private val closing = mapOf("(" to ")", "[" to "]", "{" to "}")

    /** The ( ) key: inside an open bracket, step out past its ")"; otherwise start a new pair. */
    /** A closing bracket only gets added where it can't split a word. */
    private fun pairFits(): Boolean {
        val a = currentInputConnection?.getTextAfterCursor(1, 0)
        return a.isNullOrEmpty() || a[0].isWhitespace() || a[0] in ")]}.,!?;:"
    }

    override fun onTap(key: Key) {
        if (emojiQuery != null) { onText(key.label); return }
        val items = HexLayout.tapCycle(key)
        if (items == null) { onText(key.label); return }
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        if (cycKey == key && now - cycTime < 700 && cycTail.isNotEmpty() &&
            ic.getTextBeforeCursor(cycTail.length, 0)?.toString() == cycTail &&
            (cycAfter.isEmpty() || ic.getTextAfterCursor(cycAfter.length, 0)?.toString() == cycAfter)) {
            // a further quick tap: swap what the last tap typed for the next item
            cycIndex = (cycIndex + 1) % items.size
            var t = items[cycIndex]
            if (cycAllCaps) t = t.uppercase() else if (cycUpper) t = t.replaceFirstChar { it.uppercaseChar() }
            if (cycSpace) t += " "
            if (t == "&") {
                // & is spaced: look at the character before what the last tap typed
                val prev = ic.getTextBeforeCursor(cycTail.length + 1, 0)?.toString() ?: ""
                t = if (prev.length <= cycTail.length || prev[0].isWhitespace()) "& " else " & "
            }
            if (t == "(" && cycTail.startsWith(" ")) t = " ("     // keep the gap the spaced & had
            ic.beginBatchEdit()
            ic.deleteSurroundingText(cycTail.length, cycAfter.length)
            ic.commitText(t, 1)
            cycAfter = ""
            val close = closing[t.trim()]
            if (close != null && pairFits()) { ic.commitText(close, 0); cycAfter = close }
            ic.endBatchEdit()
            cycTail = t
            cycTime = now
            updateAutoCaps()
            return
        }
        // first tap: type it the normal way (autocorrect, smart spaces, shift …)
        val capsLock = shift == 2
        onText(items[0])
        cycKey = key; cycIndex = 0; cycTime = now; cycAfter = ""; cycAllCaps = capsLock
        val first = items[0]
        val before = ic.getTextBeforeCursor(first.length + 2, 0)?.toString() ?: ""
        cycSpace = false
        when {
            first == "&" && before.endsWith("& ") -> cycTail = if (before.endsWith(" & ")) " & " else "& "
            !first[0].isLetterOrDigit() && before.endsWith("$first ") -> { cycTail = "$first "; cycSpace = true }
            before.lowercase().endsWith(first.lowercase()) -> { cycTail = before.takeLast(first.length); cycSpace = false }
            else -> { cycKey = null; cycTail = "" }
        }
        cycUpper = cycTail.isNotEmpty() && cycTail[0].isUpperCase()
        val close = closing[first]
        if (cycKey != null && close != null && ic.getTextAfterCursor(1, 0)?.toString() == close) cycAfter = close
    }

    override fun onText(text: String, fromFlick: Boolean) {
        if (emojiQuery != null) { emojiType(text); return }
        stopProof()
        val ic = currentInputConnection ?: return
        lastCorrection = null
        val wasSwipe = composing != null
        commitComposing()
        if (text == "\"\"") {
            // hold @: — a pair of speech marks with the cursor between them
            ic.commitText("\"", 1)
            ic.commitText("\"", 0)
            spaceJustTyped = false
            return
        }
        if (text == "&") {
            ic.commitText(ampersand(), 1)
            spaceJustTyped = true
            updateAutoCaps()
            return
        }
        val isLetter = text.isNotEmpty() && text[0].isLetter()
        val isPunct = text.length == 1 && text[0] in ".,!?:;"
        if (isPunct) {
            if (!wasSwipe) applyCorrection(text)
            if (text[0] in ".!?") { lastWord = "<s>"; lastWord2 = "<s>" }
            // "word |" + "." -> "word. |"  (the space we just added moves after the punctuation)
            val before = ic.getTextBeforeCursor(2, 0)
            if (spaceJustTyped && before != null && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(1, 0)
                ic.commitText("$text ", 1)
                ic.endBatchEdit()
                spaceJustTyped = true
                updateAutoCaps()
                return
            }
        }
        spaceJustTyped = false
        // A letter typed straight after a swiped word starts a new word.
        if (wasSwipe && isLetter) ic.commitText(" ", 1)
        val out = if (isLetter && shift > 0 && !fromFlick) text.uppercase() else text
        val close = closing[out]
        if (close != null) {
            // ( → () with the cursor inside
            ic.commitText(out, 1)
            if (pairFits()) ic.commitText(close, 0)
        } else if (out in closing.values && ic.getTextAfterCursor(1, 0)?.toString() == out) {
            // typing ) just before a ) steps over it
            ic.beginBatchEdit(); ic.deleteSurroundingText(0, 1); ic.commitText(out, 1); ic.endBatchEdit()
        } else {
            ic.commitText(out, 1)
        }
        useShiftOnce()
        updateAutoCaps()
    }

    override fun onSwipe(path: FloatArray) {
        if (emojiQuery != null) return
        stopProof()
        val ic = currentInputConnection ?: return
        val dec = data?.decoder ?: return
        lastCorrection = null
        spaceJustTyped = false
        val ctx = contextScores(ic.getTextBeforeCursor(160, 0)?.toString() ?: "")
        val words = dec.decode(path, 4, activeLang(), ctx, NextWords.Weights.swipe)
        if (words.isEmpty()) return
        val hadComposing = composing != null
        ic.beginBatchEdit()
        commitComposing()
        val before = ic.getTextBeforeCursor(1, 0)
        addedSpace = false
        if (hadComposing || (!before.isNullOrEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"/-")) {
            ic.commitText(" ", 1)
            addedSpace = true
        }
        updateAutoCaps()
        val cap = shift > 0
        val all = shift == 2
        options = words.map { cased(it, cap, all) }
        val first = options[0]
        composing = first
        ic.setComposingText(first, 1)
        ic.endBatchEdit()
        useShiftOnce()
        view.shiftState = shift
        view.candidates = options
        view.highlightFirst = false
    }

    override fun onCandidate(index: Int) {
        if (proof != null) { proofChoice(index); return }
        val ic = currentInputConnection ?: return
        if (composing == null) { pickTyped(index); return }
        if (index !in options.indices) return
        val picked = options[index]
        composing = picked
        ic.setComposingText(picked, 1)
        // move the picked word to the front so the bar shows it as chosen
        options = listOf(options[index]) + options.filterIndexed { i, _ -> i != index }
        view.candidates = options
    }

    /** Tap on the bar while typing (or after a space): put that word in, plus a space. */
    private fun pickTyped(index: Int) {
        val ic = currentInputConnection ?: return
        val word = typedWord ?: return
        if (index !in typingOptions.indices) return
        val chosen = typingOptions[index]
        ic.beginBatchEdit()
        if (word.isNotEmpty()) ic.deleteSurroundingText(word.length, 0)
        ic.commitText("$chosen ", 1)
        ic.endBatchEdit()
        // picking your own spelling teaches it
        if (word.isNotEmpty() && chosen == word && data?.lex?.contains(word.lowercase()) != true) learn(word.lowercase())
        completed(chosen)
        lastCorrection = null
        spaceJustTyped = true
        useShiftOnce()
        updateAutoCaps()
    }

    override fun onSpace() {
        if (!emojiQuery.isNullOrEmpty()) { emojiType(" "); return }
        stopProof()
        val ic = currentInputConnection ?: return
        lastCorrection = null
        val wasSwipe = composing != null
        commitComposing()
        if (!wasSwipe) applyCorrection(" ")
        val now = SystemClock.uptimeMillis()
        val before = ic.getTextBeforeCursor(2, 0)
        if (now - lastSpace < 500 && before != null && before.length == 2 &&
            before[1] == ' ' && before[0].isLetterOrDigit()) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            ic.endBatchEdit()
            lastSpace = 0
            lastWord = null; lastWord2 = null
        } else if (spaceJustTyped && before != null && before.isNotEmpty() && before.last() == ' ' &&
            now - lastSpace > 500) {
            // a space was already added for you (after a suggestion or punctuation): don't double it
            lastSpace = now
        } else {
            ic.commitText(" ", 1)
            lastSpace = now
        }
        spaceJustTyped = true
        updateAutoCaps()
    }

    override fun onCursor(steps: Int) {
        stopProof()
        lastCorrection = null
        spaceJustTyped = false
        lastWord = null; lastWord2 = null
        commitComposing()
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(code) }
    }

    override fun onDeleteTap() {
        emojiQuery?.let { q -> if (q.isNotEmpty()) { emojiQuery = q.dropLast(1); showEmojiHits(); return } }   // empty search: ⌫ deletes as usual
        stopProof()
        val ic = currentInputConnection ?: return
        spaceJustTyped = false
        // Delete straight after an autocorrection: put back what was typed, and learn it.
        val lc = lastCorrection
        lastCorrection = null
        if (lc != null && composing == null) {
            val (typed, fixed, sep) = lc
            val tail = fixed + sep
            if (ic.getTextBeforeCursor(tail.length, 0)?.toString() == tail) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(tail.length, 0)
                ic.commitText(typed, 1)
                ic.endBatchEdit()
                learn(typed.lowercase())
                updateAutoCaps()
                return
            }
        }
        if (composing != null) {
            // a swiped word: lock it in, then delete one letter like anything else
            ic.finishComposingText()
            composing = null
            options = emptyList()
            view.candidates = options
        }
        val sel = ic.getSelectedText(0)
        // deleting into an empty pair "(|)" removes both brackets
        if (sel.isNullOrEmpty()) {
            val b = ic.getTextBeforeCursor(1, 0)?.toString()
            if (b != null && closing[b] != null && ic.getTextAfterCursor(1, 0)?.toString() == closing[b]) {
                ic.deleteSurroundingText(1, 1)
                lastWord = null; lastWord2 = null
                updateAutoCaps()
                return
            }
        }
        if (!sel.isNullOrEmpty()) ic.commitText("", 1)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        lastWord = null; lastWord2 = null
        updateAutoCaps()
    }

    /** Drag left from delete: keep exactly [count] letters deleted (fewer puts them back). */
    override fun onDeleteChars(count: Int) {
        val ic = currentInputConnection ?: return
        if (dragBuffer == null) {
            lastCorrection = null
            spaceJustTyped = false
            lastWord = null; lastWord2 = null
            commitComposing()
            dragBuffer = ic.getTextBeforeCursor(400, 0)?.toString() ?: ""
            dragDeleted = 0
        }
        val buf = dragBuffer ?: return
        val target = count.coerceIn(0, buf.length)
        if (target > dragDeleted) {
            ic.deleteSurroundingText(target - dragDeleted, 0)
        } else if (target < dragDeleted) {
            ic.commitText(buf.substring(buf.length - dragDeleted, buf.length - target), 1)
        }
        dragDeleted = target
    }

    override fun onDeleteDragEnd() {
        val buf = dragBuffer
        if (buf != null && dragDeleted > 0) restoreText = buf.substring(buf.length - dragDeleted)
        dragBuffer = null
        dragDeleted = 0
        updateAutoCaps()
    }

    override fun onRestorePreview(): String? = restoreText?.trim()

    override fun onRestore() {
        val ic = currentInputConnection ?: return
        val t = restoreText ?: return
        lastCorrection = null
        spaceJustTyped = false
        commitComposing()
        ic.commitText(t, 1)
        restoreText = null
        updateAutoCaps()
    }

    override fun onEnter() {
        if (reviewTyping) {
            // ✎ Type finished: carry on with the word after the new one
            commitComposing()
            reviewTyping = false
            showReview(selection()?.second ?: reviewEnd, 0)
            return
        }
        val ic = currentInputConnection ?: return
        lastCorrection = null
        spaceJustTyped = false
        commitComposing()
        wordBeforeCursor()?.let { completed(it.first) }
        lastWord = "<s>"; lastWord2 = "<s>"
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!noAction && !multiLine && action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED) {
            // where ⏎ sends: check the text first; ⏎ again sends anyway
            if (action == EditorInfo.IME_ACTION_SEND && !sendAnyway && fieldAllowsCorrection &&
                prefs().getBoolean("send_check", true) && startProofread(beforeSend = true)) return
            stopProof()
            sendAnyway = false
            ic.performEditorAction(action)
        } else {
            sendKeyChar('\n')
        }
        updateAutoCaps()
    }

    override fun onShift() {
        val now = SystemClock.uptimeMillis()
        shift = when {
            shift == 0 -> 1
            shift == 1 && now - lastShiftTap < 400 -> 2
            else -> 0
        }
        lastShiftTap = now
        view.shiftState = shift
    }

    override fun onSymbols() {
        commitComposing()
        symbols = true
        symbolPage2 = false
        emoji = false
        applyLayout()
    }

    override fun onMoreSymbols() {
        symbolPage2 = !symbolPage2
        applyLayout()
    }

    override fun onLetters() {
        symbols = false
        if (emojiOn()) { leaveEmoji(); if (norwegian) { toggleLanguage(); updateAutoCaps(); return } }   // ABC on the emoji panel: back to EN
        emoji = false
        applyLayout()
        updateAutoCaps()
        refreshTyping()
    }

    /** 😊 is the third "language" (EN → NO → 😊): emoji search – recent emoji in the bar, type to find others, ▦ for all. */
    private fun emojiOn() = emojiQuery != null || emoji

    private fun startEmoji() {
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        emojiQuery = ""
        showEmojiHits()
        applyLayout()
    }

    /** Back to the keyboard from 😊 (language key, or ABC on the emoji panel). */
    private fun leaveEmoji() {
        emojiQuery = null
        view.emojiSearch = null
        view.emojiHits = emptyList()
        emoji = false
    }

    override fun onEmojiGrid() {
        emojiQuery = null
        view.emojiSearch = null
        view.emojiHits = emptyList()
        emoji = true
        applyLayout()
    }

    // 🔍 emoji search: letters you type go into the search, matches show in the bar
    private var emojiQuery: String? = null
    private val emojiIndex: List<Pair<String, List<String>>> by lazy {
        EmojiData.pages.flatMap { it.second }.distinct().map { e ->
            val name = try { android.icu.lang.UCharacter.getName(e.codePointAt(0)) ?: "" } catch (_: Exception) { "" }
            e to (name.lowercase().split(' ', '-') + (EMOJI_WORDS[e] ?: emptyList())).filter { it.length > 1 }
        }
    }

    /** Tap what you've typed in the bar: clear the search. */
    override fun onEmojiClear() {
        if (emojiQuery == null) return
        emojiQuery = ""
        showEmojiHits()
    }

    private fun emojiType(text: String) {
        emojiQuery = ((emojiQuery ?: "") + text.lowercase()).take(30)
        showEmojiHits()
    }

    private fun showEmojiHits() {
        val q = emojiQuery ?: return
        view.emojiSearch = q
        val parts = q.trim().split(' ').filter { it.isNotEmpty() }
        view.emojiHits = if (parts.isEmpty()) (recentEmoji + EmojiData.pages[0].second).distinct().take(7) else emojiIndex.filter { (_, words) ->
            parts.all { p -> words.any { it.startsWith(p) } }
        }.map { it.first }.take(7)
    }

    override fun onEmoji(emoji: String) {
        if (emojiQuery != null) { emojiQuery = ""; showEmojiHits() }      // stay in 😊 for the next one
        val ic = currentInputConnection ?: return
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        ic.commitText(emoji, 1)
        recentEmoji = (listOf(emoji) + recentEmoji.filter { it != emoji }).take(40)
        prefs().edit().putString("recent_emoji", recentEmoji.joinToString(" ")).apply()
        // keep the current page in place; recents refresh next time the panel opens
    }

    /** The language key cycles EN → NO → 😊 → EN. */
    override fun onLanguage() {
        stopProof()
        commitComposing()
        if (!emojiOn() && norwegian) { startEmoji(); return }      // NO → 😊
        if (emojiOn()) { leaveEmoji(); if (!norwegian) { applyLayout(); refreshTyping(); return } }   // 😊 → EN
        toggleLanguage()
    }

    private fun toggleLanguage() {
        norwegian = !norwegian
        prefs().edit().putBoolean("norwegian", norwegian).apply()
        lastCorrection = null
        fixCache = null
        if (unsaved > 0) saveLearning()
        loadData()
        applyLayout()
        refreshTyping()
        if (view.handwriting) onHandwriting()
    }

    // ---------------------------------------------------------------- spell check (hold the red key)

    private class ProofRun(val base: Int, var from: Int, var total: Int, var done: Int, var current: Issue? = null)
    private var proof: ProofRun? = null
    private var sendAnyway = false                        // a check ran before sending: ⏎ again sends

    /** The whole text of the box, and where it starts. */
    private fun fieldText(): Pair<String, Int>? {
        val ic = currentInputConnection ?: return null
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20000 }, 0)
        if (et?.text != null) return et.text.toString() to et.startOffset
        val before = ic.getTextBeforeCursor(10000, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(10000, 0)?.toString() ?: ""
        val cursor = selection()?.first ?: before.length
        return (before + after) to (cursor - before.length)
    }

    private fun onProofread() {
        if (proof != null) { stopProof(); return }
        startProofread(beforeSend = false)
    }

    /** Returns true when something was found (and the check is now showing it). */
    private fun startProofread(beforeSend: Boolean): Boolean {
        val d = data ?: return false
        commitComposing()
        val (text, base) = fieldText() ?: return false
        val issues = runCatching { d.proof?.check(text, norwegian) }.getOrNull() ?: emptyList()
        if (issues.isEmpty()) {
            if (!beforeSend) flash(if (norwegian) "✓ Ingen feil funnet" else "✓ No problems found")
            return false
        }
        proof = ProofRun(base, 0, issues.size, 0)
        if (beforeSend) {
            sendAnyway = true
            flash(if (norwegian) "⚠ ${issues.size} mulige feil – ⏎ igjen sender likevel" else "⚠ ${issues.size} possible mistakes – ⏎ again sends anyway")
        }
        showNextIssue()
        return true
    }

    private fun showNextIssue() {
        val run = proof ?: return
        val d = data ?: return stopProof()
        val (text, _) = fieldText() ?: return stopProof()
        val next = (runCatching { d.proof?.check(text, norwegian) }.getOrNull() ?: emptyList()).firstOrNull { it.start >= run.from }
        if (next == null) {
            stopProof()
            flash(if (sendAnyway) (if (norwegian) "✓ Ferdig – ⏎ sender" else "✓ All checked – ⏎ sends")
                  else (if (norwegian) "✓ Ferdig" else "✓ All checked"))
            return
        }
        run.current = next
        // highlight it in the text so you can see what is meant
        currentInputConnection?.setSelection(run.base + next.start, run.base + next.end)
        val fixLabel = when {
            next.fix == null -> next.what
            next.fix.isEmpty() -> "✕ " + next.what.lowercase()
            next.fix.isBlank() -> "→ one space"
            else -> "→ " + next.fix.trim()
        }
        val third = if (next.word != null) (if (norwegian) "+ Mitt ord" else "+ My word") else (if (norwegian) "Ferdig" else "Done")
        val skip = (if (norwegian) "Hopp over" else "Skip") + " ${run.done + 1}/${maxOf(run.total, run.done + 1)}"
        view.barMessage = null
        view.candidates = listOf(fixLabel, skip, third)
        view.highlightFirst = next.fix != null
    }

    private fun proofChoice(index: Int) {
        val run = proof ?: return
        val issue = run.current ?: return
        val ic = currentInputConnection ?: return
        when (index) {
            0 -> {
                val fix = issue.fix ?: return
                ic.beginBatchEdit()
                ic.setSelection(run.base + issue.start, run.base + issue.end)
                ic.commitText(fix, 1)
                ic.endBatchEdit()
                run.from = issue.start + fix.length
            }
            1 -> run.from = if (issue.end > issue.start) issue.end else issue.start + 1
            else -> {
                if (issue.word == null) { stopProof(); return }
                learn(issue.word)
                run.from = issue.end
            }
        }
        run.done++
        showNextIssue()
    }

    private fun stopProof() {
        if (proof == null) return
        proof = null
        if (::view.isInitialized) { view.candidates = emptyList(); view.highlightFirst = false }
        // put the cursor back to a plain position
        currentInputConnection?.let { ic -> selection()?.let { (_, b) -> ic.setSelection(b, b) } }
        refreshTyping()
    }

    // Hold ⌫ still: the letters after the cursor go one by one, up to the end of the word
    private var fwdDeleted = ""

    override fun onDeleteForward(first: Boolean): Boolean {
        val ic = currentInputConnection ?: return false
        if (first) {
            stopProof()
            commitComposing()
            lastCorrection = null
            fwdDeleted = ""
        }
        val next = ic.getTextAfterCursor(2, 0)?.toString() ?: return false
        if (next.isEmpty()) return false
        val c = next[0]
        // spaces in front of the word go first, then the word; stop where the word ends
        if (fwdDeleted.any { it.isLetterOrDigit() } && !(c.isLetterOrDigit() || c == '\'' || c == '-')) return false
        ic.deleteSurroundingText(0, 1)
        fwdDeleted += c
        val after = next.getOrNull(1)
        val more = after != null && (after.isLetterOrDigit() || after == '\'' || after == '-' || !fwdDeleted.any { it.isLetterOrDigit() })
        if (!more) refreshTyping()
        return more
    }

    /** Slid back the other way: put the letters back, cursor where it was. */
    override fun onDeleteForwardCancel() {
        val ic = currentInputConnection ?: return
        if (fwdDeleted.isNotEmpty()) ic.commitText(fwdDeleted, 0)
        fwdDeleted = ""
        refreshTyping()
    }

    // ---------------------------------------------------------------- Ctrl shortcuts + calculator

    /** Absolute selection start/end in the field, or null if the app doesn't say. */
    private fun selection(): Pair<Int, Int>? {
        val et = currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        if (et.selectionStart < 0) return null
        val a = et.startOffset + et.selectionStart
        val b = et.startOffset + et.selectionEnd
        return minOf(a, b) to maxOf(a, b)
    }

    // 🧮 number pad: numbers it types get a space before and after (setting "pad_spaces")
    private var calcTyped = false
    private var padSpaces = true
    private var numericField = false   // the app asked for numbers (amount, phone, PIN …)

    override fun onCalcType(text: String) {
        val ic = currentInputConnection ?: return
        if (numericField || !padSpaces) { commitComposing(); ic.commitText(text, 1); calcTyped = !numericField && padSpaces; return }
        if (text == "+" || text == "-") {
            // + and − always with a space either side
            commitComposing()
            val b = ic.getTextBeforeCursor(1, 0)
            ic.commitText((if (b.isNullOrEmpty() || b[0].isWhitespace()) "" else " ") + text + " ", 1)
            calcTyped = true
            spaceJustTyped = false
            return
        }
        if (!calcTyped) {
            commitComposing()
            val b = ic.getTextBeforeCursor(1, 0)
            if (!b.isNullOrEmpty() && !b[0].isWhitespace() && b[0] !in "([{\"'") ic.commitText(" ", 1)
            calcTyped = true
        }
        onText(text)
    }

    /** Number pad overlay (hold ↔). */
    override fun onNumKey(p: String) {
        when (p) {
            ".," -> padComma()
            "£€$" -> padCurrency()
            "−" -> onCalcType("-")
            else -> onCalcType(p)
        }
    }

    // £ € $ key: quick taps cycle
    private var curTime = 0L
    private var curIndex = 0

    private fun padCurrency() {
        val ic = currentInputConnection ?: return
        val list = listOf("£", "€", "$")
        val now = SystemClock.uptimeMillis()
        if (now - curTime < 700 && ic.getTextBeforeCursor(1, 0)?.toString() == list[curIndex]) {
            curIndex = (curIndex + 1) % list.size
            ic.beginBatchEdit()
            ic.deleteSurroundingText(1, 0)
            ic.commitText(list[curIndex], 1)
            ic.endBatchEdit()
        } else {
            curIndex = 0
            onCalcType(list[0])
        }
        curTime = now
    }

    // . , key: a quick second tap turns . into ,
    private var commaTime = 0L
    private var commaTail = ""

    private fun padComma() {
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        if (now - commaTime < 700 && commaTail.isNotEmpty() &&
            ic.getTextBeforeCursor(commaTail.length, 0)?.toString() == commaTail) {
            val next = if (commaTail.trim() == ".") commaTail.replace('.', ',') else commaTail.replace(',', '.')
            ic.beginBatchEdit()
            ic.deleteSurroundingText(commaTail.length, 0)
            ic.commitText(next, 1)
            ic.endBatchEdit()
            commaTail = next
        } else {
            onCalcType(".")
            commaTail = if (ic.getTextBeforeCursor(2, 0)?.toString() == ". ") ". " else "."
        }
        commaTime = now
    }

    override fun onCalcAmp() {
        if (numericField) return
        calcTyped = true
        onText("&")
    }

    /** & always with a space before and after. */
    private fun ampersand(): String {
        val b = currentInputConnection?.getTextBeforeCursor(1, 0)
        return if (b.isNullOrEmpty() || b[0].isWhitespace()) "& " else " & "
    }

    override fun onCalcClosed() {
        if (!calcTyped) return
        if (numericField) { calcTyped = false; return }
        calcTyped = false
        val ic = currentInputConnection ?: return
        val b = ic.getTextBeforeCursor(1, 0)
        val a = ic.getTextAfterCursor(1, 0)
        if (!b.isNullOrEmpty() && !b[0].isWhitespace() && (a.isNullOrEmpty() || !(a[0].isWhitespace() || a[0] in ".,!?;:)]}\""))) {
            ic.commitText(" ", 1)
            spaceJustTyped = true      // so a following . or , still tucks in after the number
        }
        updateAutoCaps()
    }

    // Ctrl + drag ↔: the highlight grows from where it started
    private var selAnchor = -1
    private var selEnd = -1

    override fun onSelectBy(steps: Int) {
        val ic = currentInputConnection ?: return
        commitComposing()
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20000 }, 0) ?: return
        val len = et.text?.length ?: return
        val a = et.startOffset + et.selectionStart
        val b = et.startOffset + et.selectionEnd
        if (selAnchor < 0 || (selEnd != a && selEnd != b)) { selAnchor = a; selEnd = b }   // a fresh highlight
        selEnd = (selEnd + steps).coerceIn(et.startOffset, et.startOffset + len)
        ic.setSelection(selAnchor, selEnd)
    }

    // ---------------------------------------------------------------- review (hold ⏎): word by word
    private var reviewAt = -1                 // where the word being reviewed starts (in the box)
    private var reviewEnd = -1
    private var reviewTyping = false          // ✎ Type: you're typing a new word; ⏎ carries on
    private val reviewWord = Regex("\\p{L}+(?:['’]\\p{L}+)*")

    override fun onReview() {
        stopProof()
        commitComposing()
        val (_, base) = fieldText() ?: return
        showReview(base, 0)
    }

    /** Show the first word that starts at or after [from], or with [back] > 0 the word that many before the current one. */
    private fun showReview(from: Int, back: Int) {
        val ic = currentInputConnection ?: return
        val (text, base) = fieldText() ?: return
        val words = reviewWord.findAll(text).toList()
        if (words.isEmpty()) { flash("Nothing to review"); stopReview(); return }
        var i = words.indexOfFirst { base + it.range.first >= from }
        if (back > 0) {
            val cur = words.indexOfFirst { base + it.range.first >= reviewAt }.let { if (it < 0) words.size else it }
            i = (cur - back).coerceAtLeast(0)
        }
        if (i < 0) { stopReview(); flash("✓ Review done – every word checked"); return }
        val m = words[i]
        reviewAt = base + m.range.first
        reviewEnd = base + m.range.last + 1
        ic.setSelection(reviewAt, reviewEnd)              // the word is highlighted in your text too
        val w = m.value
        val lower = w.lowercase()
        val d = data
        val known = d == null || d.lex.contains(lower) || lower in learned
        view.review = HexKeyboardView.ReviewView(
            before = text.substring(maxOf(0, m.range.first - 80), m.range.first),
            word = w,
            after = text.substring(m.range.last + 1, minOf(text.length, m.range.last + 81)),
            number = i + 1, total = words.size,
            options = reviewOptions(w, text.substring(0, m.range.first)),
            unknown = !known)
        view.menuPage = 4
    }

    /** Up to three other words for the review: the autocorrection, close spellings, the other case. */
    private fun reviewOptions(w: String, before: String): List<String> {
        val d = data ?: return emptyList()
        val out = LinkedHashSet<String>()
        correctionFor(w, before, d)?.let { out += it }
        for (a in d.corrector.alternatives(w.lowercase(), activeLang(), 4)) out += matchCase(a, w)
        out -= w
        val other = if (w[0].isUpperCase()) w.lowercase() else w.replaceFirstChar { it.uppercaseChar() }
        val list = out.take(2).toMutableList()
        if (other != w) list += other
        return list.take(3)
    }

    private fun reviewChoice(id: String) {
        val ic = currentInputConnection ?: return
        when {
            id == "rv:ok" -> showReview(reviewEnd, 0)
            id == "rv:back" -> showReview(-1, 1)
            id == "rv:done" -> { ic.setSelection(reviewEnd, reviewEnd); stopReview() }
            id == "rv:type" -> {
                reviewTyping = true
                view.menuPage = 0
                ic.setSelection(reviewAt, reviewEnd)
                flash("✎ Type the new word – ⏎ carries on with the review")
            }
            id.startsWith("rv:opt:") -> {
                val o = view.review?.options?.getOrNull(id.removePrefix("rv:opt:").toIntOrNull() ?: -1) ?: return
                ic.beginBatchEdit()
                ic.setSelection(reviewAt, reviewEnd)
                ic.commitText(o, 1)
                ic.endBatchEdit()
                showReview(reviewAt + o.length, 0)
            }
        }
    }

    private fun stopReview() {
        reviewAt = -1; reviewEnd = -1; reviewTyping = false
        if (::view.isInitialized) { view.review = null; if (view.menuPage == 4) view.menuPage = 0 }
    }

    /** Ctrl shortcuts (hold 🧮 + letter). */
    override fun onCtrl(id: String) {
        stopProof()
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        when (id) {
            "highlight" -> highlightWord()
            "translate" -> translate()
            else -> onMenu(id)            // copy, cut, paste, selectall, search, clips, case, check
        }
    }

    /** Ctrl+H: highlight the word at the cursor; again, and the highlight grows by the next word. */
    private fun highlightWord() {
        val ic = currentInputConnection ?: return
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20000 }, 0) ?: return
        val t = et.text?.toString() ?: return
        fun w(i: Int) = t[i].isLetterOrDigit() || t[i] == '\'' || t[i] == '-'
        var a = minOf(et.selectionStart, et.selectionEnd).coerceIn(0, t.length)
        var b = maxOf(et.selectionStart, et.selectionEnd).coerceIn(0, t.length)
        if (a == b) {
            while (a > 0 && w(a - 1)) a--
            while (b < t.length && w(b)) b++
            if (a == b) {                 // not in a word: take the next one
                while (b < t.length && !w(b)) b++
                a = b
                while (b < t.length && w(b)) b++
            }
        } else {
            while (b < t.length && !w(b)) b++
            while (b < t.length && w(b)) b++
        }
        ic.setSelection(et.startOffset + a, et.startOffset + b)
    }

    /** Ctrl+T: works out the language and translates to the other one (Norwegian ↔ English), on the phone.
     *  The highlighted text, or the whole box if nothing is highlighted. */
    private fun translate() {
        val ic = currentInputConnection ?: return
        val et = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = 20000 }, 0)
        val sel = ic.getSelectedText(0)?.toString()
        val range: Pair<Int, Int>
        val text: String
        if (!sel.isNullOrBlank()) {
            range = selection() ?: return
            text = sel
        } else {
            val all = et?.text?.toString() ?: return
            if (all.isBlank()) return
            range = et.startOffset to et.startOffset + all.length
            text = all
        }
        flash("🌐 Translating…")
        Translate.toOther(text, norwegian, { msg -> flash(msg) }) { out ->
            main.post {
                val ic2 = currentInputConnection
                if (out == null || ic2 == null) { flash("Translation failed – check your connection the first time"); return@post }
                ic2.beginBatchEdit()
                ic2.setSelection(range.first, range.second)
                ic2.commitText(out, 1)
                ic2.endBatchEdit()
            }
        }
    }

    private val switches = listOf("autocorrect", "send_check", "pad_spaces", "space_clean")

    /** ⚙ top-left: quick switches over the keys, plus links into the app. */
    override fun onSettingsPanel() {
        commitComposing()
        val p = prefs()
        view.settings = switches.map { it to p.getBoolean(it, true) }
        view.menuPage = 3
    }

    /** 📖 top-right: My words (learned words and My details) in the app. */
    override fun onWords() = openApp(WordsActivity::class.java)

    private fun openApp(cls: Class<*>, extra: String? = null) {
        view.menuPage = 0
        try {
            startActivity(Intent(this, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (extra != null) putExtra(extra, true) })
        } catch (_: Exception) {}
    }

    private fun toggleSetting(id: String) {
        val p = prefs()
        val on = !p.getBoolean(id, true)
        p.edit().putBoolean(id, on).apply()
        when (id) {
            "autocorrect" -> autocorrect = on
            "pad_spaces" -> padSpaces = on
            "space_clean" -> view.cleanSpace = on
        }
        view.settings = switches.map { it to p.getBoolean(it, true) }
        view.invalidate()
    }

    override fun onMenu(id: String) {
        if (id.startsWith("rv:")) { reviewChoice(id); return }
        when {
            id.startsWith("set:") -> { toggleSetting(id.removePrefix("set:")); return }
            id == "words" -> { openApp(WordsActivity::class.java); return }
            id == "notes" -> { openApp(SetupActivity::class.java, "notes"); return }
            id == "app" -> { openApp(SetupActivity::class.java); return }
            id == "guide" -> { openApp(GuideActivity::class.java); return }
        }
        val ic = currentInputConnection ?: return
        fun close() { view.menuPage = 0 }
        when {
            id == "copy" -> {
                ic.getSelectedText(0)?.toString()?.let { addClip(it) }
                ic.performContextMenuAction(android.R.id.copy); close()
            }
            id == "cut" -> {
                ic.getSelectedText(0)?.toString()?.let { addClip(it) }
                ic.performContextMenuAction(android.R.id.cut); close()
            }
            id == "paste" -> { ic.performContextMenuAction(android.R.id.paste); close() }
            id == "selectall" -> ic.performContextMenuAction(android.R.id.selectAll)   // stays open for copy/cut
            id == "check" -> { close(); onProofread() }
            id == "clips" -> { view.clips = clips.toList(); view.menuPage = 2 }
            id.startsWith("clip:") -> {
                id.removePrefix("clip:").toIntOrNull()?.let { i -> clips.getOrNull(i)?.let { ic.commitText(it, 1) } }
                close()
            }
            id == "search" -> { webSearch(); close() }
            id == "case" -> changeCase()          // stays open: tap again to cycle
            else -> close()
        }
        updateAutoCaps()
    }

    private fun webSearch() {
        val ic = currentInputConnection ?: return
        val q = ic.getSelectedText(0)?.toString()?.takeIf { it.isNotBlank() } ?: wordBeforeCursor()?.first ?: ""
        try {
            startActivity(Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(q)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { flash("No browser found") }
        }
    }

    /** Selected text (or the word before the cursor) cycles: lower -> Title -> UPPER -> lower. */
    private fun changeCase() {
        val ic = currentInputConnection ?: return
        var sel = ic.getSelectedText(0)?.toString()
        var range = selection()
        if (sel.isNullOrEmpty()) {
            val w = wordBeforeCursor()?.first ?: return
            val end = range?.first ?: return
            ic.setSelection(end - w.length, end)
            sel = w
            range = (end - w.length) to end
        }
        val start = range?.first ?: return
        val title = sel.lowercase().split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }
        val next = when {
            sel == sel.uppercase() && sel != sel.lowercase() -> sel.lowercase()
            sel == sel.lowercase() -> title
            else -> sel.uppercase()
        }
        ic.beginBatchEdit()
        ic.commitText(next, 1)
        ic.setSelection(start, start + next.length)
        ic.endBatchEdit()
    }

    // ---------------------------------------------------------------- handwriting

    override fun onQuill() {
        if (view.handwriting) onHandwritingKey("abc") else onHandwriting()
    }

    private fun onHandwriting() {
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        view.handwritingHint = if (norwegian) "Skriv her" else "Write here"
        view.handwriting = true
        hw.prepare(norwegian) { msg -> main.post { if (::view.isInitialized) view.barMessage = msg } }
    }

    override fun onInk(strokes: List<FloatArray>, width: Float, height: Float) {
        if (!hw.ready) { flash("Handwriting is still getting ready…"); view.clearInk(); return }
        val before = currentInputConnection?.getTextBeforeCursor(20, 0)?.toString() ?: ""
        hw.recognize(strokes, before, width, height) { cands ->
            main.post {
                view.clearInk()
                if (cands.isEmpty()) flash(if (norwegian) "Klarte ikke å lese det" else "Couldn't read that")
                else insertHandwritten(cands)
            }
        }
    }

    /** Like a swiped word: shown as composing text, alternatives in the bar, space added for you. */
    private fun insertHandwritten(cands: List<String>) {
        val ic = currentInputConnection ?: return
        val hadComposing = composing != null
        ic.beginBatchEdit()
        commitComposing()
        val before = ic.getTextBeforeCursor(1, 0)
        addedSpace = false
        val first = cands[0]
        if (first.isNotEmpty() && first[0].isLetterOrDigit() &&
            (hadComposing || (!before.isNullOrEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"/-"))) {
            ic.commitText(" ", 1)
            addedSpace = true
        }
        options = cands.take(4)
        composing = first
        ic.setComposingText(first, 1)
        ic.endBatchEdit()
        view.candidates = options
        view.highlightFirst = false
    }

    override fun onHandwritingKey(id: String) {
        val ic = currentInputConnection ?: return
        when (id) {
            "abc" -> { commitComposing(); view.handwriting = false; view.barMessage = null; updateAutoCaps(); refreshTyping() }
            "space" -> onSpace()
            "del" -> {
                val c = composing
                if (c != null) {
                    // remove the whole last handwritten word (and the space added before it)
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                    composing = null
                    options = emptyList()
                    view.candidates = options
                    if (addedSpace && ic.getTextBeforeCursor(1, 0)?.toString() == " ") ic.deleteSurroundingText(1, 0)
                    addedSpace = false
                } else onDeleteTap()
            }
            "enter" -> onEnter()
        }
    }

    // ---------------------------------------------------------------- clipboard history

    private fun captureClip() {
        try {
            val cm = getSystemService(ClipboardManager::class.java) ?: return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            // passwords and other sensitive copies are never kept
            val extras = clip.description?.extras
            if (extras != null && (extras.getBoolean("android.content.extra.IS_SENSITIVE") ||
                    (Build.VERSION.SDK_INT >= 33 && extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)))) return
            val t = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
            addClip(t)
        } catch (_: Exception) {
        }
    }

    private fun addClip(text: String) {
        val t = text.trim().take(2000)
        if (t.isEmpty() || clips.firstOrNull() == t) return
        clips.remove(t)
        clips.add(0, t)
        while (clips.size > 10) clips.removeAt(clips.size - 1)
        prefs().edit().putString("clips", clips.joinToString("\u001E")).apply()
    }

    // ---------------------------------------------------------------- voice

    override fun onVoice() {
        if (listening) { recognizer?.stopListening(); return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            flash("Allow the microphone in the HexSwipe app")
            startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            flash("No speech recognition on this phone")
            return
        }
        commitComposing()
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { view.barMessage = "Listening… tap 🎤 to stop" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { view.barMessage = "…" }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partial: Bundle?) {
                val t = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) view.barMessage = "🎤 $t"
            }
            override fun onResults(results: Bundle?) {
                val t = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                endVoice(null)
                if (!t.isNullOrBlank()) insertSpoken(t)
            }
            override fun onError(error: Int) {
                endVoice(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that"
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice needs a connection"
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow the microphone in the HexSwipe app"
                        SpeechRecognizer.ERROR_CLIENT -> null
                        else -> "Voice typing stopped"
                    }
                )
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (norwegian) "nb-NO" else "en-GB")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        listening = true
        view.listening = true
        view.barMessage = "Starting…"
        r.startListening(intent)
    }

    private fun insertSpoken(text: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)
        updateAutoCaps()
        var t = text.trim()
        if (shift > 0) t = t.replaceFirstChar { it.uppercaseChar() }
        if (!before.isNullOrEmpty() && !before[0].isWhitespace()) t = " $t"
        ic.commitText(t, 1)
        useShiftOnce()
        lastWord = null; lastWord2 = null
        spaceJustTyped = false
        updateAutoCaps()
    }

    private fun endVoice(message: String?) {
        listening = false
        if (!::view.isInitialized) return
        view.listening = false
        if (message != null) flash(message) else view.barMessage = null
    }

    private fun stopVoice() {
        if (listening) recognizer?.cancel()
        endVoice(null)
    }

    private fun flash(message: String) {
        if (!::view.isInitialized) return
        view.barMessage = message
        main.postDelayed({ if (!listening && view.barMessage == message) view.barMessage = null }, 2000)
    }

    override fun onDestroy() {
        try { getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(clipListener) } catch (_: Exception) {}
        recognizer?.destroy()
        hw.close()
        loader.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }
}
