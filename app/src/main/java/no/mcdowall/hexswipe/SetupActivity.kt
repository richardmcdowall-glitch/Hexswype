package no.mcdowall.hexswipe

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Setup (turn on, choose, microphone), settings, a test box, and the guide. */
class SetupActivity : Activity() {

    private lateinit var root: LinearLayout
    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * dp).toInt()
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        val scroll = ScrollView(this).apply { addView(root) }

        title("HexSwipe")
        para("1. Turn the keyboard on.  2. Choose it.  3. Allow the microphone for 🎤 voice typing. Then try it in the box below.")
        root.addView(Button(this).apply {
            text = "1. Turn on HexSwipe"
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        root.addView(Button(this).apply {
            text = "2. Choose keyboard"
            setOnClickListener {
                (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            }
        })
        root.addView(Button(this).apply {
            text = "3. Allow microphone (voice typing)"
            setOnClickListener {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    text = "3. Microphone allowed ✓"
                } else {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
                }
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) text = "3. Microphone allowed ✓"
        })
        val prefs = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)
        root.addView(Switch(this).apply {
            text = "Autocorrect"
            isChecked = prefs.getBoolean("autocorrect", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autocorrect", on).apply() }
            setPadding(0, (12 * dp).toInt(), 0, (12 * dp).toInt())
        })
        root.addView(EditText(this).apply {
            hint = "Test here"
            minLines = 3
        })

        guide()
        setContentView(scroll)
    }

    // ---------------------------------------------------------------- guide

    private fun guide() {
        title("How to use")

        heading("Typing")
        bullets(
            "Tap letters as usual. Flick up on a letter for a capital.",
            "Shift: tap for one capital, double-tap for caps lock.",
            "Swipe: slide across the letters of a word without lifting. Other guesses appear in the bar – tap one to swap.",
            "After a swiped word, the next word gets its space automatically.",
            "Double-tap space for \". \""
        )

        heading("Hold a key")
        para("The small characters on a key are what you get by holding it.")
        bullets(
            "Numbers: e 1 · t 2 · y 3 · i 4 · r 5 · g 6 · u 7 · f 8 · h 9 · n 0",
            "o → ø   j → =   c → ?   v → !   b → :",
            "Hold, then slide sideways to choose and let go:  a → å æ   p → \" '   l → ( )   d → + −   m → * /",
            "@ key (left of the space): tap for @, hold for :",
            "Full stop key (left of Enter): tap for . – hold and slide for , ? !"
        )

        heading("Delete")
        bullets(
            "Tap: delete one letter. Straight after an autocorrection, a tap undoes it instead.",
            "Press and drag left: letters disappear as you go (faster the further you drag). Drag back right in the same movement to bring them back.",
            "Drag up from delete: restore what you last deleted."
        )

        heading("The two space bars")
        bullets(
            "Right space: drag left or right to move the cursor.",
            "Left space: press and drag to highlight words. Hold your finger at the screen edge to keep going. Let go to open the edit menu.",
            "Edit menu: 📋 Copy · ✂️ Cut · 📥 Paste · 🗂️ Clipboard (your last 10 copies) · 🔍 Web search · 🔠 Change case (lower → Title → UPPER).",
            "To paste: hold the left space without dragging, let go, tap 📥 or 🗂️."
        )

        heading("Suggestion bar")
        bullets(
            "🎤 (left): voice typing. Tap again to stop.",
            "EN / NO (right): the language for suggestions, autocorrect, voice and handwriting. Swiping understands both.",
            "A blue word is what space will change your word to. Press delete straight after to undo – the keyboard then remembers your spelling.",
            "After a space you get next-word suggestions. The keyboard learns the words and phrases you use."
        )

        heading("Calculator")
        bullets(
            "Type = and a sum, e.g. =125*12 or =1500*1,25. The answer appears in the bar – tap it.",
            "Works with + − * / × ÷ ^ % and brackets."
        )

        heading("More")
        bullets(
            "😊/123 key (right of the space): top half for emoji, bottom half for numbers and symbols.",
            "On the 123 page, ¥?± opens maths and currency signs; ABC goes back to letters.",
            "Hold Enter: handwriting pad. Write a word, pause, and it is typed. ⌨ ABC goes back. The first time in each language a model (~20 MB) downloads."
        )

        heading("Privacy")
        bullets(
            "Learned words, clipboard history and settings stay on this phone.",
            "Copies that apps mark as sensitive (passwords) are never kept.",
            "Voice typing uses the phone's Google speech service and may need a connection."
        )
    }

    private fun title(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 24f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
    })

    private fun heading(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, (18 * dp).toInt(), 0, (4 * dp).toInt())
    })

    private fun para(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 15f
        setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
    })

    private fun bullets(vararg items: String) {
        for (i in items) para("•  $i")
    }
}
