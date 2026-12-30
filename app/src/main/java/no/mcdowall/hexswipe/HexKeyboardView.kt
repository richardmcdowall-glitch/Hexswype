package no.mcdowall.hexswipe

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** Everything the view reports back to the keyboard service. */
interface KeyboardActions {
    fun onText(text: String, fromFlick: Boolean = false)
    fun onTap(key: Key)                    // a plain tap: the service may cycle (l, ll, (, ) …)
    fun onQuill()                          // 🪶: handwriting pad on/off
    fun onSwipe(path: FloatArray)
    fun onSpace()
    fun onCursor(steps: Int)
    fun onDeleteTap()
    fun onDeleteChars(count: Int)          // live delete while dragging left from delete
    fun onDeleteDragEnd()
    fun onRestorePreview(): String?
    fun onRestore()
    fun onCtrl(id: String)                 // hold 🧮 (Ctrl) + a letter: copy, paste, translate …
    fun onSelectBy(steps: Int)             // drag ↔ while Ctrl is on: grow / shrink the highlight
    fun onReview()                         // hold ⏎: go through the text word by word
    fun onNumKey(p: String)                // number pad overlay (hold ↔): digits, + − × / % ( ) = . , £€$
    fun onSettingsPanel()                  // ⚙ top-left corner
    fun onWords()                          // 📖 top-right corner: My words in the app
    fun onCalcType(text: String)           // calculator Insert: the answer goes into the text
    fun onCalcAmp()                        // number pad: hold . , for &
    fun onCalcClosed()                     // number pad closed: a space goes after what it typed
    fun onMenu(id: String)
    fun onSpaceDoubleTap()                 // double-tap ↔: cursor (trackpad) mode on
    fun onPadMove(dx: Int, dy: Int)        // trackpad mode: letters across, lines up/down
    fun onPadEnd()                         // double-tap in cursor mode: off
    fun onInk(strokes: List<FloatArray>, width: Float, height: Float)
    fun onHandwritingKey(id: String)
    fun onEnter()
    fun onShift()
    fun onSymbols()
    fun onMoreSymbols()
    fun onLetters()
    fun onEmoji(emoji: String)
    fun onEmojiClear()                     // tap the search word in the bar: clear it
    fun onEmojiGrid()                      // ▦ at the end of the search bar: all emoji
    fun onCandidate(index: Int)
    fun onLanguage()
    fun onVoice()
}

@SuppressLint("ViewConstructor")
class HexKeyboardView(context: Context, private val actions: KeyboardActions) : View(context) {

    // ---- state set by the service ----
    var keys: List<Key> = emptyList()
        set(v) { field = v; invalidate() }
    var shiftState = 0            // 0 off, 1 next letter, 2 caps lock
        set(v) { field = v; invalidate() }
    var candidates: List<String> = emptyList()
        set(v) { field = v; invalidate() }
    var languageLabel = "EN"
        set(v) { field = v; invalidate() }
    var emojiMode = false
        set(v) {
            if (v && !field) emojiPage = if (emojiRecents.isNotEmpty()) -1 else 0
            field = v; invalidate()
        }
    var emojiRecents: List<String> = emptyList()
        set(v) { field = v; invalidate() }
    private var emojiPage = 0                      // -1 = recently used
    var emojiSearch: String? = null                // 🔍 emoji search: what you've typed (letters go here, not into the text)
        set(v) { field = v; invalidate() }
    var emojiHits: List<String> = emptyList()
        set(v) { field = v; invalidate() }
    var highlightFirst = false                     // first suggestion is an autocorrection (shown blue)
        set(v) { field = v; invalidate() }
    var listening = false                          // voice typing active
        set(v) { field = v; invalidate() }
    var barMessage: String? = null                 // voice / status text in the bar
        set(v) { field = v; invalidate() }
    var menuPage = 0                               // 0 none, 2 clipboard history (Ctrl + K), 3 ⚙ settings, 4 review
        set(v) { field = v; invalidate() }

    /** What the word-by-word review (hold ⏎) shows. */
    class ReviewView(val before: String, val word: String, val after: String, val number: Int, val total: Int,
                     val options: List<String>, val unknown: Boolean)
    var review: ReviewView? = null
        set(v) { field = v; invalidate() }
    var clips: List<String> = emptyList()
    var padMode = 0                                // 0 off, 1 cursor mode (double-tap ↔)
        set(v) { field = v; invalidate() }
    var floatCard = 0                              // 0 none, 1 calculator (tap 🧮)
        set(v) {
            if (v == 1 && field != 1) calcExpr = ""
            field = v; floatTarget = null; invalidate()
        }
    var numPad = false                             // hold ↔: numbers drawn over the keys
        set(v) {
            if (field && !v) actions.onCalcClosed()
            field = v; invalidate()
        }
    var cleanSpace = true                          // ignore brushes on the space bar
    var settings: List<Pair<String, Boolean>> = emptyList()   // ⚙ panel switches (id, on)
    var holdMs = 250L                              // long-press delay (set in the app; space/Enter +100 ms)
    var handwriting = false                        // writing pad instead of keys
        set(v) { field = v; clearInk() }
    var handwritingHint = "Write here"

    // ---- geometry ----
    private var u = 1f            // pixels per key unit
    private var barH = 1f         // suggestion bar height in px
    private var padX = 0f
    private val langW get() = 1.1f * u
    private val micW get() = 0.95f * u
    private var letterSize = 1f

    // ---- paints ----
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val hexPaint = Paint(Paint.ANTI_ALIAS_FLAG)    // keys, with softened corners
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER
    }
    private val smallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(135, 135, 142); textAlign = Paint.Align.CENTER }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = Color.argb(200, 90, 150, 255)
    }
    private val hexPath = Path()
    private val trail = Path()

    private val cKey = Color.rgb(58, 58, 60)
    private val cKeyPressed = Color.rgb(62, 84, 128)      // light blue tint
    private val cAccent = Color.rgb(120, 160, 255)
    private val cCalc = Color.rgb(236, 214, 132)           // yellow: space bars, = on the calculator
    private val cMenu = Color.rgb(98, 98, 104)            // lighter grey: Enter, &() and punctuation – keys with something extra on hold
    private val cSelected = Color.rgb(30, 98, 168)        // blue: caps lock, chosen item in a hold menu
    private val cOnYellow = Color.rgb(40, 36, 20)
    private val cSplitTop = Color.rgb(80, 80, 84)

    // ---- touch state ----
    private enum class Mode { NONE, KEY, SWIPE, SPACE_DRAG, DELETE, DELETE_DRAG, DONE, BAR, CHOOSER, EMOJI, PANEL, INK, PAD, FLOAT }

    // double-tap detection for the space bars and for leaving trackpad mode
    private var lastSpaceTap = 0L
    private var lastPadTap = 0L
    private var padSentX = 0
    private var padSentY = 0

    // handwriting strokes: x, y, t triples in pixels / ms
    private val strokes = ArrayList<ArrayList<Float>>()
    private var inkStart = 0L
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = Color.WHITE
    }
    private val inkPath = Path()
    private val sendInk = Runnable {
        if (strokes.isNotEmpty()) actions.onInk(strokes.map { it.toFloatArray() }, width.toFloat(), inkBottom() - barH)
    }

    fun clearInk() {
        strokes.clear()
        uiHandler.removeCallbacks(sendInk)
        invalidate()
    }

    private fun inkBottom() = barH + HexLayout.HEIGHT * u - 0.8f * u

    // ---- floating cards ----
    private var floatTarget: PanelButton? = null
    private var calcExpr = ""                     // the sum being built (calculator mode)
    private var calcShift = 0f                    // sideways position after dragging the display (px)
    private var dragFromX = 0f
    private var dragFromShift = 0f

    // buttons of the clipboard panel
    private class PanelButton(val id: String, val icon: String, val label: String, val rect: RectF)
    private var panelTarget: PanelButton? = null
    // Ctrl: 0 off, 1 while 🧮 is held, 2 on after letting go (until a faded key or 🧮 again)
    var ctrl = 0
        set(v) { field = v; invalidate() }

    // what a touch on the emoji panel hit
    private class EmojiTarget(val kind: Int, val value: String = "", val page: Int = 0, val rect: RectF)
    private var emojiTarget: EmojiTarget? = null
    private var mode = Mode.NONE
    private var pointerId = -1
    private var downKey: Key? = null
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private val path = ArrayList<Float>()        // key units
    private val swipeKeys = LinkedHashSet<Key>()
    private var cursorSteps = 0
    private var deleteCount = 0
    private var lastDragX = 0f         // where the cursor drag is, for the edge repeat
    private var cursorTicks = 0        // edge-hold repeats for the cursor key
    private val edgeCursor = object : Runnable {
        override fun run() {
            if (mode != Mode.SPACE_DRAG) return
            val step = when {
                lastDragX < 0.45f -> -1
                lastDragX > HexLayout.WIDTH - 0.45f -> 1
                else -> { cursorTicks = 0; return }
            }
            if (ctrl > 0) actions.onSelectBy(step) else actions.onCursor(step)
            cursorTicks++
            uiHandler.postDelayed(this, maxOf(35L, 200L - cursorTicks * 15L))   // speeds up while held
        }
    }
    private var restoreArmed = false
    private var preview: String? = null           // text shown in the bar during delete gestures
    private var pressed: Key? = null
    // hold chooser (e.g. å / æ on a)
    private var choices: List<String> = emptyList()
    private var choice = 0
    private var chooserLeft = 0f                  // key units
    private val chooserW = 0.85f                  // width of one option, key units

    private val uiHandler = Handler(Looper.getMainLooper())
    private val longPress = Runnable { fireLongPress() }
    // hold ↔: the number pad over the keys (letting go doesn't type a space)
    private var padFromSpace = false
    private var calcHeld = false                  // 🧮 is being held as Ctrl
    // hold ⏎: the word-by-word review
    private var enterArmed = false
    private val enterHold = Runnable {
        if (mode == Mode.KEY) { enterArmed = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }
    private val spaceHold = Runnable {
        if (mode == Mode.KEY) { numPad = true; padFromSpace = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    // ---------------------------------------------------------------- layout

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = View.MeasureSpec.getSize(widthMeasureSpec)
        val unit = w / (HexLayout.WIDTH + 0.1f)
        val h = (unit * 0.62f + unit * HexLayout.HEIGHT + unit * 0.12f).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        u = w / (HexLayout.WIDTH + 0.1f)
        padX = 0.05f * u
        barH = 0.62f * u
        trailPaint.strokeWidth = 0.09f * u
        inkPaint.strokeWidth = 0.07f * u
        letterSize = 0.38f * u
        textPaint.textSize = letterSize
        smallPaint.textSize = 0.2f * u
        hexPaint.pathEffect = CornerPathEffect(0.09f * u)
    }

    private fun px(x: Float) = padX + x * u
    private fun py(y: Float) = barH + y * u
    private fun ux(x: Float) = (x - padX) / u
    private fun uy(y: Float) = (y - barH) / u

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        drawBar(canvas)
        if (menuPage > 0) { drawPanel(canvas); return }
        if (handwriting) { drawHandwriting(canvas); return }
        if (emojiMode) { drawEmoji(canvas); return }
        for (k in keys) drawKey(canvas, k)
        if (mode == Mode.SWIPE && path.size >= 4) {
            trail.reset()
            trail.moveTo(px(path[0]), py(path[1]))
            var i = 2
            while (i < path.size) { trail.lineTo(px(path[i]), py(path[i + 1])); i += 2 }
            canvas.drawPath(trail, trailPaint)
        }
        if (mode == Mode.CHOOSER) drawChooser(canvas)
        if (mode == Mode.KEY) drawBubble(canvas)
        if (padMode > 0) drawPadOverlay(canvas)
        if (floatCard > 0) drawFloatCard(canvas)
    }

    /** Trackpad mode: the keys dim and the whole keyboard becomes a pad. */
    private fun drawPadOverlay(canvas: Canvas) {
        val top = barH
        val bottom = barH + HexLayout.HEIGHT * u + 0.12f * u
        keyPaint.color = Color.argb(205, 10, 18, 40)
        canvas.drawRect(0f, top, width.toFloat(), bottom, keyPaint)
        val size = textPaint.textSize
        textPaint.textSize = 0.5f * u
        val midY = (top + bottom) / 2f
        canvas.drawText("↔  drag to move", width / 2f, midY - 0.1f * u, textPaint)
        textPaint.textSize = 0.28f * u
        textPaint.color = Color.rgb(200, 200, 210)
        canvas.drawText("across = letters · up/down = lines · double-tap to finish", width / 2f, midY + 0.55f * u, textPaint)
        textPaint.color = Color.WHITE
        textPaint.textSize = size
    }

    /** Letter preview above the thumb. */
    private fun drawBubble(canvas: Canvas) {
        val k = downKey ?: return
        if (k.type != KType.LETTER && k.type != KType.CHAR) return
        val cx = px(k.cx).coerceIn(0.45f * u, width - 0.45f * u)
        val bottom = py(k.cy) - 0.42f * u
        val top = maxOf(0f, bottom - 0.8f * u)
        val r = RectF(cx - 0.4f * u, top, cx + 0.4f * u, top + 0.8f * u)
        keyPaint.color = Color.rgb(85, 85, 92)
        canvas.drawRoundRect(r, 0.14f * u, 0.14f * u, keyPaint)
        val label = if (k.type == KType.LETTER && shiftState > 0) k.label.uppercase() else k.label
        textPaint.textSize = 0.55f * u
        canvas.drawText(label, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        textPaint.textSize = letterSize
    }

    // ---------------------------------------------------------------- handwriting pad

    private fun hwButtons(): List<PanelButton> {
        val top = inkBottom()
        val rowH = 0.8f * u
        val gap = 0.08f * u
        val w = width / 4f
        return listOf("abc" to "⌨  ABC", "space" to "␣  space", "del" to "⌫", "enter" to "⏎").mapIndexed { i, (id, label) ->
            PanelButton(id, label, label, RectF(i * w + gap, top + gap, (i + 1) * w - gap, top + rowH - gap))
        }
    }

    private fun drawHandwriting(canvas: Canvas) {
        keyPaint.color = Color.rgb(24, 24, 26)
        canvas.drawRoundRect(RectF(0.1f * u, barH + 0.1f * u, width - 0.1f * u, inkBottom() - 0.05f * u), 0.2f * u, 0.2f * u, keyPaint)
        if (strokes.isEmpty()) {
            val size = textPaint.textSize
            textPaint.textSize = 0.32f * u
            textPaint.color = Color.rgb(110, 110, 116)
            canvas.drawText(handwritingHint, width / 2f, (barH + inkBottom()) / 2f, textPaint)
            textPaint.color = Color.WHITE
            textPaint.textSize = size
        }
        for (st in strokes) {
            if (st.size < 3) continue
            inkPath.reset()
            inkPath.moveTo(st[0], st[1])
            var i = 3
            while (i + 1 < st.size) { inkPath.lineTo(st[i], st[i + 1]); i += 3 }
            if (st.size == 3) inkPath.lineTo(st[0] + 0.5f, st[1])
            canvas.drawPath(inkPath, inkPaint)
        }
        val pt = panelTarget
        val size = textPaint.textSize
        textPaint.textSize = 0.3f * u
        for (b in hwButtons()) {
            keyPaint.color = if (pt != null && pt.id == b.id) cKeyPressed else if (b.id == "enter") cMenu else cKey
            canvas.drawRoundRect(b.rect, 0.15f * u, 0.15f * u, keyPaint)
            canvas.drawText(b.label, b.rect.centerX(), b.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
        textPaint.textSize = size
    }

    // ---------------------------------------------------------------- floating cards

    private fun cardRect(): RectF {
        val w = width * 0.96f
        val h = HexLayout.HEIGHT * u
        val maxShift = (width - w) / 2f - 0.05f * u
        calcShift = calcShift.coerceIn(-maxShift, maxShift)
        val left = (width - w) / 2f + calcShift
        return RectF(left, barH + 0.06f * u, left + w, barH + 0.06f * u + h)
    }

    private fun floatButtons(): List<PanelButton> {
        val out = ArrayList<PanelButton>()
        val c = cardRect()
        val g = 0.06f * u
        run {
            // top row: Insert, close
            val topH = 0.48f * u
            val third = c.width() / 3f
            out += PanelButton("insert", "", "Insert ⤓",
                RectF(c.left + g, c.top + g, c.right - third * 0.6f - g, c.top + topH))
            out += PanelButton("close", "", "✕", RectF(c.right - third * 0.6f + g, c.top + g, c.right - g, c.top + topH))
            // display (drag it to move the card)
            val dispTop = c.top + topH + g
            val dispBottom = dispTop + 0.62f * u
            out += PanelButton("display", "", "", RectF(c.left + g, dispTop, c.right - g, dispBottom))
            // keys
            val rows = listOf(
                listOf("C", "( )", "%", "/"),
                listOf("1", "2", "3", "×"),               // phone order: 1 2 3 at the top
                listOf("4", "5", "6", "−"),
                listOf("7", "8", "9", "+"),
                listOf(",", "0", "⌫", "=")
            )
            val gridTop = dispBottom + g
            val cellW = (c.width() - g) / 4f
            val cellH = (c.bottom - g - gridTop) / rows.size
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { col, label ->
                    val l = c.left + g + col * cellW
                    val t = gridTop + r * cellH
                    out += PanelButton(label, "", label, RectF(l, t, l + cellW - g, t + cellH - g))
                }
            }
        }
        return out
    }

    private fun drawFloatCard(canvas: Canvas) {
        // dim the keys behind the card
        keyPaint.color = Color.argb(150, 0, 0, 0)
        canvas.drawRect(0f, barH, width.toFloat(), height.toFloat(), keyPaint)
        val c = cardRect()
        keyPaint.color = Color.rgb(24, 24, 28)
        canvas.drawRoundRect(c, 0.25f * u, 0.25f * u, keyPaint)
        keyPaint.color = Color.rgb(70, 70, 80)
        keyPaint.style = Paint.Style.STROKE; keyPaint.strokeWidth = 2f
        canvas.drawRoundRect(c, 0.25f * u, 0.25f * u, keyPaint)
        keyPaint.style = Paint.Style.FILL
        val size = textPaint.textSize
        val pressedId = floatTarget?.id
        val round = CornerPathEffect(0.14f * u)          // soft corners on the hex keys
        for (b in floatButtons()) {
            val r = b.rect
            if (b.id == "display") {
                keyPaint.color = Color.rgb(12, 14, 16)
                canvas.drawRoundRect(r, 0.14f * u, 0.14f * u, keyPaint)
                drawCalcDisplay(canvas, r)
                continue
            }
            keyPaint.color = when {
                pressedId == b.id -> cKeyPressed
                b.id == "=" -> cCalc
                b.id in setOf("/", "×", "−", "+", "%", "( )") -> Color.rgb(52, 62, 92)
                b.id == "close" -> Color.rgb(60, 40, 44)
                b.id == "insert" -> Color.rgb(48, 48, 56)
                else -> cKey
            }
            wideHex(r); keyPaint.pathEffect = round; canvas.drawPath(hexPath, keyPaint); keyPaint.pathEffect = null   // rounded hexes
            textPaint.textSize = if (b.label.length > 3) 0.26f * u else 0.36f * u
            textPaint.color = if (b.id == "=") Color.rgb(30, 24, 6) else Color.WHITE
            canvas.drawText(b.label, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
            textPaint.color = Color.WHITE
        }
        textPaint.textSize = size
    }

    private fun drawCalcDisplay(canvas: Canvas, r: RectF) {
        val size = textPaint.textSize
        textPaint.textAlign = Paint.Align.RIGHT
        run {
            val shown = calcExpr.replace("-", "−").ifEmpty { "0" }
            textPaint.textSize = 0.42f * u
            textPaint.color = Color.WHITE
            canvas.drawText(ellipsize(shown, r.width() - 0.3f * u), r.right - 0.15f * u, r.centerY() + 0.02f * u, textPaint)
            calcResult()?.let {
                textPaint.textSize = 0.22f * u
                textPaint.color = cCalc
                canvas.drawText("= $it", r.right - 0.15f * u, r.bottom - 0.08f * u, textPaint)
            }
        }
        textPaint.color = Color.WHITE
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = size
    }

    /** The live answer, when the sum has an operator and works out. */
    private fun calcResult(): String? {
        if (calcExpr.none { it in "+-×÷/%" }) return null
        val v = Calculator.evaluate(calcExpr) ?: return null
        return Calculator.format(v, languageLabel == "NO" || calcExpr.contains(','))
    }

    private fun floatTap(id: String) {
        when {
            id == "close" -> floatCard = 0
            id == "display" -> Unit
            id == "insert" -> {
                val out = calcResult() ?: calcExpr
                if (out.isNotEmpty()) { actions.onCalcType(out); actions.onCalcClosed() }   // answer, spaced
                calcExpr = ""
                floatCard = 0
            }
            else -> {
                // Calc mode: build the sum
                calcExpr = when (id) {
                    "C" -> ""
                    "⌫" -> calcExpr.dropLast(1)
                    "=" -> calcResult() ?: calcExpr
                    "( )" -> {
                        val open = calcExpr.count { it == '(' } > calcExpr.count { it == ')' }
                        calcExpr + if (open && calcExpr.isNotEmpty() && (calcExpr.last().isDigit() || calcExpr.last() == ')')) ")" else "("
                    }
                    "−" -> "$calcExpr-"
                    else -> calcExpr + id
                }
                invalidate()
            }
        }
    }

    // ---------------------------------------------------------------- clipboard history (Ctrl + K)

    private fun panelButtons(): List<PanelButton> {
        val out = ArrayList<PanelButton>()
        val panelH = HexLayout.HEIGHT * u
        val rowH = 0.8f * u
        val gridH = panelH - rowH
        val top = barH + gridH
        val gap = 0.08f * u
        if (menuPage == 4) {
            // review: alternatives, then Back · Type · Accept · Done
            val rv = review ?: return out
            val textH = 1.75f * u
            val optTop = barH + textH
            val optH = 0.85f * u
            val n = maxOf(1, rv.options.size)
            rv.options.forEachIndexed { i, o ->
                val w = width / n.toFloat()
                out += PanelButton("rv:opt:$i", "", o, RectF(i * w + gap, optTop + gap, (i + 1) * w - gap, optTop + optH - gap))
            }
            val actTop = optTop + optH
            val actBottom = barH + HexLayout.HEIGHT * u
            val q = width / 6f
            out += PanelButton("rv:back", "←", "Back", RectF(gap, actTop + gap, q - gap, actBottom - gap))
            out += PanelButton("rv:type", "✎", "Type", RectF(q + gap, actTop + gap, 2 * q - gap, actBottom - gap))
            out += PanelButton("rv:ok", "✓", "Accept", RectF(2 * q + gap, actTop + gap, 5 * q - gap, actBottom - gap))
            out += PanelButton("rv:done", "✕", "Done", RectF(5 * q + gap, actTop + gap, width - gap, actBottom - gap))
            return out
        }
        if (menuPage == 3) {
            // ⚙ quick settings: switches, then links
            val items = settings.map { (id, on) -> Triple("set:$id", if (on) "✅" else "⬜", settingLabel(id)) } + listOf(
                Triple("words", "📖", "My words"), Triple("notes", "📝", "Notes for Claude"),
                Triple("app", "⚙", "All settings"), Triple("guide", "✨", "Guide"))
            val w = width / 2f
            val h = gridH / 4f
            items.take(8).forEachIndexed { i, (id, icon, label) ->
                val l = (i % 2) * w
                val t = barH + (i / 2) * h
                out += PanelButton(id, icon, label, RectF(l + gap, t + gap, l + w - gap, t + h - gap))
            }
            out += PanelButton("close", "✖", "Close", RectF(gap, top + gap, width - gap, top + rowH - gap))
            return out
        }
        run {
            val w = width / 2f
            val h = gridH / 5f
            clips.take(10).forEachIndexed { i, c ->
                val l = (i % 2) * w
                val t = barH + (i / 2) * h
                out += PanelButton("clip:$i", "", c.replace('\n', ' '), RectF(l + gap, t + gap, l + w - gap, t + h - gap))
            }
            out += PanelButton("close", "✖", "Close", RectF(gap, top + gap, width - gap, top + rowH - gap))
        }
        return out
    }

    /** The review: the word big in the middle with a little text either side, then the buttons. */
    private fun drawReview(canvas: Canvas) {
        val rv = review ?: return
        val size = textPaint.textSize
        val top = barH
        // progress
        smallPaint.textAlign = Paint.Align.LEFT
        canvas.drawText("Word ${rv.number} of ${rv.total}" + if (rv.unknown) "   ·   not in the dictionary" else "",
            0.3f * u, top + 0.35f * u, smallPaint)
        smallPaint.textAlign = Paint.Align.CENTER
        // the word
        textPaint.textSize = 0.72f * u
        textPaint.isFakeBoldText = true
        textPaint.color = if (rv.unknown) Color.rgb(255, 190, 110) else Color.WHITE
        val wordY = top + 1.05f * u
        canvas.drawText(ellipsize(rv.word, width * 0.9f), width / 2f, wordY, textPaint)
        textPaint.isFakeBoldText = false
        // a little of the text around it
        textPaint.textSize = 0.3f * u
        textPaint.color = Color.rgb(150, 150, 158)
        val ctxY = top + 1.55f * u
        val half = width * 0.46f
        textPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(ellipsize(rv.before.replace('\n', ' ').trimEnd(), half), width / 2f - 0.15f * u, ctxY, textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(clipRight(rv.after.replace('\n', ' ').trimStart(), half), width / 2f + 0.15f * u, ctxY, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = Color.WHITE
        // buttons
        val pt = panelTarget
        for (b in panelButtons()) {
            keyPaint.color = when {
                pt != null && pt.id == b.id -> cKeyPressed
                b.id == "rv:ok" -> Color.rgb(46, 125, 70)
                b.id.startsWith("rv:opt") -> Color.rgb(48, 60, 92)
                else -> cKey
            }
            canvas.drawRoundRect(b.rect, 0.18f * u, 0.18f * u, keyPaint)
            textPaint.textSize = if (b.id.startsWith("rv:opt")) 0.4f * u else if (b.id == "rv:ok") 0.42f * u else 0.3f * u
            val label = if (b.icon.isEmpty()) b.label else b.icon + "  " + b.label
            canvas.drawText(ellipsize(label, b.rect.width() * 0.92f), b.rect.centerX(),
                b.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
        textPaint.textSize = size
    }

    /** Cut [s] at the right to fit [maxW], with … */
    private fun clipRight(s: String, maxW: Float): String {
        if (textPaint.measureText(s) <= maxW) return s
        var t = s
        while (t.length > 1 && textPaint.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }

    private fun settingLabel(id: String) = when (id) {
        "autocorrect" -> "Autocorrect"
        "send_check" -> "Check before send"
        "pad_spaces" -> "Spaces round numbers"
        "space_clean" -> "Ignore space brushes"
        else -> id
    }

    private fun drawPanel(canvas: Canvas) {
        if (menuPage == 4) { drawReview(canvas); return }
        val pt = panelTarget
        val size = textPaint.textSize
        for (b in panelButtons()) {
            keyPaint.color = if (pt != null && pt.id == b.id) cKeyPressed else cKey
            canvas.drawRoundRect(b.rect, 0.15f * u, 0.15f * u, keyPaint)
            if (b.icon.isEmpty()) {
                // clipboard entry: one line of text
                textPaint.textSize = 0.28f * u
                canvas.drawText(ellipsize(b.label, b.rect.width() * 0.9f), b.rect.centerX(),
                    b.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
            } else if (b.rect.height() < 0.9f * u || menuPage == 3) {
                // one line: icon + label (bottom row, and the ⚙ panel)
                textPaint.textSize = if (menuPage == 3) 0.32f * u else 0.3f * u
                canvas.drawText(b.icon + "  " + b.label, b.rect.centerX(),
                    b.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
            } else {
                textPaint.textSize = 0.55f * u
                canvas.drawText(b.icon, b.rect.centerX(), b.rect.centerY() - 0.05f * u, textPaint)
                textPaint.textSize = 0.28f * u
                canvas.drawText(b.label, b.rect.centerX(), b.rect.centerY() + 0.45f * u, textPaint)
            }
        }
        if (menuPage == 2 && clips.isEmpty()) {
            canvas.drawText("Things you copy will appear here (last 10)", width / 2f, barH + u, smallPaint)
        }
        textPaint.textSize = size
    }

    // ---------------------------------------------------------------- emoji panel

    private val EM_EMOJI = 0
    private val EM_TAB = 1
    private val EMOJI_HITS = 7                     // matches shown in the bar while searching
    private val EM_ABC = 2
    private val EM_DEL = 3

    private fun emojiList(): List<String> =
        if (emojiPage < 0) emojiRecents else EmojiData.pages[emojiPage].second

    // emoji panel insets: a calm frame around the grid and the tab bar
    private val emMargin get() = 0.22f * u
    private val emRowH get() = 0.78f * u

    private fun emojiGridRect(): RectF {
        val bottom = barH + HexLayout.HEIGHT * u - emRowH - 0.12f * u
        return RectF(emMargin, barH + 0.1f * u, width - emMargin, bottom)
    }

    private fun emojiBarRect(): RectF {
        val bottom = barH + HexLayout.HEIGHT * u
        return RectF(emMargin, bottom - emRowH, width - emMargin, bottom - 0.04f * u)
    }

    /** All touch targets of the emoji panel, in pixels. */
    private fun emojiTargets(): List<EmojiTarget> {
        val out = ArrayList<EmojiTarget>()
        val grid = emojiGridRect()
        val pad = 0.1f * u
        val cellW = (grid.width() - 2 * pad) / 8f
        val cellH = (grid.height() - 2 * pad) / 5f
        emojiList().take(40).forEachIndexed { i, e ->
            val l = grid.left + pad + (i % 8) * cellW
            val t = grid.top + pad + (i / 8) * cellH
            out += EmojiTarget(EM_EMOJI, e, rect = RectF(l, t, l + cellW, t + cellH))
        }
        val bar = emojiBarRect()
        val sideW = bar.width() * 0.15f
        out += EmojiTarget(EM_ABC, rect = RectF(bar.left, bar.top, bar.left + sideW, bar.bottom))
        out += EmojiTarget(EM_DEL, rect = RectF(bar.right - sideW, bar.top, bar.right, bar.bottom))
        val tabs = listOf("🕘") + EmojiData.pages.map { it.first }
        val tabW = (bar.width() - 2 * sideW) / tabs.size
        tabs.forEachIndexed { i, icon ->
            val l = bar.left + sideW + i * tabW
            out += EmojiTarget(EM_TAB, icon, page = i - 1, rect = RectF(l, bar.top, l + tabW, bar.bottom))
        }
        return out
    }

    private fun drawEmoji(canvas: Canvas) {
        // soft panels behind the grid and the tab bar
        keyPaint.color = Color.rgb(26, 26, 29)
        canvas.drawRoundRect(emojiGridRect(), 0.25f * u, 0.25f * u, keyPaint)
        canvas.drawRoundRect(emojiBarRect(), 0.3f * u, 0.3f * u, keyPaint)
        val targets = emojiTargets()
        val pressedT = emojiTarget
        val size = textPaint.textSize
        for (t in targets) {
            val r = t.rect
            val pressedHere = pressedT != null && pressedT.rect == r
            when (t.kind) {
                EM_EMOJI -> {
                    if (pressedHere) {
                        keyPaint.color = cKeyPressed
                        canvas.drawRoundRect(RectF(r.left + 4, r.top + 4, r.right - 4, r.bottom - 4), 0.14f * u, 0.14f * u, keyPaint)
                    }
                    textPaint.textSize = 0.42f * u
                    canvas.drawText(t.value, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                }
                EM_TAB -> {
                    if (t.page == emojiPage || pressedHere) {
                        keyPaint.color = if (pressedHere) cKeyPressed else Color.rgb(62, 62, 68)
                        canvas.drawRoundRect(RectF(r.left + 4, r.top + 8, r.right - 4, r.bottom - 8), 0.2f * u, 0.2f * u, keyPaint)
                    }
                    textPaint.textSize = 0.3f * u
                    canvas.drawText(t.value, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                }
                else -> {
                    keyPaint.color = if (pressedHere) cKeyPressed else cKey
                    canvas.drawRoundRect(RectF(r.left + 6, r.top + 8, r.right - 6, r.bottom - 8), 0.2f * u, 0.2f * u, keyPaint)
                    textPaint.textSize = 0.28f * u
                    val label = if (t.kind == EM_ABC) "ABC" else "⌫"
                    canvas.drawText(label, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                }
            }
        }
        if (emojiPage < 0 && emojiRecents.isEmpty()) {
            canvas.drawText("Recently used emoji will appear here", width / 2f, barH + u, smallPaint)
        }
        textPaint.textSize = size
    }

    private fun drawChooser(canvas: Canvas) {
        val k = downKey ?: return
        val bottom = py(k.cy) - 0.35f * u
        val top = bottom - 0.6f * u
        keyPaint.color = Color.rgb(30, 30, 32)
        canvas.drawRoundRect(RectF(px(chooserLeft) - 4, top - 4, px(chooserLeft + chooserW * choices.size) + 4, bottom + 4), 0.15f * u, 0.15f * u, keyPaint)
        for ((i, c) in choices.withIndex()) {
            val l = px(chooserLeft + chooserW * i)
            val r = RectF(l, top, l + chooserW * u, bottom)
            keyPaint.color = if (i == choice) cSelected else cKey
            canvas.drawRoundRect(r, 0.12f * u, 0.12f * u, keyPaint)
            val t = if (shiftState > 0) c.uppercase() else c
            canvas.drawText(t, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
    }

    /** Emoji search bar: width of the typed text (none until you type), width of one match, where ▦ starts. */
    private fun emojiBarLayout(areaL: Float, areaW: Float, q: String): Triple<Float, Float, Float> {
        val gridW = 0.8f * u
        val qW = if (q.isEmpty()) 0f else areaW * 0.22f
        val cell = (areaW - qW - gridW) / EMOJI_HITS
        return Triple(qW, cell, areaL + areaW - gridW)
    }

    private fun slotLeft() = micW + padX
    private fun slotW() = (width - langW - padX - slotLeft()) / 3f

    private fun drawBar(canvas: Canvas) {
        textPaint.textSize = 0.3f * u
        val mid = barH * 0.5f - (textPaint.descent() + textPaint.ascent()) / 2
        // quill button, left: tap = handwriting, hold = voice
        keyPaint.color = if (listening) Color.rgb(200, 60, 60) else if (handwriting) cKeyPressed else cKey
        val m = RectF(padX, barH * 0.14f, padX + micW, barH * 0.86f)
        canvas.drawRoundRect(m, barH * 0.3f, barH * 0.3f, keyPaint)
        canvas.drawText(if (listening) "🎤" else "🪶", m.centerX(), mid, textPaint)
        // language button, right
        keyPaint.color = cKey
        val r = RectF(width - langW - padX, barH * 0.14f, width - padX, barH * 0.86f)
        canvas.drawRoundRect(r, barH * 0.3f, barH * 0.3f, keyPaint)
        canvas.drawText(languageLabel, r.centerX(), mid, textPaint)

        textPaint.textSize = 0.34f * u
        val mid2 = barH * 0.5f - (textPaint.descent() + textPaint.ascent()) / 2
        val areaL = slotLeft()
        val areaW = width - langW - padX - areaL
        val p = preview ?: barMessage
        val q = emojiSearch
        if (q != null) {
            // emoji search: what you've typed (once you type), the matches, then ▦ for all emoji
            val (qW, cell, gridX) = emojiBarLayout(areaL, areaW, q)
            if (q.isNotEmpty()) {
                textPaint.textSize = 0.28f * u
                textPaint.color = Color.rgb(200, 200, 205)
                canvas.drawText(ellipsize(q, qW * 0.92f), areaL + qW / 2f, mid2, textPaint)
                textPaint.color = Color.WHITE
            }
            textPaint.textSize = 0.4f * u
            val mid3 = barH * 0.5f - (textPaint.descent() + textPaint.ascent()) / 2
            if (emojiHits.isEmpty() && q.isNotEmpty()) {
                textPaint.textSize = 0.26f * u
                textPaint.color = Color.rgb(150, 150, 160)
                canvas.drawText("no match", (areaL + qW + gridX) / 2f, mid2, textPaint)
                textPaint.color = Color.WHITE
            }
            for ((i, e) in emojiHits.take(EMOJI_HITS).withIndex()) canvas.drawText(e, areaL + qW + cell * (i + 0.5f), mid3, textPaint)
            keyPaint.color = cKey
            val g = RectF(gridX + 4f, barH * 0.16f, areaL + areaW - 4f, barH * 0.84f)
            canvas.drawRoundRect(g, barH * 0.25f, barH * 0.25f, keyPaint)
            textPaint.textSize = 0.3f * u
            canvas.drawText("▦", g.centerX(), mid2, textPaint)
        } else if (p != null) {
            textPaint.color = if (preview != null) Color.rgb(255, 140, 130) else Color.rgb(200, 200, 205)
            canvas.drawText(ellipsize(p, areaW * 0.96f), areaL + areaW / 2f, mid2, textPaint)
            textPaint.color = Color.WHITE
        } else if (candidates.isNotEmpty()) {
            val slotW = slotW()
            for (i in 0 until minOf(3, candidates.size)) {
                textPaint.isFakeBoldText = i == 0
                if (i == 0 && highlightFirst) textPaint.color = cAccent
                canvas.drawText(ellipsize(candidates[i], slotW * 0.92f), areaL + slotW * i + slotW / 2, mid2, textPaint)
                textPaint.color = Color.WHITE
                textPaint.isFakeBoldText = false
                if (i > 0) {
                    keyPaint.color = cKey
                    canvas.drawRect(areaL + slotW * i - 1f, barH * 0.25f, areaL + slotW * i + 1f, barH * 0.75f, keyPaint)
                }
            }
        }
        textPaint.textSize = letterSize
    }

    private fun ellipsize(s: String, maxW: Float): String {
        if (textPaint.measureText(s) <= maxW) return s
        var t = s
        while (t.length > 1 && textPaint.measureText("…$t") > maxW) t = t.substring(1)
        return "…$t"
    }

    /** A hexagon stretched to fill [r]: pointed ends left and right, flat top and bottom. */
    private fun wideHex(r: RectF) {
        val d = minOf(r.height() * 0.34f, r.width() * 0.25f)
        hexPath.reset()
        hexPath.moveTo(r.left, r.centerY())
        hexPath.lineTo(r.left + d, r.top); hexPath.lineTo(r.right - d, r.top)
        hexPath.lineTo(r.right, r.centerY())
        hexPath.lineTo(r.right - d, r.bottom); hexPath.lineTo(r.left + d, r.bottom)
        hexPath.close()
    }

    private fun hex(cx: Float, cy: Float, radius: Float) {
        hexPath.reset()
        for (i in 0 until 6) {
            val a = Math.toRadians((60.0 * i) - 90.0)   // pointy top
            val x = cx + radius * cos(a).toFloat()
            val y = cy + radius * sin(a).toFloat()
            if (i == 0) hexPath.moveTo(x, y) else hexPath.lineTo(x, y)
        }
        hexPath.close()
    }

    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconRect = RectF()

    /** A small calculator drawn as a dark outline: body, display and a 3×4 grid of button dots. */
    private fun drawCalcIcon(canvas: Canvas, cx: Float, cy: Float) {
        val w = 0.22f * u; val h = 0.30f * u
        val l = cx - w / 2; val t = cy - h / 2
        iconPaint.color = cOnYellow
        iconPaint.style = Paint.Style.STROKE
        iconPaint.strokeWidth = 0.02f * u
        iconRect.set(l, t, l + w, t + h)
        canvas.drawRoundRect(iconRect, 0.04f * u, 0.04f * u, iconPaint)
        val pad = 0.04f * u
        iconRect.set(l + pad, t + pad, l + w - pad, t + 0.1f * u)
        canvas.drawRoundRect(iconRect, 0.012f * u, 0.012f * u, iconPaint)
        iconPaint.style = Paint.Style.FILL
        val gx = (w - 2 * pad) / 3; val gy = (h - 0.1f * u - 1.6f * pad) / 4
        for (r in 0 until 4) for (c in 0 until 3) {
            canvas.drawCircle(l + pad + gx * (c + 0.5f), t + 0.1f * u + 0.4f * pad + gy * (r + 0.5f), 0.013f * u, iconPaint)
        }
    }

    /** Keys not used by the number pad or Ctrl fade out: the keyboard stays put, the pad is an overlay. */
    private fun drawKey(canvas: Canvas, k: Key) {
        val faded = when {
            numPad -> HexLayout.PAD[k.label] == null && k.type != KType.CALC && k.type != KType.SPACE &&
                k.type != KType.DELETE && k.type != KType.ENTER && k.label != HexLayout.PUNCT_CYCLE_KEY
            ctrl > 0 -> !(k.type == KType.CALC || k.type == KType.SPACE || k.type == KType.DELETE ||
                (k.type == KType.LETTER && HexLayout.CTRL[k.label] != null))
            else -> false
        }
        if (!faded) { drawKeyFace(canvas, k); return }
        val cx = px(k.cx); val cy = py(k.cy)
        canvas.saveLayerAlpha(cx - u, cy - u, cx + u, cy + u, 64)
        drawKeyFace(canvas, k)
        canvas.restore()
    }

    private fun drawKeyFace(canvas: Canvas, k: Key) {
        val cx = px(k.cx)
        val cy = py(k.cy)
        val isPressed = pressed == k
        if (!k.edge) {
            hex(cx, cy, HexLayout.R * u * 0.95f)
            hexPaint.color = when {
                k.type == KType.ENTER -> cMenu
                isPressed -> cKeyPressed
                k.type == KType.MODE || k.label == HexLayout.PUNCT_CYCLE_KEY -> cMenu
                k.type == KType.SPACE || k.type == KType.CALC -> cCalc
                else -> cKey
            }
            canvas.drawPath(hexPath, hexPaint)
            if (k.type == KType.SPLIT || k.type == KType.MODE2) {
                canvas.save()
                canvas.clipRect(cx - u, cy - u, cx + u, cy)
                hexPaint.color = if (isPressed) cKeyPressed else cSplitTop
                canvas.drawPath(hexPath, hexPaint)
                canvas.restore()
            }
        } else if (k.type == KType.SHIFT && k.label.isNotEmpty() && shiftState > 0) {
            keyPaint.color = if (shiftState == 2) cSelected else Color.rgb(70, 90, 135)
            canvas.drawCircle(cx, cy, 0.24f * u, keyPaint)
        } else if (isPressed) {
            keyPaint.color = cKeyPressed
            canvas.drawCircle(cx, cy, 0.22f * u, keyPaint)
        }

        val base = cy - (textPaint.descent() + textPaint.ascent()) / 2
        val pad = if (numPad) HexLayout.PAD[k.label] else null
        if (pad != null) {
            // number pad overlay
            when (pad) {
                "£€$" -> { textPaint.textSize = 0.3f * u; canvas.drawText("£ € $", cx, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint) }
                ".," -> {
                    canvas.drawText(". ,", cx, base, textPaint)
                    canvas.drawText("&", cx + 0.24f * u, cy - 0.2f * u, smallPaint)     // hold
                }
                else -> canvas.drawText(pad, cx, base, textPaint)
            }
            textPaint.textSize = letterSize
            return
        }
        if (ctrl > 0 && k.type == KType.CALC) {
            textPaint.color = cOnYellow
            textPaint.textSize = 0.3f * u
            canvas.drawText("Ctrl", cx, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
            textPaint.color = Color.WHITE
            textPaint.textSize = letterSize
            return
        }
        val sc = if (ctrl > 0 && k.type == KType.LETTER) HexLayout.CTRL[k.label] else null
        if (sc != null) {
            // Ctrl on: the shortcut's symbol, with its letter small underneath
            textPaint.textSize = 0.4f * u
            canvas.drawText(sc.second, cx, cy + 0.06f * u, textPaint)
            textPaint.textSize = letterSize
            canvas.drawText(k.label.uppercase(), cx, cy + 0.33f * u, smallPaint)
            return
        }
        when (k.type) {
            KType.LETTER -> {
                val label = if (shiftState > 0) k.label.uppercase() else k.label
                val group = k.alts.size >= 2
                canvas.drawText(label, cx, if (group) base + 0.07f * u else base, textPaint)
                k.hold?.let {
                    val hint = it + k.alts.joinToString("")
                    if (hint.length <= 2) {
                        canvas.drawText(if (shiftState > 0) hint.uppercase() else hint, cx + 0.24f * u, cy - 0.2f * u, smallPaint)
                    } else {
                        // symbol group: small row across the top of the key
                        val size = smallPaint.textSize
                        smallPaint.textSize = 0.16f * u
                        canvas.drawText(hint.toCharArray().joinToString(" "), cx, cy - 0.17f * u, smallPaint)
                        smallPaint.textSize = size
                    }
                }
            }
            KType.CHAR -> {
                if (k.label.length >= 3) {
                    textPaint.textSize = if (k.label.length >= 4) 0.27f * u else 0.32f * u
                    canvas.drawText(k.label.toCharArray().joinToString(" "), cx, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                    textPaint.textSize = letterSize
                } else canvas.drawText(k.label, cx, base, textPaint)
                k.hold?.let {
                    val hint = it + k.alts.joinToString("")
                    if (hint.length <= 2) {
                        canvas.drawText(hint, cx + 0.24f * u, cy - 0.2f * u, smallPaint)
                    } else {
                        // several hold options: small row across the top of the key
                        val size = smallPaint.textSize
                        smallPaint.textSize = 0.16f * u
                        canvas.drawText(hint.toCharArray().joinToString(" "), cx, cy - 0.2f * u, smallPaint)
                        smallPaint.textSize = size
                    }
                }
            }
            KType.MODE -> {
                // &() key (taps cycle), with what holding gives (symbols card) small on top
                textPaint.textSize = 0.34f * u
                canvas.drawText(k.label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2 + 0.05f * u, textPaint)
                textPaint.textSize = letterSize
                val size = smallPaint.textSize
                smallPaint.textSize = 0.16f * u
                canvas.drawText(k.hold ?: "", cx, cy - 0.24f * u, smallPaint)
                smallPaint.textSize = size
            }
            KType.SPLIT, KType.MODE2 -> {
                textPaint.textSize = 0.3f * u
                canvas.drawText(k.top ?: "", cx, cy - 0.12f * u, textPaint)
                canvas.drawText(k.bottom ?: "", cx, cy + 0.3f * u, textPaint)
                textPaint.textSize = letterSize
                k.hold?.let { canvas.drawText(it, cx + 0.25f * u, cy + 0.18f * u, smallPaint) }
            }
            KType.SHIFT -> {
                if (k.label.isNotEmpty()) {
                    canvas.drawText(k.label, cx, base, textPaint)
                }
            }
            KType.DELETE, KType.ABC -> canvas.drawText(k.label, cx, base, textPaint)
            KType.SETTINGS, KType.WORDS -> {
                textPaint.textSize = 0.34f * u
                textPaint.color = Color.rgb(170, 170, 176)
                canvas.drawText(k.label, cx, cy - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
                textPaint.color = Color.WHITE
                textPaint.textSize = letterSize
            }
            KType.ENTER -> {
                canvas.drawText(k.label, cx, base, textPaint)
            }
            KType.SPACE -> {
                textPaint.textSize = 0.36f * u
                val mid = cy - (textPaint.descent() + textPaint.ascent()) / 2
                textPaint.color = cOnYellow
                val grey = smallPaint.color
                smallPaint.color = cOnYellow
                canvas.drawText(if (numPad) "ABC" else "↔", cx, mid - 0.08f * u, textPaint)   // drag: cursor · hold: numbers
                if (!numPad) canvas.drawText(if (ctrl > 0) "select" else "0–9", cx, cy + 0.27f * u, smallPaint)   // Ctrl: drag highlights · else hold: numbers
                smallPaint.color = grey
                textPaint.color = Color.WHITE
                textPaint.textSize = letterSize
            }
            KType.CALC -> {
                drawCalcIcon(canvas, cx, cy)
            }
        }
    }

    // ---------------------------------------------------------------- touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e, 0)
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ctrl == 1 && downKey?.type == KType.CALC) {
                    // 🧮 held as Ctrl: the other thumb's key is a shortcut (or types as usual)
                    val k = HexLayout.hit(keys, ux(e.getX(e.actionIndex)), uy(e.getY(e.actionIndex)))
                    if (k != null) ctrlKey(k)
                } else {
                    // Second thumb lands: finish the first touch as a tap, track the new one.
                    finish()
                    start(e, e.actionIndex)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointerId)
                if (i >= 0) {
                    for (h in 0 until e.historySize) move(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                    move(e.getX(i), e.getY(i))
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) == pointerId) finish()
            }
            MotionEvent.ACTION_UP -> {
                if (e.getPointerId(e.actionIndex) == pointerId) finish()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun start(e: MotionEvent, index: Int) {
        reset()
        pointerId = e.getPointerId(index)
        val x = e.getX(index)
        val y = e.getY(index)
        downTime = SystemClock.uptimeMillis()
        if (y < barH) {
            mode = Mode.BAR; downX = x
            if (x < slotLeft()) uiHandler.postDelayed(quillHold, holdMs + 100L)
            return
        }
        if (padMode > 0 && menuPage == 0) {
            mode = Mode.PAD
            downX = x; downY = y                 // pixels
            padSentX = 0; padSentY = 0
            return
        }
        if (handwriting && menuPage == 0) {
            val b = hwButtons().firstOrNull { it.rect.contains(x, y) }
            if (b != null) {
                panelTarget = b
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                mode = Mode.PANEL
            } else if (y < inkBottom()) {
                uiHandler.removeCallbacks(sendInk)
                if (strokes.isEmpty()) inkStart = SystemClock.uptimeMillis()
                strokes.add(arrayListOf(x, y, (SystemClock.uptimeMillis() - inkStart).toFloat()))
                mode = Mode.INK
            }
            invalidate()
            return
        }
        if (floatCard > 0 && menuPage == 0) {
            val b = floatButtons().firstOrNull { it.rect.contains(x, y) }
            if (b == null) {
                if (!cardRect().contains(x, y)) floatCard = 0      // tap outside: close
                mode = Mode.DONE
                return
            }
            floatTarget = b
            mode = Mode.FLOAT
            dragFromX = x; dragFromShift = calcShift
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            invalidate()
            return
        }
        if (menuPage > 0) {
            panelTarget = panelButtons().firstOrNull { it.rect.contains(x, y) } ?: return
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            mode = Mode.PANEL
            invalidate()
            return
        }
        if (emojiMode) {
            val t = emojiTargets().firstOrNull { it.rect.contains(x, y) } ?: return
            emojiTarget = t
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (t.kind == EM_DEL) {
                mode = Mode.DELETE
            } else {
                mode = Mode.EMOJI
            }
            invalidate()
            return
        }
        downX = ux(x); downY = uy(y)
        val k = HexLayout.hit(keys, downX, downY) ?: return
        downKey = k
        pressed = k
        path += downX; path += downY
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        mode = if (k.type == KType.DELETE) Mode.DELETE else Mode.KEY
        if (k.type == KType.SPACE && !numPad && ctrl == 0) uiHandler.postDelayed(spaceHold, holdMs + 100L)
        if (k.type == KType.ENTER && ctrl == 0 && !numPad) uiHandler.postDelayed(enterHold, holdMs + 100L)
        if (k.type == KType.LETTER || k.type == KType.CHAR || k.type == KType.SPLIT || k.type == KType.MODE || k.type == KType.CALC) {
            uiHandler.postDelayed(longPress, holdMs)
        }
        invalidate()
    }

    private fun move(rx: Float, ry: Float) {
        if (mode == Mode.BAR || mode == Mode.NONE || mode == Mode.DONE) return
        if (mode == Mode.FLOAT) {
            // drag the calculator by its display
            if (floatTarget?.id == "display") { calcShift = dragFromShift + (rx - dragFromX); invalidate() }
            return
        }
        if (mode == Mode.PAD) {
            val sx = ((rx - downX) / u / 0.25f).toInt()     // a letter per quarter key
            val sy = ((ry - downY) / u / 0.55f).toInt()     // a line per half key
            if (sx != padSentX || sy != padSentY) {
                actions.onPadMove(sx - padSentX, sy - padSentY)
                padSentX = sx; padSentY = sy
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            return
        }
        if (mode == Mode.INK) {
            strokes.lastOrNull()?.let { it += rx; it += ry.coerceAtMost(inkBottom()); it += (SystemClock.uptimeMillis() - inkStart).toFloat() }
            invalidate()
            return
        }
        val x = ux(rx); val y = uy(ry)
        if (mode == Mode.CHOOSER) {
            val i = floor((x - chooserLeft) / chooserW).toInt().coerceIn(0, choices.size - 1)
            if (i != choice) { choice = i; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); invalidate() }
            return
        }
        val dx = x - downX; val dy = y - downY
        val k = downKey ?: return
        if (hypot(dx, dy) > 0.22f) uiHandler.removeCallbacks(longPress)
        if ((numPad || ctrl > 0) && k.type != KType.SPACE && k.type != KType.DELETE) { path += x; path += y; return }   // no swiping on the pad or in Ctrl

        when (k.type) {
            KType.LETTER -> {
                path += x; path += y
                val over = HexLayout.hit(keys, x, y)
                if (over != null && over.type == KType.LETTER) swipeKeys.add(over)
                swipeKeys.add(k)
                if (mode == Mode.KEY && swipeKeys.size >= 2 && !looksLikeFlick(dx, dy)) mode = Mode.SWIPE
                if (mode == Mode.SWIPE) invalidate()
            }
            KType.SPACE -> {
                // drag to move the cursor; hold at the left or right edge to keep it moving
                if (mode == Mode.KEY && ctrl != 1 && abs(dx) > 0.25f) { mode = Mode.SPACE_DRAG; uiHandler.removeCallbacks(spaceHold) }
                if (mode == Mode.SPACE_DRAG) {
                    val target = (dx / 0.32f).toInt()
                    if (target != cursorSteps) {
                        if (ctrl > 0) actions.onSelectBy(target - cursorSteps) else actions.onCursor(target - cursorSteps)
                        cursorSteps = target
                    }
                    lastDragX = x
                    val atEdge = x < 0.45f || x > HexLayout.WIDTH - 0.45f
                    if (atEdge && cursorTicks == 0) { cursorTicks = 1; uiHandler.postDelayed(edgeCursor, 300) }
                    if (!atEdge) { uiHandler.removeCallbacks(edgeCursor); cursorTicks = 0 }
                }
            }
            KType.DELETE -> {
                // drag left: delete letters live; drag back right (same stroke) puts them back
                if (mode == Mode.DELETE && (dx < -0.15f || dy < -0.45f)) mode = Mode.DELETE_DRAG
                if (mode == Mode.DELETE_DRAG) {
                    val n = if (dx < 0f) charsFor(-dx) else 0
                    if (n != deleteCount) {
                        deleteCount = n
                        actions.onDeleteChars(n)
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    if (n == 0 && dy < -0.45f) {
                        // drag up: bring back what was last deleted
                        val r = actions.onRestorePreview()
                        restoreArmed = r != null
                        preview = if (r != null) "↩ $r" else "nothing to restore"
                    } else {
                        restoreArmed = false
                        preview = null
                    }
                    invalidate()
                }
            }
            else -> Unit
        }
    }

    /** Characters for a drag of [d] key units: one per 0.12 for the first 2 units, then faster. */
    private fun charsFor(d: Float): Int {
        if (d < 0.15f) return 0
        val slow = (minOf(d, 2f) - 0.15f) / 0.12f
        val fast = maxOf(0f, d - 2f) / 0.05f
        return 1 + (slow + fast).toInt()
    }

    /** Short, quick, mostly-upward stroke on one key = capital letter. */
    private fun looksLikeFlick(dx: Float, dy: Float): Boolean {
        val dt = SystemClock.uptimeMillis() - downTime
        return dt < 350 && dy < -0.15f && abs(dx) < 0.6f * abs(dy) && pathLen() < 1.3f
    }

    private fun pathLen(): Float = SwipeDecoder.pathLength(path.toFloatArray())

    private fun fireLongPress() {
        val k = downKey ?: return
        if (mode != Mode.KEY) return
        if (k.type == KType.CALC) {
            // hold: Ctrl – keep holding and tap a shortcut, or let go and tap one (a tap opens the calculator)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            numPad = false
            ctrl = 1
            calcHeld = true
            return
        }
        if (numPad) {
            // number pad: only the . , key has a hold (&)
            if (HexLayout.PAD[k.label] == ".,") {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                actions.onCalcAmp()
                mode = Mode.DONE
            }
            return
        }
        if (k.type == KType.LETTER && k.hold == null) {
            // plain letters: hold for the capital
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            actions.onText(k.label.uppercase(), fromFlick = true)
            mode = Mode.DONE
            return
        }
        val h = k.hold ?: return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (k.type == KType.MODE) { actions.onSymbols(); mode = Mode.DONE; return }
        if (k.type != KType.LETTER && k.alts.isEmpty()) {
            actions.onText(h)
            mode = Mode.DONE
        } else {
            // a / o: hold and slide – the capital (just let go), then å æ / ø
            choices = (if (k.type == KType.LETTER) listOf(k.label.uppercase()) else emptyList()) + h + k.alts
            choice = 0
            chooserLeft = (k.cx - chooserW / 2).coerceIn(0f, HexLayout.WIDTH - chooserW * choices.size)
            mode = Mode.CHOOSER
            invalidate()
        }
    }

    private fun finish() {
        uiHandler.removeCallbacks(longPress)
        uiHandler.removeCallbacks(spaceHold)
        uiHandler.removeCallbacks(enterHold)
        val k = downKey
        when (mode) {
            Mode.BAR -> barTap(downX)
            Mode.PANEL -> panelTarget?.let { if (handwriting && menuPage == 0) actions.onHandwritingKey(it.id) else actions.onMenu(it.id) }
            Mode.INK -> uiHandler.postDelayed(sendInk, 650)   // pause after writing -> recognise
            Mode.PAD -> if (padSentX == 0 && padSentY == 0) {
                // a tap: two quick taps end the mode
                val now = SystemClock.uptimeMillis()
                if (now - lastPadTap < 320) { lastPadTap = 0; actions.onPadEnd() } else lastPadTap = now
            }
            Mode.FLOAT -> floatTarget?.let { floatTap(it.id) }
            Mode.CHOOSER -> actions.onText(choices[choice])
            Mode.EMOJI -> emojiTarget?.let { t ->
                when (t.kind) {
                    EM_EMOJI -> actions.onEmoji(t.value)
                    EM_TAB -> { emojiPage = t.page; invalidate() }
                    EM_ABC -> actions.onLetters()
                }
            }
            Mode.SWIPE -> actions.onSwipe(path.toFloatArray())
            Mode.KEY -> if (k != null) {
                when {
                    calcHeld -> { if (ctrl == 1) ctrl = 2; reset(); return }   // let go of 🧮: Ctrl stays on
                    padFromSpace && k.type == KType.SPACE -> Unit      // the hold opened the pad: no space
                    ctrl == 2 && k.type == KType.CALC -> ctrl = 0      // 🧮 again: Ctrl off
                    ctrl == 2 -> ctrlKey(k)
                    enterArmed -> actions.onReview()
                    else -> tap(k)
                }
            }
            Mode.DELETE -> actions.onDeleteTap()
            Mode.DELETE_DRAG -> if (deleteCount == 0 && restoreArmed) actions.onRestore() else actions.onDeleteDragEnd()
            else -> Unit
        }
        reset()
    }

    /** A key pressed with Ctrl: its shortcut; a faded key ends Ctrl without typing anything. */
    private fun ctrlKey(k: Key) {
        val sc = if (k.type == KType.LETTER) HexLayout.CTRL[k.label] else null
        when {
            sc != null -> { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); actions.onCtrl(sc.first) }
            k.type == KType.DELETE -> actions.onDeleteTap()
            k.type == KType.SPACE || k.type == KType.CALC -> Unit
            else -> ctrl = 0                     // a faded key: back to the keyboard, no letter
        }
    }

    private fun tap(k: Key) {
        val n = path.size
        val dx = if (n >= 2) path[n - 2] - downX else 0f
        val dy = if (n >= 2) path[n - 1] - downY else 0f
        if (k.type == KType.SPACE && cleanSpace && brushed()) return      // a brush, not a tap
        if (numPad) {
            val p = HexLayout.PAD[k.label]
            when {
                p != null -> actions.onNumKey(p)
                k.type == KType.CALC -> { numPad = false; floatCard = 1 }
                k.type == KType.SPACE -> numPad = false      // space: back to letters
                k.type == KType.ENTER -> actions.onEnter()
                k.label == HexLayout.PUNCT_CYCLE_KEY -> actions.onTap(k)
                else -> numPad = false           // a faded key: back to letters
            }
            return
        }
        when (k.type) {
            KType.LETTER -> {
                if (dy < -0.35f && abs(dx) < 0.6f * abs(dy)) actions.onText(k.label.uppercase(), fromFlick = true)
                else actions.onTap(k)
            }
            KType.CHAR -> actions.onTap(k)
            KType.SPLIT -> actions.onText((if (downY < k.cy) k.top else k.bottom) ?: k.label)
            KType.MODE -> actions.onTap(k)
            KType.CALC -> floatCard = 1
            KType.MODE2 -> if (downY < k.cy) actions.onMoreSymbols() else actions.onLetters()
            KType.ABC -> actions.onLetters()
            KType.SPACE -> {
                val now = SystemClock.uptimeMillis()
                if (now - lastSpaceTap < 320) {
                    lastSpaceTap = 0
                    actions.onSpaceDoubleTap()
                } else {
                    lastSpaceTap = now
                    actions.onSpace()
                }
            }
            KType.SHIFT -> if (k.label.isNotEmpty()) actions.onShift()
            KType.ENTER -> actions.onEnter()
            KType.DELETE -> actions.onDeleteTap()
            KType.SETTINGS -> actions.onSettingsPanel()
            KType.WORDS -> actions.onWords()
        }
    }

    /** A touch on space that was very short or slid about: an accidental brush, not a tap. */
    private fun brushed(): Boolean {
        if (SystemClock.uptimeMillis() - downTime < 40) return true
        var far = 0f
        for (i in 0 until path.size / 2) far = maxOf(far, hypot(path[2 * i] - downX, path[2 * i + 1] - downY))
        return far > 0.2f
    }

    private val quillHold = Runnable {
        if (mode == Mode.BAR) { mode = Mode.DONE; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); actions.onVoice() }
    }

    private fun barTap(x: Float) {
        if (x > width - langW - padX * 2) { actions.onLanguage(); return }
        val q = emojiSearch
        if (q != null && x >= slotLeft()) {
            val areaL = slotLeft()
            val (qW, cell, gridX) = emojiBarLayout(areaL, width - langW - padX - areaL, q)
            when {
                x >= gridX -> actions.onEmojiGrid()
                x < areaL + qW -> actions.onEmojiClear()                   // tap what you typed: clear it
                else -> emojiHits.getOrNull(((x - areaL - qW) / cell).toInt())?.let { actions.onEmoji(it) }
            }
            return
        }
        if (x < slotLeft()) { if (listening) actions.onVoice() else actions.onQuill(); return }
        if (barMessage != null) return
        val i = ((x - slotLeft()) / slotW()).toInt()
        if (i in candidates.indices) actions.onCandidate(i)
    }

    private fun reset() {
        uiHandler.removeCallbacks(quillHold)
        uiHandler.removeCallbacks(longPress)
        uiHandler.removeCallbacks(spaceHold)
        padFromSpace = false
        calcHeld = false
        enterArmed = false
        uiHandler.removeCallbacks(enterHold)
        mode = Mode.NONE
        pointerId = -1
        downKey = null
        pressed = null
        path.clear()
        swipeKeys.clear()
        cursorSteps = 0
        deleteCount = 0
        floatTarget = null
        uiHandler.removeCallbacks(edgeCursor)
        cursorTicks = 0
        panelTarget = null
        restoreArmed = false
        preview = null
        choices = emptyList()
        emojiTarget = null
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        uiHandler.removeCallbacksAndMessages(null)
    }
}
