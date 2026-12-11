package com.inklayer.app

import android.app.Activity
import android.graphics.Paint
import android.os.Bundle
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/** Simple task list. Tap a task to tick it off, long-press to delete. */
class TasksActivity : Activity() {

    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.page(this, scroll = true)
        root.addView(Ui.text(this, "Tasks", 30f, bold = true))
        root.addView(Ui.text(this, "Tap to tick off · long-press to delete", 14f, Ui.MUTED))

        val input = EditText(this).apply {
            hint = "Add a task"
            textSize = 19f
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        input.setOnEditorActionListener { v, actionId, event ->
            val enter = actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (enter) {
                val t = v.text.toString().trim()
                if (t.isNotEmpty()) {
                    val tasks = Focus.tasks(this)
                    tasks.add(0, Focus.Task(t, false))
                    Focus.saveTasks(this, tasks)
                    v.text = ""
                    render()
                }
                true
            } else false
        }
        root.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@TasksActivity, 12) })

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        root.addView(Ui.rule(this))
        root.addView(Ui.link(this, "Clear finished tasks", 16f, Ui.MUTED) {
            Focus.saveTasks(this, Focus.tasks(this).filter { !it.done })
            render()
        })
        render()
    }

    private fun render() {
        list.removeAllViews()
        val tasks = Focus.tasks(this)
        // open tasks first, then finished ones
        val order = tasks.indices.sortedBy { if (tasks[it].done) 1 else 0 }
        for (i in order) {
            val t = tasks[i]
            val row = Ui.link(this, (if (t.done) "●  " else "○  ") + t.text, 20f, if (t.done) Ui.MUTED else Ui.INK) {
                val cur = Focus.tasks(this)
                if (i < cur.size) {
                    cur[i] = cur[i].copy(done = !cur[i].done)
                    Focus.saveTasks(this, cur)
                    render()
                }
            }
            if (t.done) row.paintFlags = row.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            row.setOnLongClickListener {
                val cur = Focus.tasks(this)
                if (i < cur.size) {
                    cur.removeAt(i)
                    Focus.saveTasks(this, cur)
                    render()
                }
                true
            }
            list.addView(row)
        }
    }
}
