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
    fun onSelect(words: Int)               // left space drag: >0 selects words to the left, <0 right
    fun onSelectEnd()                      // release: open the edit menu
    fun onMenu(id: String)
    fun onSpaceDoubleTap(left: Boolean)    // double-tap 🖍️ (left) or ↔ (right): trackpad mode on
    fun onPadMove(dx: Int, dy: Int)        // trackpad mode: letters across, lines up/down
    fun onPadEnd()                         // double-tap in trackpad mode: off
    fun onHandwriting()                    // hold Enter
    fun onInk(strokes: List<FloatArray>, width: Float, height: Float)
    fun onHandwritingKey(id: String)
    fun onEnter()
    fun onShift()
    fun onSymbols()
    fun onMoreSymbols()
    fun onLetters()
    fun onEmojiPanel()
    fun onEmoji(emoji: String)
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
    var highlightFirst = false                     // first suggestion is an autocorrection (shown blue)
        set(v) { field = v; invalidate() }
    var listening = false                          // voice typing active
        set(v) { field = v; invalidate() }
    var barMessage: String? = null                 // voice / status text in the bar
        set(v) { field = v; invalidate() }
    var menuPage = 0                               // 0 none, 1 edit menu, 2 clipboard history
        set(v) { field = v; invalidate() }
    var clips: List<String> = emptyList()
    var padMode = 0                                // 0 off, 1 cursor (↔), 2 highlight (🖍️)
        set(v) { field = v; invalidate() }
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
    private val cHighlighter = Color.rgb(222, 184, 48)    // left space: select / edit
    private val cSpace = Color.rgb(110, 110, 112)
    private val cSplitTop = Color.rgb(80, 80, 84)
    private val cEnter = Color.rgb(74, 108, 247)

    // ---- touch state ----
    private enum class Mode { NONE, KEY, SWIPE, SPACE_DRAG, SELECT_DRAG, DELETE, DELETE_DRAG, DONE, BAR, CHOOSER, EMOJI, PANEL, INK, PAD }

    // double-tap detection for the space bars and for leaving trackpad mode
    private var lastSpaceTap = 0L
    private var lastSpaceLeft = false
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
    private var enterArmed = false
    private val enterHold = Runnable {
        if (mode == Mode.KEY) { enterArmed = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }

    fun clearInk() {
        strokes.clear()
        uiHandler.removeCallbacks(sendInk)
        invalidate()
    }

    private fun inkBottom() = barH + HexLayout.HEIGHT * u - 0.8f * u

    // buttons of the edit menu / clipboard panel
    private class PanelButton(val id: String, val icon: String, val label: String, val rect: RectF)
    private var panelTarget: PanelButton? = null
    private var menuArmed = false                 // left space held long enough to open the menu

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
    private var selectCount = 0
    private var selBase = 0            // words from the drag distance
    private var selExtra = 0           // words added by holding at the screen edge
    private var edgeTicks = 0
    private var lastSelX = 0f
    private var cursorTicks = 0        // edge-hold repeats for the cursor key
    private val edgeCursor = object : Runnable {
        override fun run() {
            if (mode != Mode.SPACE_DRAG) return
            val step = when {
                lastSelX < 0.45f -> -1
                lastSelX > HexLayout.WIDTH - 0.45f -> 1
                else -> { cursorTicks = 0; return }
            }
            actions.onCursor(step)
            cursorTicks++
            uiHandler.postDelayed(this, maxOf(35L, 200L - cursorTicks * 15L))   // speeds up while held
        }
    }
    private val edgeSelect = object : Runnable {
        override fun run() {
            if (mode != Mode.SELECT_DRAG) return
            when {
                lastSelX < 0.45f -> selExtra++
                lastSelX > HexLayout.WIDTH - 0.45f -> selExtra--
                else -> { edgeTicks = 0; return }
            }
            updateSelection()
            edgeTicks++
            uiHandler.postDelayed(this, maxOf(70L, 260L - edgeTicks * 25L))   // speeds up while held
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
    private val spaceHold = Runnable {
        if (mode == Mode.KEY) { menuArmed = true; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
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
    }

    /** Trackpad mode: the keys dim and the whole keyboard becomes a pad. */
    private fun drawPadOverlay(canvas: Canvas) {
        val top = barH
        val bottom = barH + HexLayout.HEIGHT * u + 0.12f * u
        keyPaint.color = if (padMode == 2) Color.argb(205, 60, 50, 10) else Color.argb(205, 10, 18, 40)
        canvas.drawRect(0f, top, width.toFloat(), bottom, keyPaint)
        val size = textPaint.textSize
        textPaint.textSize = 0.5f * u
        val midY = (top + bottom) / 2f
        canvas.drawText(if (padMode == 2) "🖍️  drag to highlight" else "↔  drag to move", width / 2f, midY - 0.1f * u, textPaint)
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
            keyPaint.color = if (pt != null && pt.id == b.id) cKeyPressed else if (b.id == "enter") cEnter else cKey
            canvas.drawRoundRect(b.rect, 0.15f * u, 0.15f * u, keyPaint)
            canvas.drawText(b.label, b.rect.centerX(), b.rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
        textPaint.textSize = size
    }

    // ---------------------------------------------------------------- edit menu / clipboard

    private fun panelButtons(): List<PanelButton> {
        val out = ArrayList<PanelButton>()
        val panelH = HexLayout.HEIGHT * u
        val rowH = 0.8f * u
        val gridH = panelH - rowH
        val top = barH + gridH
        val gap = 0.08f * u
        if (menuPage == 1) {
            val items = listOf(
                Triple("copy", "📋", "Copy"), Triple("cut", "✂️", "Cut"), Triple("paste", "📥", "Paste"),
                Triple("clips", "🗂️", "Clipboard"), Triple("search", "🔍", "Search"), Triple("case", "🔠", "Aa → AA")
            )
            val w = width / 3f
            val h = gridH / 2f
            items.forEachIndexed { i, (id, icon, label) ->
                val l = (i % 3) * w
                val t = barH + (i / 3) * h
                out += PanelButton(id, icon, label, RectF(l + gap, t + gap, l + w - gap, t + h - gap))
            }
            out += PanelButton("close", "✖", "Close", RectF(gap, top + gap, width - gap, top + rowH - gap))
        } else {
            val w = width / 2f
            val h = gridH / 5f
            clips.take(10).forEachIndexed { i, c ->
                val l = (i % 2) * w
                val t = barH + (i / 2) * h
                out += PanelButton("clip:$i", "", c.replace('\n', ' '), RectF(l + gap, t + gap, l + w - gap, t + h - gap))
            }
            out += PanelButton("back", "←", "Back", RectF(gap, top + gap, width / 2f - gap, top + rowH - gap))
            out += PanelButton("close", "✖", "Close", RectF(width / 2f + gap, top + gap, width - gap, top + rowH - gap))
        }
        return out
    }

    private fun drawPanel(canvas: Canvas) {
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
            } else if (b.rect.height() < 0.9f * u) {
                // bottom row: icon + label on one line
                textPaint.textSize = 0.3f * u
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
            keyPaint.color = if (i == choice) cEnter else cKey
            canvas.drawRoundRect(r, 0.12f * u, 0.12f * u, keyPaint)
            val t = if (shiftState > 0) c.uppercase() else c
            canvas.drawText(t, r.centerX(), r.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
        }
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
        if (p != null) {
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

    private fun drawKey(canvas: Canvas, k: Key) {
        val cx = px(k.cx)
        val cy = py(k.cy)
        val isPressed = pressed == k
        if (!k.edge) {
            hex(cx, cy, HexLayout.R * u * 0.95f)
            hexPaint.color = when {
                k.type == KType.ENTER -> cEnter
                isPressed -> cKeyPressed
                k.type == KType.SPACE && isLeftSpace(k) -> cHighlighter
                k.type == KType.SPACE -> cSpace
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
            keyPaint.color = if (shiftState == 2) cEnter else Color.rgb(70, 90, 135)
            canvas.drawCircle(cx, cy, 0.24f * u, keyPaint)
        } else if (isPressed) {
            keyPaint.color = cKeyPressed
            canvas.drawCircle(cx, cy, 0.22f * u, keyPaint)
        }

        val base = cy - (textPaint.descent() + textPaint.ascent()) / 2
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
                    textPaint.textSize = 0.32f * u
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
                // "0–9" (taps cycle the digits), with "123" (hold: number page) small in the corner
                textPaint.textSize = 0.3f * u
                canvas.drawText("0–9", cx, cy - (textPaint.descent() + textPaint.ascent()) / 2 + 0.05f * u, textPaint)
                textPaint.textSize = letterSize
                val size = smallPaint.textSize
                smallPaint.textSize = 0.16f * u
                canvas.drawText("123", cx, cy - 0.24f * u, smallPaint)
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
            KType.DELETE, KType.ENTER, KType.ABC -> canvas.drawText(k.label, cx, base, textPaint)
            KType.SPACE -> {
                textPaint.textSize = 0.36f * u
                val mid = cy - (textPaint.descent() + textPaint.ascent()) / 2
                if (isLeftSpace(k)) {
                    canvas.drawText("🖍️", cx, mid, textPaint)                 // highlighter: drag to select
                } else {
                    canvas.drawText("↔", cx, mid - 0.08f * u, textPaint)       // drag to move the cursor
                    canvas.drawText(languageLabel, cx, cy + 0.27f * u, smallPaint)
                }
                textPaint.textSize = letterSize
            }
        }
    }

    // ---------------------------------------------------------------- touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e, 0)
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Second thumb lands: finish the first touch as a tap, track the new one.
                finish()
                start(e, e.actionIndex)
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
        if (k.type == KType.SPACE && isLeftSpace(k)) uiHandler.postDelayed(spaceHold, holdMs + 100L)
        if (k.type == KType.ENTER) uiHandler.postDelayed(enterHold, holdMs + 100L)
        if (k.type == KType.LETTER || k.type == KType.CHAR || k.type == KType.SPLIT || k.type == KType.MODE) {
            uiHandler.postDelayed(longPress, holdMs)
        }
        invalidate()
    }

    private fun move(rx: Float, ry: Float) {
        if (mode == Mode.BAR || mode == Mode.NONE || mode == Mode.DONE) return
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
                if (isLeftSpace(k)) {
                    // left space: drag to highlight text, release opens the edit menu
                    if (mode == Mode.KEY && abs(dx) > 0.2f) { mode = Mode.SELECT_DRAG; uiHandler.removeCallbacks(spaceHold) }
                    if (mode == Mode.SELECT_DRAG) {
                        // a word per step; hold at the left (or right) edge to keep going
                        lastSelX = x
                        selBase = if (dx < 0) wordsFor(-dx) else -wordsFor(dx)
                        updateSelection()
                        val atEdge = x < 0.45f || x > HexLayout.WIDTH - 0.45f
                        if (atEdge && edgeTicks == 0) { edgeTicks = 1; uiHandler.postDelayed(edgeSelect, 300) }
                        if (!atEdge) { uiHandler.removeCallbacks(edgeSelect); edgeTicks = 0 }
                    }
                } else {
                    // right space: drag to move the cursor
                    if (mode == Mode.KEY && abs(dx) > 0.25f) mode = Mode.SPACE_DRAG
                    if (mode == Mode.SPACE_DRAG) {
                        val target = (dx / 0.32f).toInt()
                        if (target != cursorSteps) { actions.onCursor(target - cursorSteps); cursorSteps = target }
                        // hold at the left or right edge to keep the cursor moving
                        lastSelX = x
                        val atEdge = x < 0.45f || x > HexLayout.WIDTH - 0.45f
                        if (atEdge && cursorTicks == 0) { cursorTicks = 1; uiHandler.postDelayed(edgeCursor, 300) }
                        if (!atEdge) { uiHandler.removeCallbacks(edgeCursor); cursorTicks = 0 }
                    }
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

    private fun wordsFor(d: Float): Int = if (d < 0.15f) 0 else 1 + ((d - 0.15f) / 0.3f).toInt()

    private fun updateSelection() {
        val n = selBase + selExtra
        if (n != selectCount) {
            selectCount = n
            actions.onSelect(n)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun isLeftSpace(k: Key) = k.type == KType.SPACE && k.cx < HexLayout.WIDTH / 2f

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
        val h = k.hold ?: return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (k.type == KType.MODE) { actions.onSymbols(); mode = Mode.DONE; return }
        if (k.alts.isEmpty()) {
            actions.onText(h)
            mode = Mode.DONE
        } else {
            choices = listOf(h) + k.alts
            choice = 0
            chooserLeft = (k.cx - chooserW / 2).coerceIn(0f, HexLayout.WIDTH - chooserW * choices.size)
            mode = Mode.CHOOSER
            invalidate()
        }
    }

    private fun finish() {
        uiHandler.removeCallbacks(longPress)
        uiHandler.removeCallbacks(spaceHold)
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
            Mode.SELECT_DRAG -> actions.onSelectEnd()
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
                    menuArmed -> actions.onSelectEnd()
                    enterArmed -> actions.onEmojiPanel()
                    else -> tap(k)
                }
            }
            Mode.DELETE -> actions.onDeleteTap()
            Mode.DELETE_DRAG -> if (deleteCount == 0 && restoreArmed) actions.onRestore() else actions.onDeleteDragEnd()
            else -> Unit
        }
        reset()
    }

    private fun tap(k: Key) {
        val n = path.size
        val dx = if (n >= 2) path[n - 2] - downX else 0f
        val dy = if (n >= 2) path[n - 1] - downY else 0f
        when (k.type) {
            KType.LETTER -> {
                if (dy < -0.35f && abs(dx) < 0.6f * abs(dy)) actions.onText(k.label.uppercase(), fromFlick = true)
                else actions.onTap(k)
            }
            KType.CHAR -> actions.onTap(k)
            KType.SPLIT -> actions.onText((if (downY < k.cy) k.top else k.bottom) ?: k.label)
            KType.MODE -> actions.onTap(k)
            KType.MODE2 -> if (downY < k.cy) actions.onMoreSymbols() else actions.onLetters()
            KType.ABC -> actions.onLetters()
            KType.SPACE -> {
                val now = SystemClock.uptimeMillis()
                val left = isLeftSpace(k)
                if (now - lastSpaceTap < 320 && lastSpaceLeft == left) {
                    lastSpaceTap = 0
                    actions.onSpaceDoubleTap(left)
                } else {
                    lastSpaceTap = now
                    lastSpaceLeft = left
                    actions.onSpace()
                }
            }
            KType.SHIFT -> if (k.label.isNotEmpty()) actions.onShift()
            KType.ENTER -> actions.onEnter()
            KType.DELETE -> actions.onDeleteTap()
        }
    }

    private val quillHold = Runnable {
        if (mode == Mode.BAR) { mode = Mode.DONE; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); actions.onVoice() }
    }

    private fun barTap(x: Float) {
        if (x > width - langW - padX * 2) { actions.onLanguage(); return }
        if (x < slotLeft()) { if (listening) actions.onVoice() else actions.onQuill(); return }
        if (barMessage != null) return
        val i = ((x - slotLeft()) / slotW()).toInt()
        if (i in candidates.indices) actions.onCandidate(i)
    }

    private fun reset() {
        uiHandler.removeCallbacks(quillHold)
        uiHandler.removeCallbacks(longPress)
        uiHandler.removeCallbacks(spaceHold)
        uiHandler.removeCallbacks(enterHold)
        enterArmed = false
        mode = Mode.NONE
        pointerId = -1
        downKey = null
        pressed = null
        path.clear()
        swipeKeys.clear()
        cursorSteps = 0
        deleteCount = 0
        selectCount = 0
        selBase = 0
        selExtra = 0
        edgeTicks = 0
        uiHandler.removeCallbacks(edgeSelect)
        uiHandler.removeCallbacks(edgeCursor)
        cursorTicks = 0
        menuArmed = false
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
