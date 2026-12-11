package com.inklayer.app

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * Notification filter. Granted over ADB:
 *   adb shell cmd notification allow_listener com.inklayer.app/com.inklayer.app.NotifyService
 *
 *  - blocked apps (and, in strict mode, anything non-essential): removed;
 *  - everything else that isn't essential: held back and delivered in batches
 *    ([Batch]). Held notifications are snoozed, so Android itself re-posts them
 *    at delivery time, even if this app was restarted in between.
 */
class NotifyService : NotificationListenerService() {

    override fun onListenerConnected() {
        reconcile()
        try { activeNotifications?.forEach { filter(it) } } catch (t: Throwable) { Log.w(TAG, "initial sweep failed", t) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try { filter(sbn) } catch (t: Throwable) { Log.w(TAG, "filter failed", t) }
        reconcile()
    }

    /** Keep the "N waiting" count on the home screen true to what Android holds. */
    private fun reconcile() {
        try {
            val keys = snoozedNotifications?.map { it.key }?.toSet() ?: return
            Batch.reconcile(this, keys)
        } catch (t: Throwable) { Log.w(TAG, "reconcile failed", t) }
    }

    private fun filter(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (Prefs.get(this).getBoolean(Prefs.PAUSED, false)) return
        if (!Focus.notificationAllowed(this, pkg)) {
            try {
                if (sbn.isClearable) cancelNotification(sbn.key)
                else snoozeNotification(sbn.key, 12 * 60 * 60 * 1000L)
                Log.i(TAG, "notification removed from $pkg")
            } catch (t: Throwable) {
                Log.w(TAG, "could not remove notification from $pkg", t)
            }
            return
        }

        val now = System.currentTimeMillis()
        val slot = Batch.nextSlot(now, Batch.mode(this)) ?: return
        // Never snooze a group summary: Android snoozes the whole group with it, which
        // would also hold back essential children (an OTP grouped with other messages).
        if ((sbn.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) != 0) return
        if (Batch.essential(this, sbn) || sensitive(sbn)) return

        // Re-posted by Android at its delivery time: let it through this time.
        val until = Batch.heldUntil(this, sbn.key)
        if (until != null && now >= until - DELIVERY_GRACE_MS) {
            Batch.release(this, sbn.key)
            return
        }
        snoozeNotification(sbn.key, slot - now)
        Batch.hold(this, sbn.key, slot)
        Log.i(TAG, "notification from $pkg held until ${java.util.Date(slot)}")
    }

    /**
     * Android 15+ hides one-time codes from listeners like this one (so the text check
     * can't see them) but marks such notifications as sensitive: always let those through.
     */
    private fun sensitive(sbn: StatusBarNotification): Boolean = try {
        val r = Ranking()
        // Ranking.hasSensitiveContent() exists on the phone (Android 15+) but not in compileSdk 35.
        currentRanking.getRanking(sbn.key, r) &&
            Ranking::class.java.getMethod("hasSensitiveContent").invoke(r) == true
    } catch (_: Throwable) { false }

    companion object {
        private const val TAG = "InkLayer"
        private const val DELIVERY_GRACE_MS = 2 * 60 * 1000L
    }
}
