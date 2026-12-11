package com.inklayer.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.SystemClock
import android.util.TypedValue
import android.view.View

/** One thing to draw in a frame, in z-order. */
sealed class Layer {
    /** [invert] = paper mode: a dark-theme window drawn as ink on paper. */
    class Image(val bitmap: Bitmap, val x: Float, val y: Float, val bounds: Rect, val invert: Boolean = false) : Layer()
    class Blocked(val bounds: Rect) : Layer()
}

/**
 * Full-screen overlay that draws the last captured frame. The e-ink look comes from
 * a RuntimeShader RenderEffect applied to everything this view draws.
 *
 * New frames don't hard-cut in: the previous frame fades out over [InkConfig.fadeMs],
 * which reads like an e-ink partial-refresh waveform instead of a stutter.
 */
@SuppressLint("ViewConstructor")
class InkOverlayView(ctx: Context, private var cfg: InkConfig) : View(ctx) {

    private val shader = RuntimeShader(InkShader.SRC)
    private var layers: List<Layer> = emptyList()
    private var prev: List<Layer> = emptyList()
    private var invert = false
    private var fadeStart = 0L

    /** Home-screen wallpaper (the wallpaper layer itself can't be captured). */
    var wallpaper: Bitmap? = null
        set(v) { field = v; invalidate() }

    // No bitmap filtering: captures are drawn 1:1 on whole pixels, so filtering could only blur.
    private val paint = Paint()
    private val prevPaint = Paint()
    private val blockPaint = Paint().apply { color = Color.WHITE }
    private val invertPaint = Paint().apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        textSize = sp(16f)
    }
    private val smallText = Paint(textPaint).apply {
        textSize = sp(13f)
    }
    private val debugPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.BLACK
    }
    private val debugText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = sp(11f)
    }

    private fun sp(v: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    var debugInfo: String = ""

    /** Tapped element, drawn inverted until the app's reaction is on screen. */
    private var tapRect: Rect? = null
    private var tapAt = 0L
    // Inverts what is under it; the e-ink shader then turns that into a black, Kobo-style highlight.
    private val tapPaint = Paint().apply { color = Color.WHITE; blendMode = android.graphics.BlendMode.DIFFERENCE }
    private val endTap = Runnable { tapRect = null; invalidate() }

    /** Instant touch acknowledgement: no capture needed, so it appears within one display frame. */
    fun tapHighlight(r: Rect) {
        tapRect = Rect(r)
        tapAt = SystemClock.uptimeMillis()
        removeCallbacks(endTap)
        postDelayed(endTap, TAP_MAX_MS)
        invalidate()
    }

    private val endFlash = Runnable {
        invert = false
        rebuildEffect()
        invalidate()
    }

    init {
        rebuildEffect()
    }

    fun applyConfig(c: InkConfig) {
        cfg = c
        rebuildEffect()
        invalidate()
    }

    /**
     * Show a new frame. [previous] is what was on screen before (used for the fade and
     * for residual ghosting). [flash] = full e-ink refresh (brief inverted frame first).
     */
    fun show(frame: List<Layer>, previous: List<Layer>, flash: Boolean) {
        layers = frame
        prev = previous
        // The app's reaction has arrived: drop the highlight (but keep it visible briefly
        // even if this frame was already on its way when the tap happened).
        if (tapRect != null) {
            val left = TAP_MIN_MS - (SystemClock.uptimeMillis() - tapAt)
            removeCallbacks(endTap)
            if (left <= 0) tapRect = null else postDelayed(endTap, left)
        }
        if (flash) {
            fadeStart = 0L
            removeCallbacks(endFlash)
            invert = true
            rebuildEffect()
            postDelayed(endFlash, FLASH_MS)
        } else if (cfg.fadeMs > 0 && previous.isNotEmpty()) {
            fadeStart = SystemClock.uptimeMillis()
        }
        invalidate()
    }

    fun clear() {
        layers = emptyList()
        prev = emptyList()
        invalidate()
    }

    private fun rebuildEffect() {
        shader.setFloatUniform("levels", cfg.levels.coerceIn(2, 64).toFloat())
        shader.setFloatUniform("dither", if (cfg.dither) 1f else 0f)
        shader.setFloatUniform("contrast", cfg.contrast)
        shader.setFloatUniform("darkness", cfg.darkness.coerceIn(0.5f, 3f))
        shader.setFloatUniform("invert", if (invert) 1f else 0f)
        shader.setFloatUniform("grain", if (cfg.grain) InkShader.GRAIN_AMOUNT else 0f)
        shader.setFloatUniform("sharpen", cfg.sharpen)
        shader.setFloatUniform("colorBoost", cfg.colorBoost)
        shader.setFloatUniform("paper", InkShader.PAPER)
        shader.setFloatUniform("ink", InkShader.INK)
        setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "cur"))
    }

    /** 1 -> 0 over the fade, ease-out. */
    private fun fadeAlpha(): Float {
        if (fadeStart == 0L || cfg.fadeMs <= 0) return 0f
        val t = (SystemClock.uptimeMillis() - fadeStart).toFloat() / cfg.fadeMs
        if (t >= 1f) { fadeStart = 0L; return 0f }
        val r = 1f - t
        return r * r
    }

    override fun onDraw(canvas: Canvas) {
        drawBase(canvas)
        drawLayers(canvas, layers, paint)
        if (!invert && prev.isNotEmpty()) {
            val fade = fadeAlpha()
            val a = maxOf(fade, cfg.ghost)
            if (a > 0.004f) {
                // Draw the whole previous frame (same base + dim) into one layer and blend it,
                // so unchanged areas stay exactly the same during the fade.
                val save = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (a.coerceIn(0f, 1f) * 255).toInt())
                drawBase(canvas)
                drawLayers(canvas, prev, prevPaint)
                canvas.restoreToCount(save)
            }
            if (fade > 0f) postInvalidateOnAnimation()
        }
        tapRect?.let { canvas.drawRect(it, tapPaint) }
        if (cfg.debug) drawDebug(canvas)
    }

    private val dimPaint = Paint().apply { color = Color.argb(70, 0, 0, 0) }
    private val darkBase = Color.rgb(60, 60, 60)

    private fun drawBase(canvas: Canvas) {
        val wp = wallpaper
        if (wp != null && !wp.isRecycled) {
            canvas.drawBitmap(wp, 0f, 0f, paint)
            // slight dim so white home-screen labels stay readable on bright wallpapers
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        } else {
            canvas.drawColor(darkBase)
        }
    }

    private fun drawLayers(canvas: Canvas, list: List<Layer>, p: Paint) {
        for (l in list) when (l) {
            is Layer.Image -> if (!l.bitmap.isRecycled) canvas.drawBitmap(l.bitmap, l.x, l.y, if (l.invert) invertPaint else p)
            is Layer.Blocked -> {
                canvas.drawRect(l.bounds, blockPaint)
                val cx = l.bounds.exactCenterX()
                val cy = l.bounds.exactCenterY()
                canvas.drawText("This app hides its screen", cx, cy - textPaint.textSize, textPaint)
                canvas.drawText("so it can't be shown in e-ink mode.", cx, cy + 4, textPaint)
                canvas.drawText("Add it to Pass-through in InkLayer to use it.", cx, cy + textPaint.textSize * 2, smallText)
            }
        }
    }

    private fun drawDebug(canvas: Canvas) {
        for (l in layers) {
            val b = when (l) {
                is Layer.Image -> l.bounds
                is Layer.Blocked -> l.bounds
            }
            canvas.drawRect(b, debugPaint)
        }
        var y = height * 0.45f
        for (line in debugInfo.lines()) {
            canvas.drawText(line, 24f, y, debugText)
            y += debugText.textSize * 1.3f
        }
    }

    companion object {
        const val FLASH_MS = 140L
        const val TAP_MIN_MS = 180L
        const val TAP_MAX_MS = 1600L
    }
}
