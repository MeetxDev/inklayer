package com.inklayer.app

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.Date

/**
 * The e-ink home screen: time, date, battery, screen time, today's tasks and a short
 * list of chosen apps as plain text. No icons, no badges, no feeds.
 */
class HomeActivity : Activity() {

    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var status: TextView
    private lateinit var message: TextView
    private lateinit var setup: TextView
    private lateinit var tasksBox: LinearLayout
    private lateinit var appsBox: LinearLayout

    private val tick = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refreshClock()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Ui.page(this, scroll = false, pad = 28)

        clock = Ui.text(this, "", 76f, light = true)
        date = Ui.text(this, "", 19f)
        status = Ui.text(this, "", 15f, Ui.MUTED).apply { setPadding(0, Ui.dp(context, 4), 0, 0) }
        message = Ui.text(this, "", 16f, bold = true).apply {
            visibility = View.GONE
            setPadding(0, Ui.dp(context, 14), 0, 0)
        }
        setup = Ui.link(this, "Set up focus: choose apps to block  →", 16f) {
            startActivity(Intent(this, BlockActivity::class.java))
        }
        root.addView(clock)
        root.addView(date)
        root.addView(status)
        root.addView(message)
        root.addView(setup)
        root.addView(Ui.rule(this))

        tasksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(tasksBox)

        root.addView(Ui.spacer(this))

        appsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(appsBox)

        root.addView(Ui.rule(this))
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun barItem(label: String, onClick: () -> Unit) {
            val t = Ui.link(this, label, 17f, onClick = onClick).apply { gravity = Gravity.CENTER }
            bar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        barItem("Apps") { startActivity(Intent(this, AppsActivity::class.java)) }
        barItem("Tasks") { startActivity(Intent(this, TasksActivity::class.java)) }
        barItem("Notes") { startActivity(Intent(this, NotesActivity::class.java)) }
        barItem("Focus") { startActivity(Intent(this, MainActivity::class.java)) }
        root.addView(bar)
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(tick, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, RECEIVER_NOT_EXPORTED)
        refreshClock()
        refreshStatus()
        refreshTasks()
        refreshApps()

        val since = SystemClock.uptimeMillis() - Focus.lastBlockedAt
        val label = Focus.lastBlockedLabel
        if (label != null && since < 8000) {
            message.text = "$label is blocked. Stay focused."
            message.visibility = View.VISIBLE
        } else {
            message.visibility = View.GONE
        }
        setup.visibility = if (Prefs.get(this).getBoolean(Focus.SETUP_DONE, false)) View.GONE else View.VISIBLE
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(tick) } catch (_: Exception) {}
    }

    @Deprecated("Home screen: back does nothing")
    @Suppress("DEPRECATION")
    override fun onBackPressed() { /* this is the home screen */ }

    private fun refreshClock() {
        val now = Date()
        clock.text = DateFormat.format(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm", now)
        date.text = DateFormat.format("EEEE, d MMMM", now)
    }

    private fun refreshStatus() {
        val battery = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val (held, next) = Batch.waiting(this)
        val waiting = if (held > 0 && next != null) {
            val at = DateFormat.format(if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", Date(next))
            "\n$held notification${if (held == 1) "" else "s"} waiting until $at"
        } else ""
        status.text = "$battery%$waiting"
        Thread {
            val st = try { Focus.screenTimeToday(this) } catch (_: Exception) { null }
            if (st != null) runOnUiThread { status.text = "$battery%   ·   ${Focus.formatDuration(st)} screen time today$waiting" }
        }.start()
    }

    private fun refreshTasks() {
        tasksBox.removeAllViews()
        val open = Focus.tasks(this).filter { !it.done }
        val openTasks = { startActivity(Intent(this, TasksActivity::class.java)) }
        if (open.isEmpty()) {
            tasksBox.addView(Ui.link(this, "No tasks for today. Add one  →", 17f, Ui.MUTED, openTasks))
        } else {
            tasksBox.addView(Ui.text(this, "TODAY", 13f, Ui.MUTED, bold = true))
            for (t in open.take(4)) tasksBox.addView(Ui.link(this, "○  ${t.text}", 18f, onClick = openTasks))
            if (open.size > 4) tasksBox.addView(Ui.link(this, "+ ${open.size - 4} more", 15f, Ui.MUTED, openTasks))
        }
    }

    private fun refreshApps() {
        appsBox.removeAllViews()
        for (pkg in Focus.pinned(this)) {
            val label = Focus.label(this, pkg)
            appsBox.addView(Ui.link(this, label, 26f) {
                if (!Focus.launch(this, pkg)) Toast.makeText(this, "Can't open $label", Toast.LENGTH_SHORT).show()
            })
        }
    }
}
