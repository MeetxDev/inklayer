package com.inklayer.app

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var focusStatus: TextView
    private lateinit var pauseState: TextView
    private lateinit var pauseButton: Button

    /**
     * Pause = normal phone; resume = e-ink phone. The default home app can't be switched
     * by an app, so the home-app picker is opened with a hint of what to choose.
     */
    private fun setPaused(paused: Boolean) {
        prefs.edit().putBoolean(Prefs.PAUSED, paused).apply()
        if (!paused) SystemTweaks.ensureServiceEnabled(this)
        refreshStatus()
        val wantInkHome = !paused
        if (Focus.isDefaultHome(this) != wantInkHome) {
            Toast.makeText(
                this,
                if (paused) "Paused. Now choose One UI Home as your home app." else "Resumed. Now choose InkLayer as your home app.",
                Toast.LENGTH_LONG,
            ).show()
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } else {
            Toast.makeText(this, if (paused) "InkLayer paused" else "InkLayer resumed", Toast.LENGTH_SHORT).show()
        }
    }
    private lateinit var appsBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs.get(this)

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }
        val scroll = ScrollView(this).apply { addView(root) }
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)

        pauseState = text("", 17f).apply { setTypeface(typeface, Typeface.BOLD) }
        pauseButton = button("") { setPaused(!prefs.getBoolean(Prefs.PAUSED, false)) }
        note("Pause turns everything off (e-ink layer, grayscale, blocking, page turns, notification filter) and gives you your normal phone back. Resume turns it all on again. No computer needed.")

        status = text("", 15f)
        button("Open Accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val d = InkConfig()
        fun pct(f: Float) = Math.round(f * 100)

        header("Focus")
        focusStatus = text("", 14f)
        button("Choose blocked apps") { startActivity(Intent(this, BlockActivity::class.java)) }
        button("Set InkLayer as home screen") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        switch("Block Shorts, Reels and short video feeds", Focus.BLOCK_SHORTS, true)
        switch("Also block their websites in browsers", Focus.BLOCK_SITES, true)
        switch("Volume keys turn pages", Focus.PAGE_TURN, true)
        note("Volume keys still change volume while music or a call is playing.")

        header("Notifications (all off = every notification as normal)")
        switch("Clear notifications from blocked apps", Focus.CLEAR_BLOCKED_NOTIFS, false)
        switch("Only notify from calls, SMS and home-screen apps", Focus.NOTIF_ONLY_HOME, false)
        slider("Deliver other notifications", Batch.MODE, 0, Batch.MODES.size - 1, Batch.DEFAULT_MODE) { Batch.MODES[it].first }
        note("With batching on, calls, SMS, alarms, calendar, home-screen apps and one-time codes still come through right away; everything else arrives together at the delivery time.")

        header("Display")
        switch("E-ink layer on", Prefs.ENABLED, d.enabled)
        slider("Refresh rate", Prefs.FPS, 1, 3, d.fps) { "$it fps" + if (it == 3) " (Android max)" else "" }

        header("Text and image quality")
        switch("Paper mode: dark screens become ink on paper", Prefs.PAPER_MODE, d.paperMode)
        slider("Text darkness", Prefs.DARKNESS, 100, 200, pct(d.darkness)) { "$it%" }
        slider("Contrast", Prefs.CONTRAST, 80, 200, pct(d.contrast)) { "$it%" }
        slider("Sharpening", Prefs.SHARPEN, 0, 150, pct(d.sharpen)) { if (it == 0) "off" else "$it%" }
        slider("Colour separation", Prefs.COLOR_BOOST, 0, 60, pct(d.colorBoost)) { "$it%" }
        slider("Grey levels", Prefs.LEVELS, 2, 16, d.levels) { "$it" }
        switch("Dithering (smoother photos, grainier text)", Prefs.DITHER, d.dither)
        switch("Paper texture", Prefs.GRAIN, d.grain)

        header("Refresh behaviour")
        switch("Page-turn scrolling (no in-between frames)", Prefs.PAGE_SCROLL, d.pageScroll)
        switch("Instant tap highlight", Prefs.TAP_FEEDBACK, d.tapFeedback)
        note("Scrolling holds the page still and shows where it lands in one jump, like turning a page. Tapped buttons go black at once while the app responds.")
        switch("Flash when switching apps", Prefs.FLASH_ON_SWITCH, d.flashOnSwitch)
        slider("Also flash every", Prefs.FLASH_EVERY, 0, 20, d.flashEvery) { if (it == 0) "off" else "$it page turns" }
        slider("Refresh fade", Prefs.FADE_MS, 0, 400, d.fadeMs) { if (it == 0) "off (sharpest)" else "$it ms" }
        slider("Ghosting", Prefs.GHOST, 0, 20, pct(d.ghost)) { if (it == 0) "off" else "$it%" }
        note("The screen only redraws when something actually changed, like a real e-ink panel.")

        header("Apps that block screen capture")
        switch("Block them (banking, password managers…)", Prefs.BLOCK_SECURE, true)
        note(
            "Some apps mark their whole screen as secure, so it can't be captured. When this is on " +
                "they show a blank page instead. When off, they show through normally (still " +
                "grayscale if system tweaks are on, but at full speed). DRM video (Netflix, Prime, " +
                "Hotstar) always shows black with sound."
        )

        header("System")
        switch("Grayscale, no animations, 60 Hz", Prefs.TWEAKS, true)
        switch("Debug outlines", Prefs.DEBUG, false)

        header("Pass-through apps")
        note("Checked apps are shown exactly as they are, with no e-ink layer (camera, maps, bank…).")
        appsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(appsBox)
        loadApps()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getBoolean(Prefs.ENABLED, true)) SystemTweaks.ensureServiceEnabled(this)
        refreshStatus()
    }

    private fun refreshStatus() {
        val paused = prefs.getBoolean(Prefs.PAUSED, false)
        pauseState.text = if (paused) "InkLayer is paused: your phone is normal" else "InkLayer is on"
        pauseButton.text = if (paused) "Resume InkLayer" else "Pause InkLayer (normal phone)"

        val svc = SystemTweaks.isServiceEnabled(this)
        val perm = SystemTweaks.canWrite(this)
        val sb = StringBuilder()
        sb.append(if (svc) "✓ Accessibility service is on\n" else "✗ Accessibility service is OFF: turn on \"InkLayer e-ink display\" in Accessibility settings (Installed apps)\n")
        sb.append(
            if (perm) "✓ System permission granted (auto-restart, grayscale, 60 Hz)"
            else "✗ System permission missing. From a PC run:\nadb shell pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
        )
        status.text = sb.toString()
        status.setTextIsSelectable(true)

        val pkg = packageName
        val f = StringBuilder()
        f.append(if (Focus.isDefaultHome(this)) "✓ InkLayer is the home screen\n" else "✗ Not the home screen: tap \"Set InkLayer as home screen\"\n")
        f.append(
            if (Focus.hasUsageAccess(this)) "✓ Screen time access\n"
            else "✗ Screen time access missing:\nadb shell appops set $pkg GET_USAGE_STATS allow\n"
        )
        f.append(
            if (Focus.hasNotificationAccess(this)) "✓ Notification filter is on"
            else "✗ Notification filter is off:\nadb shell cmd notification allow_listener $pkg/$pkg.NotifyService"
        )
        focusStatus.text = f.toString()
        focusStatus.setTextIsSelectable(true)
    }

    // ------------------------------------------------------------ apps list

    private fun loadApps() {
        val loading = text("Loading apps…", 14f, appsBox)
        Thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(intent, 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { it.first != packageName }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
            runOnUiThread {
                appsBox.removeView(loading)
                val excluded = prefs.getStringSet(Prefs.EXCLUDED, emptySet())!!
                for ((pkg, label) in apps) {
                    val cb = CheckBox(this).apply {
                        text = label
                        isChecked = pkg in excluded
                        setOnCheckedChangeListener { _, checked ->
                            val set = prefs.getStringSet(Prefs.EXCLUDED, emptySet())!!.toMutableSet()
                            if (checked) set.add(pkg) else set.remove(pkg)
                            prefs.edit().putStringSet(Prefs.EXCLUDED, set).apply()
                        }
                    }
                    appsBox.addView(cb)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------ tiny view helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float, parent: LinearLayout = root) = TextView(this).apply {
        text = s
        textSize = size
        setPadding(0, dp(6), 0, dp(6))
        parent.addView(this)
    }

    private fun note(s: String) = text(s, 13f).apply { alpha = 0.7f }

    private fun header(s: String) = text(s, 18f).apply {
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
        root.addView(this)
    }

    private fun switch(label: String, key: String, def: Boolean) = Switch(this).apply {
        text = label
        textSize = 15f
        isChecked = prefs.getBoolean(key, def)
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean(key, c).apply() }
        root.addView(this)
    }

    private fun slider(label: String, key: String, min: Int, max: Int, def: Int, fmt: (Int) -> String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val name = TextView(this).apply { text = label; textSize = 15f }
        val value = TextView(this).apply { textSize = 15f; gravity = Gravity.END }
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(value)
        root.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        val cur = prefs.getInt(key, def).coerceIn(min, max)
        value.text = fmt(cur)
        val bar = SeekBar(this).apply {
            this.min = min
            this.max = max
            progress = cur
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    value.text = fmt(p)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    prefs.edit().putInt(key, s.progress).apply()
                }
            })
        }
        root.addView(bar)
    }
}
