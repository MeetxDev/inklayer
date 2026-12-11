package com.inklayer.app

import android.content.Context
import android.content.SharedPreferences

object Prefs {
    const val NAME = "inklayer"

    const val ENABLED = "enabled"
    const val FPS = "fps"
    const val LEVELS = "levels"
    const val DITHER = "dither"
    const val CONTRAST = "contrast"         // percent
    const val DARKNESS = "text_darkness"    // percent (gamma x100)
    const val SHARPEN = "sharpen"           // percent
    const val COLOR_BOOST = "color_boost"   // percent
    const val FADE_MS = "fade_ms"
    const val GHOST = "ghost_v2"            // percent
    const val FLASH_ON_SWITCH = "flash_on_switch"
    const val FLASH_EVERY = "flash_pages"   // 0 = off
    const val GRAIN = "grain"
    const val BLOCK_SECURE = "block_secure"
    const val TWEAKS = "tweaks"
    const val DEBUG = "debug"
    const val EXCLUDED = "excluded"
    const val TAP_FEEDBACK = "tap_feedback"
    const val PAGE_SCROLL = "page_scroll"
    const val PAPER_MODE = "paper_mode"
    /** Everything off (layer, tweaks, blocking, notification filter): phone back to normal. */
    const val PAUSED = "paused"

    fun get(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
}

/** Defaults are tuned for crisp, Kobo-like text and no unnecessary flicker. */
data class InkConfig(
    val enabled: Boolean = true,
    val fps: Int = 3,
    val levels: Int = 16,
    val dither: Boolean = false,
    val contrast: Float = 1.1f,
    val darkness: Float = 1.15f,
    val sharpen: Float = 0.5f,
    val colorBoost: Float = 0.3f,
    val fadeMs: Int = 0,
    val ghost: Float = 0f,
    val flashOnSwitch: Boolean = true,
    val flashEvery: Int = 0,
    val grain: Boolean = false,
    val blockSecure: Boolean = true,
    val tweaks: Boolean = true,
    val debug: Boolean = false,
    val excluded: Set<String> = emptySet(),
    /** Tapped buttons invert instantly, like an e-reader acknowledging a touch. */
    val tapFeedback: Boolean = true,
    /** While content moves (scroll, fling, loading), hold the old page; show the settled one in one jump. */
    val pageScroll: Boolean = true,
    /** Dark-theme screens are shown inverted: dark text on light paper, like real e-ink. */
    val paperMode: Boolean = true,
    val paused: Boolean = false,
) {
    val intervalMs: Long get() = 1000L / fps.coerceIn(1, 10)

    /** The e-ink layer (and its system tweaks) should be running. */
    val active: Boolean get() = enabled && !paused

    companion object {
        private val D = InkConfig()

        fun load(p: SharedPreferences) = InkConfig(
            enabled = p.getBoolean(Prefs.ENABLED, D.enabled),
            fps = p.getInt(Prefs.FPS, D.fps),
            levels = p.getInt(Prefs.LEVELS, D.levels),
            dither = p.getBoolean(Prefs.DITHER, D.dither),
            contrast = p.getInt(Prefs.CONTRAST, pct(D.contrast)) / 100f,
            darkness = p.getInt(Prefs.DARKNESS, pct(D.darkness)) / 100f,
            sharpen = p.getInt(Prefs.SHARPEN, pct(D.sharpen)) / 100f,
            colorBoost = p.getInt(Prefs.COLOR_BOOST, pct(D.colorBoost)) / 100f,
            fadeMs = p.getInt(Prefs.FADE_MS, D.fadeMs),
            ghost = p.getInt(Prefs.GHOST, pct(D.ghost)) / 100f,
            flashOnSwitch = p.getBoolean(Prefs.FLASH_ON_SWITCH, D.flashOnSwitch),
            flashEvery = p.getInt(Prefs.FLASH_EVERY, D.flashEvery),
            grain = p.getBoolean(Prefs.GRAIN, D.grain),
            blockSecure = p.getBoolean(Prefs.BLOCK_SECURE, D.blockSecure),
            tweaks = p.getBoolean(Prefs.TWEAKS, D.tweaks),
            debug = p.getBoolean(Prefs.DEBUG, D.debug),
            excluded = p.getStringSet(Prefs.EXCLUDED, emptySet())!!.toSet(),
            tapFeedback = p.getBoolean(Prefs.TAP_FEEDBACK, D.tapFeedback),
            pageScroll = p.getBoolean(Prefs.PAGE_SCROLL, D.pageScroll),
            paperMode = p.getBoolean(Prefs.PAPER_MODE, D.paperMode),
            paused = p.getBoolean(Prefs.PAUSED, D.paused),
        )

        private fun pct(f: Float) = Math.round(f * 100)
    }
}
