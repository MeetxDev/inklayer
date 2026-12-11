package com.inklayer.app

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tiny view toolkit for the e-ink screens: black on white, big type, no icons. */
object Ui {
    val INK = Color.rgb(17, 17, 17)
    val MUTED = Color.rgb(110, 110, 110)
    val RULE = Color.rgb(210, 210, 210)
    val PAPER = Color.WHITE

    fun dp(ctx: Context, v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    /**
     * Sets up a full-screen page and returns the column to add content to.
     * [scroll] wraps it in a ScrollView; otherwise children can use weight to fill.
     */
    fun page(act: Activity, scroll: Boolean, pad: Int = 24): LinearLayout {
        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(PAPER)
        }
        val root: View = if (scroll) ScrollView(act).apply {
            setBackgroundColor(PAPER)
            isFillViewport = true
            addView(col, ViewGroup.LayoutParams(-1, -2))
        } else col
        val p = dp(act, pad)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(p + b.left, p + b.top, p + b.right, p + b.bottom)
            insets
        }
        act.setContentView(root)
        return col
    }

    fun text(ctx: Context, s: CharSequence, sp: Float, color: Int = INK, bold: Boolean = false, light: Boolean = false) =
        TextView(ctx).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            typeface = when {
                bold -> Typeface.create("sans-serif", Typeface.BOLD)
                light -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
        }

    /** Tappable text row. */
    fun link(ctx: Context, s: CharSequence, sp: Float, color: Int = INK, onClick: () -> Unit) =
        text(ctx, s, sp, color).apply {
            val v = dp(ctx, 10)
            setPadding(0, v, 0, v)
            isClickable = true
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            setOnClickListener { onClick() }
        }

    fun rule(ctx: Context) = View(ctx).apply {
        setBackgroundColor(RULE)
        layoutParams = LinearLayout.LayoutParams(-1, dp(ctx, 1)).apply {
            topMargin = dp(ctx, 14); bottomMargin = dp(ctx, 14)
        }
    }

    fun spacer(ctx: Context, weight: Float = 1f) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(-1, 0, weight)
    }

    fun gap(ctx: Context, h: Int) = View(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(-1, dp(ctx, h))
    }
}
