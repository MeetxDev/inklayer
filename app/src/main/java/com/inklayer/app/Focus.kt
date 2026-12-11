package com.inklayer.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Telephony
import android.telecom.TelecomManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** Productivity / distraction-control state shared by the launcher, the blocker and settings. */
object Focus {
    const val BLOCKED = "blocked_apps"
    const val PINNED = "pinned_apps"            // ordered, "pkg1|pkg2|..."
    const val BLOCK_SHORTS = "block_shorts"
    const val NOTIF_ONLY_HOME = "notif_only_home"
    const val PAGE_TURN = "page_turn"
    const val BLOCK_SITES = "block_sites"
    /** Off by default: notifications aren't a distraction for this user. */
    const val CLEAR_BLOCKED_NOTIFS = "clear_blocked_notifs"
    const val SETUP_DONE = "focus_setup_done"
    const val TASKS = "tasks"
    const val NOTES = "notes"

    const val MAX_PINNED = 7

    /**
     * Payments, UPI and banking: always shown exactly as they are (no e-ink layer,
     * which they block anyway) and never blockable, so paying always works.
     */
    val PAYMENT_APPS = setOf(
        "com.samsung.android.spay", "com.samsung.android.spayfw",
        "com.google.android.apps.nbu.paisa.user", "in.org.npci.upiapp", "com.phonepe.app",
        "net.one97.paytm", "in.amazon.mShop.android.shopping", "com.dreamplug.androidapp",
        "com.mobikwik_new", "com.freecharge.android", "com.whatsapp.w4b",
        "com.kotak811mobilebankingapp.instantsavingsupiscanandpayrecharge", "com.msf.kbank.mobile",
        "com.hdfcbank.android.now", "com.snapwork.hdfc", "com.sbi.lotusintouch", "com.sbi.upi",
        "com.csam.icici.bank.imobile", "com.axis.mobile", "com.bankofbaroda.mconnect",
        "com.pnb.pnbone", "com.idfcfirstbank.optimus", "com.indusind.mobile",
        "money.jupiter", "com.fi.money", "indwin.c3.shareapp",
    )

    /** Never blockable: this app, system UI, Settings, phone, payments. */
    val NEVER_BLOCK = setOf(
        "com.inklayer.app", "android", "com.android.systemui", "com.android.settings",
        "com.android.phone", "com.samsung.android.dialer", "com.google.android.dialer",
        "com.samsung.android.incallui", "com.sec.android.app.launcher",
    ) + PAYMENT_APPS

    /** Pre-selected on first setup (if installed), on top of everything in the Games category. */
    val KNOWN_DISTRACTIONS = setOf(
        "com.instagram.android", "com.instagram.lite", "com.facebook.katana", "com.facebook.lite",
        "com.snapchat.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
        "com.reddit.frontpage", "com.twitter.android", "com.pinterest", "tv.twitch.android.app",
        "com.netflix.mediaclient", "com.amazon.avod.thirdpartyclient", "in.startv.hotstar",
        "com.jio.media.ondemand", "com.sonyliv", "com.graymatrix.did", "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro", "com.moj.app", "in.mohalla.video", "com.eterno.shortvideos",
        "app.mihon", "eu.kanade.tachiyomi", "com.tachiyomi.sy",
    )

    /** Notifications from these always get through in strict mode. */
    private val ALWAYS_NOTIFY = setOf(
        "android", "com.android.systemui", "com.android.phone", "com.samsung.android.incallui",
        "com.sec.android.app.clockpackage", "com.google.android.deskclock",
        "com.samsung.android.calendar", "com.google.android.calendar", "com.inklayer.app",
    )

    // Last app the blocker sent away from, so the home screen can say so.
    @Volatile var lastBlockedLabel: String? = null
    @Volatile var lastBlockedAt = 0L

    fun noteBlocked(label: String) {
        lastBlockedLabel = label
        lastBlockedAt = SystemClock.uptimeMillis()
    }

    // ------------------------------------------------------------ apps

    data class App(val pkg: String, val label: String, val category: Int)

    fun launchableApps(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .map { App(it.activityInfo.packageName, it.loadLabel(pm).toString(), it.activityInfo.applicationInfo.category) }
            .filter { it.pkg != ctx.packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    fun label(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) { pkg }

    fun launch(ctx: Context, pkg: String): Boolean {
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(i); true } catch (_: Exception) { false }
    }

    // ------------------------------------------------------------ blocked

    fun blocked(ctx: Context): Set<String> =
        Prefs.get(ctx).getStringSet(BLOCKED, emptySet())!!.toSet() - NEVER_BLOCK

    fun setBlocked(ctx: Context, pkg: String, on: Boolean) {
        val s = Prefs.get(ctx).getStringSet(BLOCKED, emptySet())!!.toMutableSet()
        if (on) s.add(pkg) else s.remove(pkg)
        Prefs.get(ctx).edit().putStringSet(BLOCKED, s).apply()
    }

    fun suggestedBlocks(apps: List<App>): Set<String> =
        apps.filter { it.pkg in KNOWN_DISTRACTIONS || it.category == ApplicationInfo.CATEGORY_GAME }
            .map { it.pkg }.toSet() - NEVER_BLOCK

    // ------------------------------------------------------------ pinned (home screen)

    fun pinned(ctx: Context): List<String> {
        val raw = Prefs.get(ctx).getString(PINNED, null)
        val list = raw?.split('|')?.filter { it.isNotBlank() } ?: defaultPinned(ctx)
        val blocked = blocked(ctx)
        return list.filter { it !in blocked && ctx.packageManager.getLaunchIntentForPackage(it) != null }
    }

    fun togglePin(ctx: Context, pkg: String): Boolean {
        val cur = pinned(ctx).toMutableList()
        val nowPinned = if (pkg in cur) { cur.remove(pkg); false } else {
            if (cur.size >= MAX_PINNED) return false
            cur.add(pkg); true
        }
        Prefs.get(ctx).edit().putString(PINNED, cur.joinToString("|")).apply()
        return nowPinned
    }

    private fun defaultPinned(ctx: Context): List<String> {
        val pm = ctx.packageManager
        val out = ArrayList<String>()
        try { ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { out += it } } catch (_: Exception) {}
        try { Telephony.Sms.getDefaultSmsPackage(ctx)?.let { out += it } } catch (_: Exception) {}
        out += "com.whatsapp"
        pm.resolveActivity(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0)?.activityInfo?.packageName?.let { out += it }
        out += "com.google.android.apps.maps"
        listOf("com.samsung.android.calendar", "com.google.android.calendar")
            .firstOrNull { pm.getLaunchIntentForPackage(it) != null }?.let { out += it }
        out += "com.sec.android.app.clockpackage"
        return out.distinct().filter { pm.getLaunchIntentForPackage(it) != null }.take(MAX_PINNED)
    }

    // ------------------------------------------------------------ notifications

    fun notificationAllowed(ctx: Context, pkg: String): Boolean {
        val p = Prefs.get(ctx)
        if (p.getBoolean(CLEAR_BLOCKED_NOTIFS, false) && pkg in blocked(ctx)) return false
        if (!p.getBoolean(NOTIF_ONLY_HOME, false)) return true
        return essentialApp(ctx, pkg)
    }

    /** Phone, SMS, clock, calendar, system and home-screen apps. */
    fun essentialApp(ctx: Context, pkg: String): Boolean {
        if (pkg in ALWAYS_NOTIFY) return true
        try { if (pkg == ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage) return true } catch (_: Exception) {}
        try { if (pkg == Telephony.Sms.getDefaultSmsPackage(ctx)) return true } catch (_: Exception) {}
        return pkg in pinned(ctx)
    }

    // ------------------------------------------------------------ permissions

    fun hasUsageAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) ==
            AppOpsManager.MODE_ALLOWED
    }

    fun hasNotificationAccess(ctx: Context): Boolean =
        ctx.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(ctx, NotifyService::class.java))

    fun isDefaultHome(ctx: Context): Boolean {
        val r = ctx.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY,
        )
        return r?.activityInfo?.packageName == ctx.packageName
    }

    // ------------------------------------------------------------ screen time

    /** Foreground time today across all apps except this launcher, or null without usage access. */
    fun screenTimeToday(ctx: Context): Long? {
        if (!hasUsageAccess(ctx)) return null
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val start = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val now = System.currentTimeMillis()
        val events = usm.queryEvents(start, now)
        val e = UsageEvents.Event()
        val open = HashMap<String, Long>()
        var total = 0L
        fun counts(p: String) = p != ctx.packageName && p != "com.android.systemui"
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            val p = e.packageName
            when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> if (p !in open) open[p] = e.timeStamp
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                    open.remove(p)?.let { if (counts(p)) total += e.timeStamp - it }
            }
        }
        for ((p, t) in open) if (counts(p)) total += now - t
        return total
    }

    fun formatDuration(ms: Long): String {
        val m = ms / 60000
        return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
    }

    // ------------------------------------------------------------ tasks & notes

    data class Task(val text: String, val done: Boolean)

    fun tasks(ctx: Context): MutableList<Task> = try {
        val a = JSONArray(Prefs.get(ctx).getString(TASKS, "[]"))
        MutableList(a.length()) { i -> a.getJSONObject(i).let { Task(it.getString("t"), it.optBoolean("d")) } }
    } catch (_: Exception) { mutableListOf() }

    fun saveTasks(ctx: Context, list: List<Task>) {
        val a = JSONArray()
        for (t in list) a.put(JSONObject().put("t", t.text).put("d", t.done))
        Prefs.get(ctx).edit().putString(TASKS, a.toString()).apply()
    }
}
