package no.mcdowall.hexswipe

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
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
    private class LangData(val lex: Lexicon, val decoder: SwipeDecoder, val corrector: Corrector)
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
    private var lastWord: String? = null                  // previous word, for learning word pairs
    private var unsaved = 0

    // smart punctuation: a space we can move after . , ! ? : ;
    private var spaceJustTyped = false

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
        for (item in (p.getString("usage", "") ?: "").split(';')) {
            val c = item.lastIndexOf(':')
            if (c > 0) item.substring(c + 1).toIntOrNull()?.let { usage[item.substring(0, c)] = it }
        }
        recentEmoji = (p.getString("recent_emoji", "") ?: "").split(" ").filter { it.isNotEmpty() }
        loadData()
        loader.execute {
            val nw = NextWords(assets.open("bigrams_en.txt"), assets.open("bigrams_nb.txt"))
            nw.load(prefs().getString("bigrams", "") ?: "")
            main.post { nextWords = nw }
        }
    }

    private fun prefs() = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)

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
            val d = LangData(lex, SwipeDecoder(lex, pos), Corrector(lex, pos))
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
            lastWord?.let { nextWords?.learn(it, lower) }
            unsaved++
            if (unsaved >= 15) saveLearning()
        }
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
        applyLayout()
        return view
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        symbols = false
        emoji = false
        composing = null
        options = emptyList()
        lastCorrection = null
        typedWord = null
        typingOptions = emptyList()
        lastWord = null
        spaceJustTyped = false
        autocorrect = prefs().getBoolean("autocorrect", true)
        val type = info?.inputType ?: 0
        val variation = type and InputType.TYPE_MASK_VARIATION
        fieldAllowsCorrection = (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS &&
            variation != InputType.TYPE_TEXT_VARIATION_URI
        applyLayout()
        updateAutoCaps()
        refreshTyping()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        stopVoice()
        commitComposing()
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
            !symbols -> HexLayout.letters(norwegian)
            symbolPage2 -> HexLayout.symbols2()
            else -> HexLayout.symbols()
        }
        view.emojiRecents = recentEmoji
        view.emojiMode = emoji
        view.languageLabel = if (norwegian) "NO" else "EN"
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
    private fun wordBeforeCursor(): Pair<String, String>? {
        val text = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: return null
        var i = text.length
        while (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] == '\'')) i--
        while (i < text.length && text[i] == '\'') i++
        val word = text.substring(i)
        if (word.isEmpty() || !word[0].isLetter()) return null
        return word to text.substring(0, i)
    }

    /** "word " just before the cursor (one space) -> "word", for next-word suggestions. */
    private fun previousWordForPrediction(): String? {
        val text = currentInputConnection?.getTextBeforeCursor(64, 0)?.toString() ?: return null
        if (!text.endsWith(" ") || text.endsWith("  ")) return null
        val t = text.dropLast(1)
        var i = t.length
        while (i > 0 && (t[i - 1].isLetter() || t[i - 1] == '\'')) i--
        val w = t.substring(i).lowercase()
        return w.ifEmpty { null }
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
        val fixed = d.corrector.correct(lower, activeLang())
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
    private fun refreshTyping() {
        if (!::view.isInitialized || composing != null || listening) return
        val gen = ++generation
        val d = data
        if (d == null || !fieldAllowsCorrection || emoji) { showTyping(null, emptyList(), emptyList(), false); return }
        val wb = wordBeforeCursor()
        if (wb == null) {
            // after a space: suggest the next word
            val prev = previousWordForPrediction()
            val nw = nextWords
            if (prev == null || nw == null) { showTyping(null, emptyList(), emptyList(), false); return }
            val cap = shift > 0
            val next = nw.suggest(prev, 3, norwegian).map { cased(it, cap, shift == 2) }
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
            for (c in d.lex.completions(lower, 3, activeLang())) add(matchCase(c, word), matchCase(c, word))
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

    override fun onText(text: String, fromFlick: Boolean) {
        val ic = currentInputConnection ?: return
        lastCorrection = null
        val wasSwipe = composing != null
        commitComposing()
        val isLetter = text.isNotEmpty() && text[0].isLetter()
        val isPunct = text.length == 1 && text[0] in ".,!?:;"
        if (isPunct) {
            if (!wasSwipe) applyCorrection(text)
            lastWord = null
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
        ic.commitText(out, 1)
        useShiftOnce()
        updateAutoCaps()
    }

    override fun onSwipe(path: FloatArray) {
        val ic = currentInputConnection ?: return
        val dec = data?.decoder ?: return
        lastCorrection = null
        spaceJustTyped = false
        val words = dec.decode(path, 4, activeLang())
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
            lastWord = null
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
        lastCorrection = null
        spaceJustTyped = false
        lastWord = null
        commitComposing()
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(code) }
    }

    override fun onDeleteTap() {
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
        val word = composing
        if (word != null) {
            // Undo the whole swiped word (and the space put before it).
            ic.setComposingText("", 1)
            ic.finishComposingText()
            composing = null
            options = emptyList()
            view.candidates = options
            if (addedSpace) {
                val b = ic.getTextBeforeCursor(1, 0)
                if (b != null && b.toString() == " ") ic.deleteSurroundingText(1, 0)
            }
            restoreText = (if (addedSpace) " " else "") + word
            addedSpace = false
        } else {
            val sel = ic.getSelectedText(0)
            if (!sel.isNullOrEmpty()) ic.commitText("", 1)
            else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        }
        lastWord = null
        updateAutoCaps()
    }

    override fun onDeleteRepeat() {
        lastCorrection = null
        spaceJustTyped = false
        lastWord = null
        commitComposing()
        sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    /** Characters covering the last [n] words before the cursor (with their spaces). */
    private fun lastWords(n: Int): String {
        val text = currentInputConnection?.getTextBeforeCursor(1000, 0)?.toString() ?: return ""
        var i = text.length
        repeat(n) {
            while (i > 0 && text[i - 1].isWhitespace()) i--
            while (i > 0 && !text[i - 1].isWhitespace()) i--
        }
        return text.substring(i)
    }

    override fun onDeleteWordsPreview(words: Int): String {
        commitComposing()
        return lastWords(words).trim()
    }

    override fun onDeleteWordsCommit(words: Int) {
        val ic = currentInputConnection ?: return
        lastCorrection = null
        spaceJustTyped = false
        lastWord = null
        commitComposing()
        val chunk = lastWords(words)
        if (chunk.isEmpty()) return
        ic.deleteSurroundingText(chunk.length, 0)
        restoreText = chunk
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
        val ic = currentInputConnection ?: return
        lastCorrection = null
        spaceJustTyped = false
        commitComposing()
        wordBeforeCursor()?.let { completed(it.first) }
        lastWord = null
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        if (!noAction && !multiLine && action != EditorInfo.IME_ACTION_NONE &&
            action != EditorInfo.IME_ACTION_UNSPECIFIED) {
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
        emoji = false
        applyLayout()
        updateAutoCaps()
        refreshTyping()
    }

    override fun onEmojiPanel() {
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        emoji = true
        applyLayout()
    }

    override fun onEmoji(emoji: String) {
        val ic = currentInputConnection ?: return
        commitComposing()
        lastCorrection = null
        spaceJustTyped = false
        ic.commitText(emoji, 1)
        recentEmoji = (listOf(emoji) + recentEmoji.filter { it != emoji }).take(40)
        prefs().edit().putString("recent_emoji", recentEmoji.joinToString(" ")).apply()
        // keep the current page in place; recents refresh next time the panel opens
    }

    override fun onLanguage() {
        commitComposing()
        norwegian = !norwegian
        prefs().edit().putBoolean("norwegian", norwegian).apply()
        lastCorrection = null
        fixCache = null
        if (unsaved > 0) saveLearning()
        loadData()
        applyLayout()
        refreshTyping()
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
        lastWord = null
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
        recognizer?.destroy()
        loader.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }
}
