package no.mcdowall.hexswipe

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/** Two-step setup: enable the keyboard, then pick it. Plus a box to test in. */
class SetupActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "HexSwipe\n\n1. Turn the keyboard on.\n2. Choose it as your keyboard.\n3. Allow the microphone for 🎤 voice typing.\nThen try it in the box below."
            textSize = 18f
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
            text = "Autocorrect (delete straight after a fix to undo it)"
            isChecked = prefs.getBoolean("autocorrect", true)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("autocorrect", on).apply() }
        })
        root.addView(EditText(this).apply {
            hint = "Test here"
            minLines = 4
        })
        setContentView(root)
    }
}
