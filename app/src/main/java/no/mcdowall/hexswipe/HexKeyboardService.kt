package no.mcdowall.hexswipe

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import java.util.concurrent.Executors

class HexKeyboardService : InputMethodService(), KeyboardActions {

    private lateinit var view: HexKeyboardView
    private var norwegian = false
    private var symbols = false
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

    // dictionary, swipe decoder and corrector for the active language
    private class LangData(val lex: Lexicon, val decoder: SwipeDecoder, val corrector: Corrector)
    private val langs = HashMap<Boolean, LangData>()
    private val loader = Executors.newSingleThreadExecutor()
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // autocorrect state
    private var autocorrect = true
    private var fieldAllowsCorrection = true
    private var typedWord: String? = null                 // tapped word the bar refers to
    private var typingOptions: List<String> = emptyList() // what each bar slot inserts
    private var lastCorrection: Triple<String, String, String>? = null  // typed, fixed, separator
    private val learned = HashSet<String>()
    @Volatile private var generation = 0
    @Volatile private var fixCache: Pair<String, String?>? = null

    override fun onCreate() {
        super.onCreate()
        norwegian = prefs().getBoolean("norwegian", false)
        loadDecoder(norwegian)
        loadLearned()
        recentEmoji = (prefs().getString("recent_emoji", "") ?: "").split(" ").filter { it.isNotEmpty() }
    }

    private fun lang(): LangData? = synchronized(langs) { langs[norwegian] }

    private fun learnedKey() = if (norwegian) "learned_no" else "learned_en"

    private fun loadLearned() {
        learned.clear()
        learned.addAll(prefs().getStringSet(learnedKey(), emptySet()) ?: emptySet())
    }

    /** Remember a word the user undid, so it is never corrected again. */
    private fun learn(word: String) {
        if (word.isEmpty() || !learned.add(word)) return
        prefs().edit().putStringSet(learnedKey(), HashSet(learned)).apply()
    }

    private fun prefs() = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)

    private fun loadDecoder(no: Boolean) {
        loader.execute {
            if (synchronized(langs) { langs.containsKey(no) }) return@execute
            val pos = HashMap<Char, Pair<Float, Float>>()
            for (k in HexLayout.letters()) if (k.type == KType.LETTER) pos[k.label[0]] = k.cx to k.cy
            // Norwegian letters live on hold, so a swipe passes over o / a for them.
            pos['ø'] = pos.getValue('o'); pos['å'] = pos.getValue('a'); pos['æ'] = pos.getValue('a')
            val file = if (no) "words_nb.txt" else "words_en.txt"
            val lex = assets.open(file).use { Lexicon(it) }
            val data = LangData(lex, SwipeDecoder(lex, pos), Corrector(lex, pos))
            // keep only one dictionary in memory
            synchronized(langs) { langs.clear(); langs[no] = data }
        }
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
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        commitComposing()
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
        view.keys = if (symbols) HexLayout.symbols() else HexLayout.letters(norwegian)
        view.emojiRecents = recentEmoji
        view.emojiMode = emoji
        view.languageLabel = if (norwegian) "NO" else "EN"
        view.shiftState = if (symbols) 0 else shift
        view.candidates = options
    }

    // ---------------------------------------------------------------- helpers

    private fun commitComposing() {
        if (composing != null) currentInputConnection?.finishComposingText()
        composing = null
        options = emptyList()
        if (::view.isInitialized) view.candidates = options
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

    private fun cased(word: String, cap: Boolean, all: Boolean): String {
        var w = word
        if (!norwegian && (w == "i" || w.startsWith("i'"))) w = "I" + w.substring(1)
        return when {
            all -> w.uppercase()
            cap -> w.replaceFirstChar { it.uppercaseChar() }
            else -> w
        }
    }

    // ---------------------------------------------------------------- autocorrect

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

    private fun atSentenceStart(before: String): Boolean {
        val t = before.trimEnd(' ', '\t')
        return t.isEmpty() || t.last() in ".!?\n"
    }

    /** Copy the capitalisation of [like] onto [word]; English "i" is always "I". */
    private fun matchCase(word: String, like: String): String {
        var w = word
        if (!norwegian && (w == "i" || w.startsWith("i'"))) w = "I" + w.substring(1)
        return when {
            like.length > 1 && like.all { !it.isLetter() || it.isUpperCase() } -> w.uppercase()
            like[0].isUpperCase() -> w.replaceFirstChar { it.uppercaseChar() }
            else -> w
        }
    }

    /** What the typed word should become on space, or null to leave it. */
    private fun correctionFor(word: String, before: String, data: LangData): String? {
        if (!autocorrect || !fieldAllowsCorrection) return null
        if (word.any { it.isDigit() }) return null
        if (word.length > 1 && word.all { !it.isLetter() || it.isUpperCase() }) return null  // HSØ, NAV
        if (word.drop(1).any { it.isUpperCase() }) return null                            // iPhone
        val lower = word.lowercase()
        if (lower in learned) return null
        if (word[0].isUpperCase() && !atSentenceStart(before)) return null                // a name
        val fixed = data.corrector.correct(lower)
            ?: lower.takeIf { !norwegian && (it == "i" || it.startsWith("i'")) }
            ?: return null
        val out = matchCase(fixed, word)
        return if (out == word) null else out
    }

    private fun cacheKey(word: String, before: String) = before.takeLast(3) + "|" + word

    /** Update the suggestion bar for the word being tapped (work done off the UI thread). */
    private fun refreshTyping() {
        if (!::view.isInitialized || composing != null) return
        val gen = ++generation
        val data = lang()
        val wb = if (data != null && fieldAllowsCorrection) wordBeforeCursor() else null
        if (data == null || wb == null) {
            typedWord = null; typingOptions = emptyList(); view.candidates = emptyList()
            return
        }
        val (word, before) = wb
        worker.execute {
            val lower = word.lowercase()
            val fix = correctionFor(word, before, data)
            fixCache = cacheKey(word, before) to fix
            val known = data.lex.contains(lower) || lower in learned
            val opts = ArrayList<String>()
            val shown = ArrayList<String>()
            fun add(value: String, label: String) {
                if (value !in opts && opts.size < 3) { opts += value; shown += label }
            }
            if (fix != null) add(fix, fix)
            add(word, if (known || fix == null) word else "“$word”")
            for (c in data.lex.completions(lower, 3)) add(matchCase(c, word), matchCase(c, word))
            main.post {
                if (gen != generation || composing != null) return@post
                typedWord = word
                typingOptions = opts
                view.candidates = shown
            }
        }
    }

    /** Fix the word before the cursor, just before a space or punctuation [sep] is typed. */
    private fun applyCorrection(sep: String) {
        val ic = currentInputConnection ?: return
        val data = lang() ?: return
        val (word, before) = wordBeforeCursor() ?: return
        val key = cacheKey(word, before)
        val cached = fixCache
        val fix = if (cached != null && cached.first == key) cached.second else correctionFor(word, before, data)
        if (fix == null) return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText(fix, 1)
        ic.endBatchEdit()
        lastCorrection = Triple(word, fix, sep)
    }

    // ---------------------------------------------------------------- actions

    override fun onText(text: String, fromFlick: Boolean) {
        val ic = currentInputConnection ?: return
        lastCorrection = null
        val wasSwipe = composing != null
        commitComposing()
        val isLetter = text.isNotEmpty() && text[0].isLetter()
        if (!wasSwipe && text.length == 1 && text[0] in ".,!?:;") applyCorrection(text)
        // A letter typed straight after a swiped word starts a new word.
        if (wasSwipe && isLetter) ic.commitText(" ", 1)
        val out = if (isLetter && shift > 0 && !fromFlick) text.uppercase() else text
        ic.commitText(out, 1)
        useShiftOnce()
        updateAutoCaps()
    }

    override fun onSwipe(path: FloatArray) {
        val ic = currentInputConnection ?: return
        val dec = lang()?.decoder ?: return
        lastCorrection = null
        val words = dec.decode(path)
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

    /** Tap on the bar while tapping letters: put that word in, plus a space. */
    private fun pickTyped(index: Int) {
        val ic = currentInputConnection ?: return
        val word = typedWord ?: return
        if (index !in typingOptions.indices) return
        val chosen = typingOptions[index]
        ic.beginBatchEdit()
        ic.deleteSurroundingText(word.length, 0)
        ic.commitText("$chosen ", 1)
        ic.endBatchEdit()
        // picking your own spelling teaches it
        if (chosen == word) lang()?.let { if (!it.lex.contains(word.lowercase())) learn(word.lowercase()) }
        lastCorrection = null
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
            ic.deleteSurroundingText(1, 0)
            ic.commitText(". ", 1)
            lastSpace = 0
        } else {
            ic.commitText(" ", 1)
            lastSpace = now
        }
        updateAutoCaps()
    }

    override fun onCursor(steps: Int) {
        lastCorrection = null
        commitComposing()
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(code) }
    }

    override fun onDeleteTap() {
        val ic = currentInputConnection ?: return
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
        updateAutoCaps()
    }

    override fun onDeleteRepeat() {
        lastCorrection = null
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
        commitComposing()
        ic.commitText(t, 1)
        restoreText = null
        updateAutoCaps()
    }

    override fun onEnter() {
        val ic = currentInputConnection ?: return
        lastCorrection = null
        commitComposing()
        val info = currentInputEditorInfo
        val action = (info?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine = ((info?.inputType ?: 0) and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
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
        emoji = false
        applyLayout()
    }

    override fun onLetters() {
        symbols = false
        emoji = false
        applyLayout()
        updateAutoCaps()
    }

    override fun onEmojiPanel() {
        commitComposing()
        lastCorrection = null
        emoji = true
        applyLayout()
    }

    override fun onEmoji(emoji: String) {
        val ic = currentInputConnection ?: return
        commitComposing()
        lastCorrection = null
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
        loadDecoder(norwegian)
        loadLearned()
        applyLayout()
    }

    override fun onDestroy() {
        loader.shutdownNow()
        worker.shutdownNow()
        super.onDestroy()
    }
}
