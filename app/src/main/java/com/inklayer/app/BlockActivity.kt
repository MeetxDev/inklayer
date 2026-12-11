package com.inklayer.app

import android.app.Activity
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout

/** Choose which apps are blocked. Blocked apps are hidden and can't be opened. */
class BlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.page(this, scroll = true)
        root.addView(Ui.text(this, "Blocked apps", 30f, bold = true))
        root.addView(
            Ui.text(
                this,
                "Ticked apps disappear from your app list and " +
                    "opening them sends you back home. Phone, Settings and InkLayer can't be blocked.",
                14f, Ui.MUTED,
            ),
        )

        val p = Prefs.get(this)
        val apps = Focus.launchableApps(this).filter { it.pkg !in Focus.NEVER_BLOCK }
        if (!p.getBoolean(Focus.SETUP_DONE, false)) {
            // First run: pre-select games and well-known time sinks.
            val suggested = Focus.suggestedBlocks(apps)
            val cur = p.getStringSet(Focus.BLOCKED, emptySet())!!.toMutableSet()
            cur.addAll(suggested)
            p.edit().putStringSet(Focus.BLOCKED, cur).putBoolean(Focus.SETUP_DONE, true).apply()
            root.addView(Ui.text(this, "Games and common time sinks are pre-selected. Adjust as you like.", 14f, bold = true)
                .apply { setPadding(0, Ui.dp(context, 10), 0, 0) })
        }

        val blocked = Focus.blocked(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // blocked first, so the current choice is easy to review
        for (a in apps.sortedBy { if (it.pkg in blocked) 0 else 1 }) {
            list.addView(CheckBox(this).apply {
                text = a.label
                textSize = 18f
                setTextColor(Ui.INK)
                isChecked = a.pkg in blocked
                setPadding(Ui.dp(context, 6), Ui.dp(context, 8), 0, Ui.dp(context, 8))
                setOnCheckedChangeListener { _, on -> Focus.setBlocked(this@BlockActivity, a.pkg, on) }
            })
        }
        root.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@BlockActivity, 12) })
    }
}
