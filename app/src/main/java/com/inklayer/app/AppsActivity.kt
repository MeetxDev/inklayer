package com.inklayer.app

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast

/**
 * All non-blocked apps as a plain, searchable text list. The keyboard opens straight
 * away; Enter opens the first match. Long-press to pin to home.
 */
class AppsActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var search: EditText
    private var apps: List<Focus.App> = emptyList()
    private var blockedApps: List<Focus.App> = emptyList()
    private var matches: List<Focus.App> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        val root = Ui.page(this, scroll = true)
        root.addView(Ui.text(this, "Apps", 30f, bold = true))
        root.addView(Ui.text(this, "Type to search · Enter opens the top result · long-press to add to home", 14f, Ui.MUTED))
        search = EditText(this).apply {
            hint = "Search apps"
            textSize = 20f
            setSingleLine()
            // No suggestions: with predictive text the filter only updates after each word.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, action, ev ->
                val enter = action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE ||
                    (ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN)
                if (enter) matches.firstOrNull()?.let { open(it) }
                enter
            }
        }
        root.addView(search, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@AppsActivity, 12) })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)

        val blocked = Focus.blocked(this)
        val all = Focus.launchableApps(this)
        apps = all.filter { it.pkg !in blocked }
        blockedApps = all.filter { it.pkg in blocked }
        show("")
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = show(s?.toString() ?: "")
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        search.requestFocus()
        search.post {
            getSystemService(InputMethodManager::class.java).showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun open(a: Focus.App) {
        Focus.launch(this, a.pkg)
        finish()
    }

    /** Lower-case letters and digits only, so "whats app" finds WhatsApp. */
    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun matchRank(a: Focus.App, q: String): Int {
        val label = norm(a.label)
        return when {
            label.startsWith(q) -> 0
            a.label.lowercase().split(' ', '-', '.').any { norm(it).startsWith(q) } -> 1
            label.contains(q) -> 2
            else -> -1
        }
    }

    private fun show(raw: String) {
        list.removeAllViews()
        val q = norm(raw)
        val pinned = Focus.pinned(this).toSet()
        matches = if (q.isEmpty()) apps else apps
            .map { it to matchRank(it, q) }
            .filter { it.second >= 0 }
            .sortedBy { it.second }
            .map { it.first }

        for (a in matches) {
            val label = if (a.pkg in pinned) "${a.label}  ·" else a.label
            val row = Ui.link(this, label, 21f) { open(a) }
            row.setOnLongClickListener {
                val wasPinned = a.pkg in Focus.pinned(this)
                val nowPinned = Focus.togglePin(this, a.pkg)
                val msg = when {
                    nowPinned -> "Added ${a.label} to home"
                    wasPinned -> "Removed ${a.label} from home"
                    else -> "Home holds ${Focus.MAX_PINNED} apps. Remove one first."
                }
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                show(raw)
                true
            }
            list.addView(row)
        }

        // Say so when the app exists but is blocked, instead of silently showing nothing.
        if (q.isNotEmpty()) {
            for (a in blockedApps.filter { matchRank(it, q) >= 0 }) {
                list.addView(Ui.text(this, "${a.label}: blocked (change in Focus)", 17f, Ui.MUTED).apply {
                    setPadding(0, Ui.dp(this@AppsActivity, 10), 0, Ui.dp(this@AppsActivity, 10))
                })
            }
            if (list.childCount == 0) list.addView(Ui.text(this, "No app called \"$raw\"", 17f, Ui.MUTED))
        }
    }
}
