package no.mcdowall.hexswipe

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/** Setup (turn on, choose, microphone), the interactive guide, settings and a test box. */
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
            text = "✨  Interactive guide"
            textSize = 18f
            setTextColor(Color.WHITE)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(74, 108, 247), Color.rgb(140, 90, 230))).apply { cornerRadius = 18 * dp }
            setPadding(0, (16 * dp).toInt(), 0, (16 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(0, (8 * dp).toInt(), 0, (16 * dp).toInt()) }
            setOnClickListener { startActivity(Intent(this@SetupActivity, GuideActivity::class.java)) }
        })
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
        root.addView(Switch(this).apply {
            text = "Check spelling before sending (⏎ again sends anyway)"
            isChecked = prefs.getBoolean("send_check", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("send_check", on).apply() }
            setPadding(0, (4 * dp).toInt(), 0, (12 * dp).toInt())
        })
        // long-press delay: 150–600 ms in 10 ms steps (space and Enter wait 100 ms longer)
        val holdLabel = TextView(this).apply { textSize = 15f; setPadding(0, (8 * dp).toInt(), 0, 0) }
        fun showHold(ms: Int) {
            holdLabel.text = "Long-press delay: $ms ms" + when {
                ms <= 200 -> "  (quick)"
                ms >= 450 -> "  (relaxed)"
                else -> ""
            }
        }
        val holdNow = prefs.getInt("hold_ms", 250)
        showHold(holdNow)
        root.addView(holdLabel)
        root.addView(SeekBar(this).apply {
            max = (600 - 150) / 10
            progress = (holdNow - 150) / 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    val ms = 150 + value * 10
                    showHold(ms)
                    prefs.edit().putInt("hold_ms", ms).apply()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
            setPadding((8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt(), (14 * dp).toInt())
        })
        para("Try the new delay in the box below – it applies as soon as the keyboard opens again.")
        root.addView(EditText(this).apply {
            hint = "Test here"
            minLines = 3
        })

        setContentView(scroll)
    }

    private fun title(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 24f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, (16 * dp).toInt(), 0, (8 * dp).toInt())
    })

    private fun para(t: String) = root.addView(TextView(this).apply {
        text = t
        textSize = 15f
        setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
    })
}
