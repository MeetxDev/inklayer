package com.inklayer.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** After a reboot or app update, switch the e-ink service back on if it was dropped. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Prefs.get(ctx).getBoolean(Prefs.ENABLED, true)) {
            SystemTweaks.ensureServiceEnabled(ctx)
        }
    }
}
