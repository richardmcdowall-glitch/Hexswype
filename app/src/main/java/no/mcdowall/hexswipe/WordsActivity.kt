package no.mcdowall.hexswipe

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 📖 My words (top-right corner of the keyboard): My details, which the keyboard offers in the
 * suggestion bar, and the words it has learned – add, change or remove them.
 */
class WordsActivity : Activity() {

    companion object {
        /** (preference key, label) */
        val DETAILS = listOf(
            "my_name" to "Name", "my_address" to "Address", "my_email" to "Email",
            "my_phone" to "Phone", "my_other" to "Anything else (work address, account name …)"
        )

        /** Tell the keyboard something changed: it reloads the next time it opens. */
        fun bump(p: SharedPreferences) = p.edit().putInt("words_rev", p.getInt("words_rev", 0) + 1).apply()
    }

    private lateinit var root: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var countLabel: TextView
    private var filter = ""
    private val dp get() = resources.displayMetrics.density
    private val prefs get() = getSharedPreferences("hexswipe", Context.MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (20 * dp).toInt()
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad * 2) }

        heading("My details")
        para("Type the first two letters of one of these and it appears in the suggestion bar (📇). Tap it to put the whole thing in.")
        for ((key, label) in DETAILS) {
            para(label)
            root.addView(EditText(this).apply {
                setText(prefs.getString(key, ""))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
                    (if (key == "my_address" || key == "my_other") InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
                addTextChangedListener(object : TextWatcher {
                    override fun afterTextChanged(e: Editable?) {
                        prefs.edit().putString(key, e?.toString() ?: "").apply()
                        bump(prefs)
                    }
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                })
            })
        }

        heading("Learned words")
        para("Words HexSwipe has learned from you. It never corrects these, and you can swipe them.")
        val addBox = EditText(this).apply { hint = "New word"; layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(addBox)
            addView(Button(this@WordsActivity).apply {
                text = "Add"
                setOnClickListener {
                    val w = addBox.text.toString().trim().lowercase()
                    if (w.isNotEmpty()) { save(words() + w); addBox.setText("") }
                }
            })
        })
        root.addView(EditText(this).apply {
            hint = "🔍 Find a word"
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(e: Editable?) { filter = e?.toString()?.trim()?.lowercase() ?: ""; showList() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        })
        countLabel = TextView(this).apply { textSize = 13f; setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt()) }
        root.addView(countLabel)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        showList()

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun words(): Set<String> = prefs.getStringSet("learned_all", null)?.toSet() ?: emptySet()

    private fun save(w: Set<String>) {
        prefs.edit().putStringSet("learned_all", HashSet(w)).apply()
        bump(prefs)
        showList()
    }

    private fun showList() {
        list.removeAllViews()
        val all = words().sorted()
        val shown = all.filter { filter.isEmpty() || it.contains(filter) }
        countLabel.text = if (filter.isEmpty()) "${all.size} words" else "${shown.size} of ${all.size} words"
        for (w in shown) {
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@WordsActivity).apply {
                    text = w; textSize = 17f
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                addView(Button(this@WordsActivity).apply { text = "Edit"; setOnClickListener { edit(w) } })
                addView(Button(this@WordsActivity).apply { text = "✕"; setOnClickListener { save(words() - w) } })
            })
        }
    }

    private fun edit(w: String) {
        val box = EditText(this).apply { setText(w); setSelection(w.length) }
        AlertDialog.Builder(this)
            .setTitle("Change word")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val n = box.text.toString().trim().lowercase()
                if (n.isNotEmpty()) save(words() - w + n)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun heading(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, (18 * dp).toInt(), 0, (4 * dp).toInt())
    })

    private fun para(t: String) = root.addView(TextView(this).apply {
        text = t; textSize = 14f
        setPadding(0, (6 * dp).toInt(), 0, (2 * dp).toInt())
    })
}
