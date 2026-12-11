package com.inklayer.app

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.Calendar

/**
 * Batched notifications: non-essential notifications are snoozed until the next
 * delivery time and Android re-posts them then, all together. Calls, SMS, alarms,
 * calendar, home-screen apps and verification codes always come through at once.
 */
object Batch {
    const val MODE = "batch_mode"           // 0 = instantly, see [MODES]
    private const val HELD = "batch_held"   // JSON: notification key -> delivery time (epoch ms)

    /** Instantly: the user doesn't find notifications distracting (batching stays optional). */
    const val DEFAULT_MODE = 0

    /** Label and delivery hours for each mode (null = deliver instantly). */
    val MODES: List<Pair<String, List<Int>?>> = listOf(
        "instantly" to null,
        "every hour" to (0..23).toList(),
        "every 2 hours" to (0..23 step 2).toList(),
        "3 times a day (12:00, 17:00, 21:00)" to listOf(12, 17, 21),
    )

    fun mode(ctx: Context) = Prefs.get(ctx).getInt(MODE, DEFAULT_MODE).coerceIn(0, MODES.size - 1)

    /** Next delivery time strictly after [now] (epoch ms), or null when delivering instantly. */
    fun nextSlot(now: Long, mode: Int): Long? {
        val hours = MODES.getOrNull(mode)?.second ?: return null
        val c = Calendar.getInstance().apply { timeInMillis = now }
        repeat(2) { day ->
            for (h in hours) {
                val t = (c.clone() as Calendar).apply {
                    add(Calendar.DAY_OF_YEAR, day)
                    set(Calendar.HOUR_OF_DAY, h)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                if (t > now) return t
            }
        }
        return null
    }

    private val ESSENTIAL_CATEGORIES = setOf(
        Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_REMINDER,
        Notification.CATEGORY_EVENT, Notification.CATEGORY_NAVIGATION, Notification.CATEGORY_TRANSPORT,
        Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE, Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_STOPWATCH, Notification.CATEGORY_MISSED_CALL,
    )

    private val CODE_WORDS = Regex("""\b(otp|one[- ]time|verification code|security code|login code|passcode|is your code)\b""", RegexOption.IGNORE_CASE)

    /** Comes through right away, whatever the schedule. */
    fun essential(ctx: Context, sbn: StatusBarNotification): Boolean {
        val n = sbn.notification
        if (sbn.isOngoing || (n.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
        if (n.category in ESSENTIAL_CATEGORIES) return true
        if (Focus.essentialApp(ctx, sbn.packageName)) return true
        val ex = n.extras
        val text = listOfNotNull(
            ex.getCharSequence(Notification.EXTRA_TITLE),
            ex.getCharSequence(Notification.EXTRA_TEXT),
            ex.getCharSequence(Notification.EXTRA_BIG_TEXT),
        ).joinToString(" ")
        return CODE_WORDS.containsMatchIn(text)
    }

    // ------------------------------------------------------------ held notifications

    private fun load(ctx: Context): MutableMap<String, Long> {
        val raw = Prefs.get(ctx).getString(HELD, null) ?: return mutableMapOf()
        return try {
            val o = JSONObject(raw)
            o.keys().asSequence().associateWith { o.getLong(it) }.toMutableMap()
        } catch (_: Exception) { mutableMapOf() }
    }

    private fun save(ctx: Context, m: Map<String, Long>) {
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        Prefs.get(ctx).edit().putString(HELD, o.toString()).apply()
    }

    @Synchronized
    fun heldUntil(ctx: Context, key: String): Long? = load(ctx)[key]

    @Synchronized
    fun hold(ctx: Context, key: String, until: Long) {
        val m = load(ctx)
        val now = System.currentTimeMillis()
        m.entries.removeAll { it.value < now - 24 * 3600_000L } // forget old ones
        m[key] = until
        save(ctx, m)
    }

    @Synchronized
    fun release(ctx: Context, key: String) {
        val m = load(ctx)
        if (m.remove(key) != null) save(ctx, m)
    }

    /** Forget held keys Android no longer has snoozed (cancelled by their app, cleared...). */
    @Synchronized
    fun reconcile(ctx: Context, snoozedKeys: Set<String>) {
        val m = load(ctx)
        if (m.keys.retainAll(snoozedKeys)) save(ctx, m)
    }

    /** Notifications waiting, and when the next batch arrives. */
    fun waiting(ctx: Context): Pair<Int, Long?> {
        val now = System.currentTimeMillis()
        val future = load(ctx).values.filter { it > now }
        return future.size to future.minOrNull()
    }
}
