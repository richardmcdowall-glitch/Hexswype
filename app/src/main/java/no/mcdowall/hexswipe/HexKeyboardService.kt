package no.mcdowall.hexswipe

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.Executors

class HexKeyboardService : InputMethodService(), KeyboardActions {

    private lateinit var view: HexKeyboardView
    private var norwegian = false
    private var symbols = false
    private var shift = 0
    private var lastShiftTap = 0L
    private var lastSpace = 0L

    // swipe word currently shown as composing text (can still be swapped from the bar)
    private var composing: String? = null
    private var options: List<String> = emptyList()
    private var addedSpace = false
    private var restoreText: String? = null

    private val decoders = HashMap<Boolean, SwipeDecoder>()
    private val loader = Executors.newSingleThreadExecutor()

    override fun onCreate() {
        super.onCreate()
        norwegian = prefs().getBoolean("norwegian", false)
        loadDecoder(norwegian)
    }

    private fun prefs() = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)

    private fun loadDecoder(no: Boolean) {
        loader.execute {
            if (synchronized(decoders) { decoders.containsKey(no) }) return@execute
            val pos = HashMap<Char, Pair<Float, Float>>()
            for (k in HexLayout.letters()) if (k.type == KType.LETTER) pos[k.label[0]] = k.cx to k.cy
            // Norwegian letters live on hold, so a swipe passes over o / a for them.
            pos['ø'] = pos.getValue('o'); pos['å'] = pos.getValue('a'); pos['æ'] = pos.getValue('a')
            val file = if (no) "words_nb.txt" else "words_en.txt"
            val d = assets.open(file).use { SwipeDecoder(it, pos) }
            // keep only one dictionary in memory
            synchronized(decoders) { decoders.clear(); decoders[no] = d }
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
        composing = null
        options = emptyList()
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
        }
    }

    private fun applyLayout() {
        if (!::view.isInitialized) return
        view.keys = if (symbols) HexLayout.symbols() else HexLayout.letters()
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

    // ---------------------------------------------------------------- actions

    override fun onText(text: String, fromFlick: Boolean) {
        val ic = currentInputConnection ?: return
        val wasSwipe = composing != null
        commitComposing()
        val isLetter = text.isNotEmpty() && text[0].isLetter()
        // A letter typed straight after a swiped word starts a new word.
        if (wasSwipe && isLetter) ic.commitText(" ", 1)
        val out = if (isLetter && shift > 0 && !fromFlick) text.uppercase() else text
        ic.commitText(out, 1)
        useShiftOnce()
        updateAutoCaps()
    }

    override fun onSwipe(path: FloatArray) {
        val ic = currentInputConnection ?: return
        val dec = synchronized(decoders) { decoders[norwegian] } ?: return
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
        if (composing == null || index !in options.indices) return
        val picked = options[index]
        composing = picked
        ic.setComposingText(picked, 1)
        // move the picked word to the front so the bar shows it as chosen
        options = listOf(options[index]) + options.filterIndexed { i, _ -> i != index }
        view.candidates = options
    }

    override fun onSpace() {
        val ic = currentInputConnection ?: return
        commitComposing()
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
        commitComposing()
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(code) }
    }

    override fun onDeleteTap() {
        val ic = currentInputConnection ?: return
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
        commitComposing()
        ic.commitText(t, 1)
        restoreText = null
        updateAutoCaps()
    }

    override fun onEnter() {
        val ic = currentInputConnection ?: return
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
        applyLayout()
    }

    override fun onLetters() {
        symbols = false
        applyLayout()
        updateAutoCaps()
    }

    override fun onSwitchKeyboard() {
        commitComposing()
        if (Build.VERSION.SDK_INT >= 28) {
            if (!switchToNextInputMethod(false)) showPicker()
        } else showPicker()
    }

    private fun showPicker() {
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
    }

    override fun onLanguage() {
        commitComposing()
        norwegian = !norwegian
        prefs().edit().putBoolean("norwegian", norwegian).apply()
        loadDecoder(norwegian)
        applyLayout()
    }

    override fun onDestroy() {
        loader.shutdownNow()
        super.onDestroy()
    }
}
