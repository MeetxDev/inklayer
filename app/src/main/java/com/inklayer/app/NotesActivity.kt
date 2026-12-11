package com.inklayer.app

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout

/** One plain notebook, saved as you type. */
class NotesActivity : Activity() {

    private lateinit var editor: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.page(this, scroll = false)
        root.addView(Ui.text(this, "Notes", 30f, bold = true))
        editor = EditText(this).apply {
            setText(Prefs.get(context).getString(Focus.NOTES, ""))
            hint = "Write anything…"
            textSize = 19f
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = null
            setTextColor(Ui.INK)
        }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = save()
        })
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = Ui.dp(this@NotesActivity, 8) })
    }

    override fun onPause() {
        super.onPause()
        save()
    }

    private fun save() {
        Prefs.get(this).edit().putString(Focus.NOTES, editor.text.toString()).apply()
    }
}
