package com.inklayer.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log

/**
 * System-wide settings that make the phone behave more like e-ink. All need
 * WRITE_SECURE_SETTINGS, granted once over ADB:
 *   adb shell pm grant com.inklayer.app android.permission.WRITE_SECURE_SETTINGS
 *
 * - System grayscale (colour-correction "monochromacy"): applies to everything,
 *   including pass-through apps and DRM video that the overlay cannot capture.
 * - All animations off (e-ink can't animate; also makes captures crisper).
 * - Samsung "Standard" 60 Hz motion smoothness.
 */
object SystemTweaks {
    private const val TAG = "InkLayer"
    private const val SAVED = "tweaks_saved"

    private const val DALT_ENABLED = "accessibility_display_daltonizer_enabled"
    private const val DALT_MODE = "accessibility_display_daltonizer"
    private const val SAMSUNG_REFRESH = "refresh_rate_mode" // 0 = Standard (60 Hz)

    private val ANIMS = listOf(
        Settings.Global.WINDOW_ANIMATION_SCALE,
        Settings.Global.TRANSITION_ANIMATION_SCALE,
        Settings.Global.ANIMATOR_DURATION_SCALE,
    )

    fun canWrite(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun apply(ctx: Context, on: Boolean): Boolean {
        if (!canWrite(ctx)) return false
        val cr = ctx.contentResolver
        val p = Prefs.get(ctx)
        if (on) {
            if (!p.getBoolean(SAVED, false)) {
                // Remember the user's own values so turning InkLayer off restores them.
                val e = p.edit()
                e.putString("o_$DALT_ENABLED", Settings.Secure.getString(cr, DALT_ENABLED))
                e.putString("o_$DALT_MODE", Settings.Secure.getString(cr, DALT_MODE))
                e.putString("o_$SAMSUNG_REFRESH", Settings.Secure.getString(cr, SAMSUNG_REFRESH))
                for (a in ANIMS) e.putString("o_$a", Settings.Global.getString(cr, a))
                e.putBoolean(SAVED, true).apply()
            }
            safe { Settings.Secure.putInt(cr, DALT_MODE, 0) }
            safe { Settings.Secure.putInt(cr, DALT_ENABLED, 1) }
            safe { Settings.Secure.putInt(cr, SAMSUNG_REFRESH, 0) }
            for (a in ANIMS) safe { Settings.Global.putFloat(cr, a, 0f) }
        } else if (p.getBoolean(SAVED, false)) {
            safe { Settings.Secure.putString(cr, DALT_ENABLED, p.getString("o_$DALT_ENABLED", "0")) }
            // Restore the mode, but never leave it unset: Samsung can flip "enabled" back on
            // later, and an unset mode then means red-green colour correction (tinted screen).
            // -1 = disabled, so the screen stays neutral even then.
            val mode = p.getString("o_$DALT_MODE", null)?.takeIf { it != "0" || p.getString("o_$DALT_ENABLED", "0") == "1" } ?: "-1"
            safe { Settings.Secure.putString(cr, DALT_MODE, mode) }
            p.getString("o_$SAMSUNG_REFRESH", null)?.let { v -> safe { Settings.Secure.putString(cr, SAMSUNG_REFRESH, v) } }
            for (a in ANIMS) safe { Settings.Global.putString(cr, a, p.getString("o_$a", "1.0")) }
            p.edit().putBoolean(SAVED, false).apply()
        }
        return true
    }

    /**
     * While the tweaks are on, put them back if something else changed them (turning
     * Developer options off resets the animation scales and colour simulation).
     */
    fun reassert(ctx: Context) {
        if (!canWrite(ctx) || !Prefs.get(ctx).getBoolean(SAVED, false)) return
        val cr = ctx.contentResolver
        var fixed = false
        if (Settings.Secure.getInt(cr, DALT_MODE, -2) != 0) { safe { Settings.Secure.putInt(cr, DALT_MODE, 0) }; fixed = true }
        if (Settings.Secure.getInt(cr, DALT_ENABLED, 0) != 1) { safe { Settings.Secure.putInt(cr, DALT_ENABLED, 1) }; fixed = true }
        if (Settings.Secure.getInt(cr, SAMSUNG_REFRESH, -1) != 0) { safe { Settings.Secure.putInt(cr, SAMSUNG_REFRESH, 0) }; fixed = true }
        for (a in ANIMS) if (Settings.Global.getFloat(cr, a, 1f) != 0f) { safe { Settings.Global.putFloat(cr, a, 0f) }; fixed = true }
        if (fixed) Log.i(TAG, "system tweaks re-applied")
    }

    /**
     * Makes sure our accessibility service is switched on. Samsung sometimes turns
     * accessibility services off (e.g. after a crash); this puts it back.
     */
    fun ensureServiceEnabled(ctx: Context): Boolean {
        if (!canWrite(ctx)) return false
        val cr = ctx.contentResolver
        val me = ComponentName(ctx, InkService::class.java)
        val cur = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val already = cur.split(':').any { ComponentName.unflattenFromString(it) == me }
        if (already) {
            // Listed but the master switch is off (e.g. after a revert): turn it on too.
            if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                safe { Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1) }
            }
            return true
        }
        return safe {
            val v = if (cur.isBlank()) me.flattenToString() else "$cur:${me.flattenToString()}"
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, v)
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }
    }

    fun isServiceEnabled(ctx: Context): Boolean {
        val me = ComponentName(ctx, InkService::class.java)
        val cur = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return cur.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private inline fun safe(block: () -> Unit): Boolean = try {
        block(); true
    } catch (t: Throwable) {
        Log.w(TAG, "settings write failed", t); false
    }
}
