package com.inklayer.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.media.AudioManager
import android.view.KeyEvent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The e-ink layer.
 *
 * A few times per second it takes a screenshot of each on-screen window *separately*
 * (AccessibilityService.takeScreenshotOfWindow, Android 14+). Capturing window by
 * window means our own overlay is never in the picture, so there is no feedback
 * loop. The captured windows are composited in z-order inside [InkOverlayView],
 * which sits on top of everything (TYPE_ACCESSIBILITY_OVERLAY) and lets every touch
 * pass straight through to the real app underneath.
 *
 * Like a real e-ink panel, the screen is only redrawn when the picture actually
 * changed: every capture is compared against what is on screen (a small luminance
 * thumbnail per window), and identical captures are thrown away.
 */
class InkService : AccessibilityService(), SharedPreferences.OnSharedPreferenceChangeListener {

    /**
     * Small luminance thumbnail of a capture, for change detection, plus its tone:
     * [opaque] = share of cells that are solid; [dark]/[mid] = share of those solid
     * cells that are dark / mid-grey (photos and video have lots of mid-grey).
     */
    private class Sig(val w: Int, val h: Int, val luma: ByteArray, val opaque: Float, val dark: Float, val mid: Float)

    private class Shot(val bitmap: Bitmap, val bounds: Rect, val sig: Sig?)

    private val handler = Handler(Looper.getMainLooper())
    private val guard = FocusGuard(this)
    private lateinit var prefs: SharedPreferences
    private lateinit var wm: WindowManager
    private var cfg = InkConfig()

    private var overlay: InkOverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var running = false
    private var passThrough = false

    /** What is on screen now, per window id. */
    private val cache = HashMap<Int, Shot>()
    private val secureIds = HashSet<Int>()
    private var lastOrder: List<Int> = emptyList()
    private var currentFrame: List<Layer> = emptyList()
    private var prevFrame: List<Layer> = emptyList()
    private val allBitmaps: MutableSet<Bitmap> = Collections.newSetFromMap(IdentityHashMap())
    private var recycleNext: List<Bitmap> = emptyList()

    private var roundInFlight = false
    private var roundStart = 0L
    private var dirtySinceTick = true
    /** Redraw everything without a flash (settings changed, back from pass-through). */
    private var redrawPending = true
    /** Next redraw is a full e-ink refresh with a flash (app switch). */
    private var flashPending = false
    private var lastFgPkg: String? = null
    private var pageTurns = 0

    /** Signature of the most recent capture per window (shown or not), to tell when motion stops. */
    private var lastSeen = HashMap<Int, Sig?>()
    private var lastSeenOrder: List<Int> = emptyList()
    /** When we started holding the old page while content moves (0 = not holding). */
    private var holdStart = 0L
    private var prevMotion = 0f
    private var lastScrollAt = 0L
    private var statHolds = 0
    private var tweakChecks = 0

    // stats / debug
    private var lastRoundMs = 0L
    private var secureCount = 0
    private var throttledCount = 0
    private var lastChanged = 0f
    private var statRounds = 0
    private var statDraws = 0
    private var statFlashes = 0
    private var statStart = 0L

    /** When the next capture round is due (uptime ms). */
    private var nextTickAt = Long.MAX_VALUE

    private val tick = object : Runnable {
        override fun run() {
            nextTickAt = Long.MAX_VALUE
            if (!running) return
            try {
                doTick()
            } catch (t: Throwable) {
                Log.e(TAG, "tick failed", t)
                roundInFlight = false
            }
            // Idle cadence: keep checking at the target rate (video, clocks, etc.).
            scheduleAt(SystemClock.uptimeMillis() + roundGap())
        }
    }

    private fun roundGap() = maxOf(cfg.intervalMs, MIN_ROUND_GAP_MS)

    /** Schedule the next round at [at], unless one is already due sooner. */
    private fun scheduleAt(at: Long) {
        if (!running || at >= nextTickAt) return
        handler.removeCallbacks(tick)
        nextTickAt = at
        handler.postAtTime(tick, at)
    }

    /**
     * Something on screen changed (tap, scroll, new text...): capture soon instead of
     * waiting for the next idle tick, but never faster than Android allows.
     */
    private fun captureSoon() {
        if (!running || roundInFlight) return
        val now = SystemClock.uptimeMillis()
        scheduleAt(maxOf(now + EVENT_DEBOUNCE_MS, roundStart + roundGap()))
    }

    private val wallpaperReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = reloadWallpaper()
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onServiceConnected() {
        instance = this
        prefs = Prefs.get(this)
        cfg = InkConfig.load(prefs)
        guard.reload(prefs)
        prefs.registerOnSharedPreferenceChangeListener(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        if (cfg.tweaks && cfg.active) SystemTweaks.apply(this, true)
        @Suppress("DEPRECATION")
        registerReceiver(wallpaperReceiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED), RECEIVER_NOT_EXPORTED)
        updateRunning()
    }

    override fun onDestroy() {
        instance = null
        try { unregisterReceiver(wallpaperReceiver) } catch (_: Exception) {}
        stop()
        if (::prefs.isInitialized) {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            if (cfg.tweaks) SystemTweaks.apply(this, false)
        }
        super.onDestroy()
    }

    override fun onInterrupt() {}

    override fun onSharedPreferenceChanged(p: SharedPreferences, key: String?) {
        guard.reload(p)
        if (key == Focus.TASKS || key == Focus.NOTES || key == Focus.PINNED) return
        val old = cfg
        cfg = InkConfig.load(p)
        if (old.tweaks != cfg.tweaks || (old.active != cfg.active && cfg.tweaks)) {
            SystemTweaks.apply(this, cfg.tweaks && cfg.active)
        }
        overlay?.applyConfig(cfg)
        redrawPending = true
        updateRunning()
        captureSoon()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // rotation: resize the overlay to the new real screen size
        val v = overlay ?: return
        val lp = overlayParams ?: return
        val size = realSize()
        lp.width = size.first
        lp.height = size.second
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
        redrawPending = true
        reloadWallpaper()
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        try { guard.onEvent(e) } catch (t: Throwable) { Log.w(TAG, "focus guard failed", t) }
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> onTap(e)
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> lastScrollAt = SystemClock.uptimeMillis()
        }
        // Events only tell us *when* to look; whether anything changed is decided by
        // comparing pixels, since many apps send change events constantly.
        dirtySinceTick = true
        captureSoon()
    }

    /** Invert the tapped element right away, before the (slow) capture shows the app's reaction. */
    private fun onTap(e: AccessibilityEvent) {
        if (!cfg.tapFeedback || passThrough) return
        val v = overlay ?: return
        val src = try { e.source } catch (_: Exception) { null } ?: return
        val r = Rect()
        src.getBoundsInScreen(r)
        if (r.isEmpty) return
        val screen = v.width.toLong() * v.height
        if (screen <= 0 || r.width().toLong() * r.height() > screen * TAP_MAX_FRACTION) return
        v.tapHighlight(r)
        Log.d(TAG, "tap highlight $r")
    }

    /** Volume keys turn pages like an e-reader (but stay volume keys for calls and media). */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!guard.pageTurn) return false
        val forward = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            KeyEvent.KEYCODE_VOLUME_UP -> false
            else -> return false
        }
        val am = getSystemService(AudioManager::class.java)
        if (!getSystemService(PowerManager::class.java).isInteractive) return false
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return false
        if (am.isMusicActive || am.mode != AudioManager.MODE_NORMAL) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val (w, h) = realSize()
            try { guard.turnPage(forward, w, h) } catch (t: Throwable) { Log.w(TAG, "page turn failed", t) }
            dirtySinceTick = true
            captureSoon()
        }
        return true
    }

    // ---------------------------------------------------------------- wallpaper

    /**
     * The wallpaper is its own layer that window capture can't see, so without this
     * the launcher's white labels sit on white paper. Needs MANAGE_EXTERNAL_STORAGE
     * (granted by appops over ADB); without it we fall back to a dark base.
     */
    private fun reloadWallpaper() {
        val v = overlay ?: return
        Thread {
            val bmp = try {
                val d = WallpaperManager.getInstance(this).drawable
                if (d == null) null else {
                    val (w, h) = realSize()
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val iw = if (d.intrinsicWidth > 0) d.intrinsicWidth else w
                    val ih = if (d.intrinsicHeight > 0) d.intrinsicHeight else h
                    val s = maxOf(w.toFloat() / iw, h.toFloat() / ih) // centre-crop
                    val dw = (iw * s).toInt()
                    val dh = (ih * s).toInt()
                    val l = (w - dw) / 2
                    val t = (h - dh) / 2
                    d.setBounds(l, t, l + dw, t + dh)
                    d.draw(Canvas(out))
                    out
                }
            } catch (t: Throwable) {
                Log.w(TAG, "wallpaper not readable (${t.javaClass.simpleName}); using dark base")
                null
            }
            Log.i(TAG, "wallpaper loaded=${bmp != null}")
            handler.post {
                if (overlay !== v) { bmp?.recycle(); return@post }
                val old = v.wallpaper
                v.wallpaper = bmp
                old?.recycle()
            }
        }.start()
    }

    // ---------------------------------------------------------------- running state

    private fun updateRunning() {
        if (cfg.active && !running) start()
        else if (!cfg.active && running) stop()
    }

    private fun start() {
        ensureOverlay()
        running = true
        redrawPending = true
        handler.removeCallbacks(tick)
        nextTickAt = Long.MAX_VALUE
        scheduleAt(SystemClock.uptimeMillis())
        reloadWallpaper()
    }

    private fun stop() {
        running = false
        handler.removeCallbacks(tick)
        nextTickAt = Long.MAX_VALUE
        overlay?.let {
            it.clear()
            it.wallpaper?.recycle()
            it.wallpaper = null
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        overlay = null
        overlayParams = null
        cache.clear()
        secureIds.clear()
        lastOrder = emptyList()
        lastSeen = HashMap()
        lastSeenOrder = emptyList()
        holdStart = 0L
        prevMotion = 0f
        paperInvert.clear()
        paperVotes.clear()
        currentFrame = emptyList()
        prevFrame = emptyList()
        recycleNext.forEach { it.recycle() }
        recycleNext = emptyList()
        allBitmaps.forEach { it.recycle() }
        allBitmaps.clear()
        roundInFlight = false
    }

    private fun realSize(): Pair<Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        d.getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun ensureOverlay() {
        if (overlay != null) return
        val (w, h) = realSize()
        val lp = WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            // Translucent so that when the view is hidden (pass-through) the real screen shows.
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            title = "InkLayer"
        }
        val v = InkOverlayView(this, cfg)
        // Until the first frame is captured, show nothing (pass-through) instead of a blank page.
        v.visibility = View.INVISIBLE
        wm.addView(v, lp)
        overlay = v
        overlayParams = lp
        passThrough = true
    }

    private fun setPassThrough(on: Boolean) {
        if (passThrough == on) return
        passThrough = on
        overlay?.visibility = if (on) View.INVISIBLE else View.VISIBLE
        if (on) redrawPending = true
    }

    // ---------------------------------------------------------------- capture loop

    private fun doTick() {
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) return
        if (roundInFlight && SystemClock.uptimeMillis() - roundStart < 2000) return

        val wins = try { windows } catch (_: Exception) { emptyList<AccessibilityWindowInfo>() }
        val list = wins
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedBy { it.layer }
        if (list.isEmpty()) return

        // Foreground app window: focused application window, else the top-most one.
        val fg = list.lastOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            ?: list.lastOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val fgPkg = try { fg?.root?.packageName?.toString() } catch (_: Exception) { null }

        if (fgPkg != null && (fgPkg in cfg.excluded || fgPkg in Focus.PAYMENT_APPS)) {
            setPassThrough(true)
            lastFgPkg = fgPkg
            return
        }
        // Switching to another app = full e-ink refresh with a flash.
        if (fgPkg != null && fgPkg != lastFgPkg) {
            if (lastFgPkg != null && cfg.flashOnSwitch) flashPending = true
            lastFgPkg = fgPkg
        }

        val order = list.map { it.id }
        val bounds = HashMap<Int, Rect>()
        for (w in list) bounds[w.id] = Rect().also { w.getBoundsInScreen(it) }
        val fgId = fg?.id

        val results = HashMap<Int, Any>() // Bitmap or Int error code
        var remaining = order.size
        dirtySinceTick = false
        roundInFlight = true
        roundStart = SystemClock.uptimeMillis()

        fun done() {
            remaining--
            if (remaining == 0) commit(order, bounds, results, fgId)
        }

        for (id in order) {
            try {
                takeScreenshotOfWindow(id, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(r: ScreenshotResult) {
                        val hb = r.hardwareBuffer
                        val bmp = Bitmap.wrapHardwareBuffer(hb, r.colorSpace)
                        hb.close()
                        results[id] = bmp ?: ERR_WRAP
                        done()
                    }

                    override fun onFailure(errorCode: Int) {
                        results[id] = errorCode
                        done()
                    }
                })
            } catch (t: Throwable) {
                Log.w(TAG, "takeScreenshotOfWindow($id) threw", t)
                results[id] = ERR_WRAP
                done()
            }
        }
    }

    private fun commit(
        order: List<Int>,
        bounds: Map<Int, Rect>,
        results: Map<Int, Any>,
        fgId: Int?,
    ) {
        roundInFlight = false
        lastRoundMs = SystemClock.uptimeMillis() - roundStart
        statRounds++
        if (!running) {
            results.values.filterIsInstance<Bitmap>().forEach { it.recycle() }
            return
        }

        val ov = overlay
        val sw = ov?.width ?: 0
        val sh = ov?.height ?: 0
        val screenArea = maxOf(1L, sw.toLong() * sh)

        secureCount = 0
        throttledCount = 0
        var fgSecure = false
        var structural = order != lastOrder
        var changedArea = 0f
        var motionArea = 0f
        val newShots = HashMap<Int, Shot>()
        val newSecure = HashSet<Int>()
        val newSeen = HashMap<Int, Sig?>()

        for (id in order) {
            val b = bounds[id] ?: continue
            val area = b.width().toFloat() * b.height()
            when (val r = results[id]) {
                is Bitmap -> {
                    val sig = signature(r)
                    newSeen[id] = sig
                    motionArea += if (lastSeen.containsKey(id)) area * diffFraction(lastSeen[id], sig) else area
                    val old = cache[id]
                    if (old == null || old.bounds != b || id in secureIds) {
                        structural = true
                        changedArea += area
                    } else {
                        changedArea += area * diffFraction(old.sig, sig)
                    }
                    newShots[id] = Shot(r, Rect(b), sig)
                }
                AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> {
                    secureCount++
                    newSecure += id
                    if (id == fgId) fgSecure = true
                    if (id !in secureIds) structural = true
                }
                else -> {
                    if (r == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) throttledCount++
                    // keep showing the last good capture of this window
                }
            }
        }

        val changed = changedArea / screenArea
        val motion = if (order != lastSeenOrder) 1f else motionArea / screenArea
        lastSeen = newSeen
        lastSeenOrder = order
        lastChanged = changed

        // Page-turn behaviour: while a big part of the screen is still moving (scroll,
        // fling, page loading), keep the old page up and show only the settled result,
        // in one jump. A phone shows every in-between frame; e-ink doesn't.
        val now = SystemClock.uptimeMillis()
        val bigChange = structural || changed >= HOLD_MIN_FRACTION
        // Only hold when it is really ongoing motion (scrolling, or still changing since the
        // last capture), so a tap that opens a new screen still shows on the first capture.
        val moving = now - lastScrollAt < SCROLL_EVENT_WINDOW_MS || prevMotion >= SETTLED_FRACTION
        prevMotion = motion
        if (cfg.pageScroll && bigChange && moving && motion >= SETTLED_FRACTION && !redrawPending &&
            currentFrame.isNotEmpty() && (holdStart == 0L || now - holdStart < MAX_HOLD_MS)
        ) {
            if (holdStart == 0L) holdStart = now
            statHolds++
            newShots.values.forEach { it.bitmap.recycle() }
            logStats(order.size)
            captureSoon()
            return
        }
        holdStart = 0L

        val anyChange = structural || changed >= MIN_CHANGED_FRACTION || redrawPending || flashPending

        if (!anyChange) {
            // Identical to what is on screen: do nothing at all (no redraw = no flicker).
            newShots.values.forEach { it.bitmap.recycle() }
            logStats(order.size)
            if (dirtySinceTick) captureSoon()
            return
        }

        // Accept this round's captures.
        for ((id, s) in newShots) {
            cache[id] = s
            allBitmaps.add(s.bitmap)
        }
        cache.keys.retainAll(order.toSet())
        for (id in newSecure) cache.remove(id)
        secureIds.clear()
        secureIds.addAll(newSecure)
        lastOrder = order

        updatePaper(order, fgId)
        val layers = ArrayList<Layer>()
        for (id in order) {
            if (id in secureIds) {
                if (cfg.blockSecure) bounds[id]?.let { layers += Layer.Blocked(it) }
            } else {
                cache[id]?.let { layers += place(it.bitmap, it.bounds, sw, sh, paperInvert[id] == true) }
            }
        }

        // An app that blocks capture is shown as it is (bank, password manager, UPI...),
        // except streaming apps, which stay blank (with sound) when blocking is on.
        if (fgSecure && (!cfg.blockSecure || lastFgPkg !in Focus.KNOWN_DISTRACTIONS)) {
            setPassThrough(true)
            recycleUnused()
            return
        }
        if (layers.isEmpty()) return
        setPassThrough(false)

        if (changed >= PAGE_TURN_FRACTION) pageTurns++
        var flash = flashPending
        if (cfg.flashEvery > 0 && pageTurns >= cfg.flashEvery) flash = true
        if (flash) {
            pageTurns = 0
            statFlashes++
        }
        val fade = !flash && !redrawPending
        flashPending = false
        redrawPending = false

        prevFrame = if (fade) currentFrame else emptyList()
        currentFrame = layers
        statDraws++

        ov?.let { v ->
            if (cfg.debug) {
                v.debugInfo = "InkLayer debug\nwindows: ${order.size}  secure: $secureCount  throttled: $throttledCount\n" +
                    "changed: ${"%.2f".format(changed * 100)}%  round: ${lastRoundMs} ms\nscreen: ${sw}x$sh"
            }
            v.show(layers, prevFrame, flash)
        }
        recycleUnused()
        logStats(order.size)
        // Changes arrived while we were capturing: go again as soon as allowed.
        if (dirtySinceTick) captureSoon()
    }

    // ---------------------------------------------------------------- change detection

    /** Luminance thumbnail (1 cell per SIG_CELL x SIG_CELL pixels) of a capture. */
    private fun signature(bmp: Bitmap): Sig? = try {
        val soft = bmp.copy(Bitmap.Config.ARGB_8888, false)
        if (soft == null) null else {
            val gw = maxOf(1, soft.width / SIG_CELL)
            val gh = maxOf(1, soft.height / SIG_CELL)
            val small = Bitmap.createScaledBitmap(soft, gw, gh, true)
            val px = IntArray(gw * gh)
            small.getPixels(px, 0, gw, 0, 0, gw, gh)
            if (small !== soft) small.recycle()
            soft.recycle()
            val luma = ByteArray(px.size)
            var opaque = 0
            var dark = 0
            var mid = 0
            for (i in px.indices) {
                val c = px[i]
                val a = (c ushr 24) and 0xff
                val r = (c shr 16) and 0xff
                val g = (c shr 8) and 0xff
                val bl = c and 0xff
                val l = (r * 77 + g * 150 + bl * 29) shr 8
                // include alpha so transparent vs opaque regions differ
                luma[i] = (l * a / 255).toByte()
                if (a > 200) {
                    opaque++
                    if (l < TONE_DARK) dark++ else if (l <= TONE_LIGHT) mid++
                }
            }
            val n = maxOf(1, opaque).toFloat()
            Sig(gw, gh, luma, opaque.toFloat() / px.size, dark / n, mid / n)
        }
    } catch (t: Throwable) {
        Log.w(TAG, "signature failed", t)
        null
    }

    /** Fraction (0..1) of thumbnail cells that visibly differ. */
    private fun diffFraction(a: Sig?, b: Sig?): Float {
        if (a == null || b == null || a.w != b.w || a.h != b.h) return 1f
        var n = 0
        val x = a.luma
        val y = b.luma
        for (i in x.indices) {
            if (abs((x[i].toInt() and 0xff) - (y[i].toInt() and 0xff)) > SIG_THRESHOLD) n++
        }
        return n.toFloat() / x.size
    }

    /**
     * Where to draw a window capture, on whole pixels (a half-pixel offset would
     * resample and blur the whole window). Captures are usually exactly the window
     * bounds; full-screen surfaces go at 0,0; dialogs with shadow insets are centred.
     */
    private fun place(bmp: Bitmap, b: Rect, sw: Int, sh: Int, invert: Boolean): Layer.Image {
        val x = placeAxis(bmp.width, b.left, b.right, sw)
        val y = placeAxis(bmp.height, b.top, b.bottom, sh)
        return Layer.Image(bmp, x.toFloat(), y.toFloat(), b, invert)
    }

    // ---------------------------------------------------------------- paper mode

    /** Windows currently shown inverted (dark theme turned into ink on paper). */
    private val paperInvert = HashMap<Int, Boolean>()
    /** Rounds in a row a window has voted for the other state (avoids flip-flopping on video). */
    private val paperVotes = HashMap<Int, Int>()

    /**
     * Paper mode: a window that is mostly dark with little mid-grey is a dark-theme
     * text screen, so it is inverted to dark text on light paper. Photos and video
     * have lots of mid-grey and are left alone. Mostly transparent windows (status
     * bar, navigation bar) follow the app underneath, so their icons stay visible.
     */
    private fun updatePaper(order: List<Int>, fgId: Int?) {
        paperInvert.keys.retainAll(order.toSet())
        paperVotes.keys.retainAll(order.toSet())
        if (!cfg.paperMode) { paperInvert.clear(); return }
        val solid = ArrayList<Int>()
        for (id in order) {
            val s = cache[id]?.sig ?: continue
            if (s.opaque < PAPER_MIN_OPAQUE) continue
            solid += id
            val was = paperInvert[id] == true
            val want = if (was) s.dark >= 0.45f && s.mid <= 0.35f else s.dark >= 0.6f && s.mid <= 0.25f
            if (want == was) {
                paperVotes.remove(id)
            } else {
                // New windows decide at once; a window already on screen must agree twice.
                val votes = (paperVotes[id] ?: 0) + 1
                if (id !in paperInvert || votes >= 2) {
                    paperInvert[id] = want
                    paperVotes.remove(id)
                    if (cfg.debug) Log.d(TAG, "paper window $id invert=$want dark=${s.dark} mid=${s.mid}")
                } else paperVotes[id] = votes
            }
        }
        val follow = fgId?.let { paperInvert[it] } ?: false
        for (id in order) if (id !in solid) paperInvert[id] = follow
    }

    /**
     * Position of a capture along one axis. The accessibility bounds can be smaller than
     * the real window: for the keyboard they are only its touchable part (bottom half),
     * while the capture is the whole window surface, which ends at the screen edge.
     */
    private fun placeAxis(len: Int, start: Int, end: Int, screen: Int): Int = when {
        len == end - start -> start
        len == screen -> 0
        len > end - start && end >= screen && start > 0 -> screen - len // anchored to bottom/right (keyboard)
        len > end - start && start <= 0 -> 0                               // anchored to top/left
        else -> (start - (len - (end - start)) / 2f).roundToInt()          // shadowed dialog: centred
    }

    /** One logcat line every ~5 s: `adb logcat -s InkLayer` shows what the layer is doing. */
    private fun logStats(windowCount: Int) {
        val now = SystemClock.uptimeMillis()
        if (statStart == 0L) statStart = now
        val span = now - statStart
        if (span >= 5000) {
            Log.i(
                TAG,
                "checks/s=%.1f redraws/s=%.1f holds=%d flashes=%d lastChanged=%.2f%% windows=%d secure=%d throttled=%d round=%dms".format(
                    statRounds * 1000f / span, statDraws * 1000f / span, statHolds, statFlashes, lastChanged * 100,
                    windowCount, secureCount, throttledCount, lastRoundMs,
                ),
            )
            if (cfg.tweaks && ++tweakChecks % 6 == 0) SystemTweaks.reassert(this) // ~every 30 s
            statHolds = 0
            statRounds = 0
            statDraws = 0
            statFlashes = 0
            statStart = now
        }
    }

    /** Recycle bitmaps no longer used anywhere, one round late so the GPU is done with them. */
    private fun recycleUnused() {
        recycleNext.forEach { if (!it.isRecycled) it.recycle() }
        val live: MutableSet<Bitmap> = Collections.newSetFromMap(IdentityHashMap())
        cache.values.forEach { live.add(it.bitmap) }
        for (l in currentFrame) if (l is Layer.Image) live.add(l.bitmap)
        for (l in prevFrame) if (l is Layer.Image) live.add(l.bitmap)
        val dead = allBitmaps.filter { it !in live }
        allBitmaps.removeAll(dead.toSet())
        recycleNext = dead
    }

    companion object {
        private const val TAG = "InkLayer"
        private const val ERR_WRAP = -1
        private const val EVENT_DEBOUNCE_MS = 50L

        /** Android rate-limits window screenshots to ~1 per 333 ms per window; stay just above. */
        private const val MIN_ROUND_GAP_MS = 350L

        /** Change detection: thumbnail cell size (px) and per-cell luminance tolerance (0-255). */
        private const val SIG_CELL = 8
        private const val SIG_THRESHOLD = 6

        /** Less than this fraction of the screen changed = treat as unchanged (~250 px). */
        private const val MIN_CHANGED_FRACTION = 0.0001f

        /** More than this fraction changed = a "page turn" (for the optional page-count flash). */
        private const val PAGE_TURN_FRACTION = 0.35f

        /** Page-turn scrolling: hold the old page while >= this much of the screen differs from it... */
        private const val HOLD_MIN_FRACTION = 0.08f
        /** ...and the content is still moving (changed this much since the previous capture)... */
        private const val SETTLED_FRACTION = 0.01f
        /** ...but never longer than this (video, endless flings still update about once a second). */
        private const val MAX_HOLD_MS = 1200L
        /** A scroll event this recent counts as "moving". */
        private const val SCROLL_EVENT_WINDOW_MS = 700L

        /** Paper mode: luminance below = dark, above = light (0-255); min solid share to judge a window. */
        private const val TONE_DARK = 80
        private const val TONE_LIGHT = 170
        private const val PAPER_MIN_OPAQUE = 0.3f

        /** Tap highlight skipped for elements bigger than this fraction of the screen (whole pages). */
        private const val TAP_MAX_FRACTION = 0.4f

        @Volatile
        var instance: InkService? = null
            private set
    }
}
