package com.inklayer.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

/**
 * Distraction control running inside the accessibility service:
 *  - blocked apps: sent home the moment they come to the front,
 *  - short-form video (YouTube Shorts, Instagram Reels...): backed out of,
 *  - volume keys turn pages (scroll one screen), like an e-reader.
 */
class FocusGuard(private val svc: AccessibilityService) {

    private var blocked: Set<String> = emptySet()
    private var blockShorts = true
    var pageTurn = true
        private set

    private var lastShortsCheck = 0L
    private var lastKick = 0L

    /** Websites of blocked apps, e.g. reddit.com when Reddit is blocked. */
    private var blockedSites: Set<String> = emptySet()
    private var lastSiteCheck = 0L

    fun reload(p: SharedPreferences) {
        if (p.getBoolean(Prefs.PAUSED, false)) {
            // Paused: the phone behaves completely normally.
            blocked = emptySet(); blockShorts = false; pageTurn = false; blockedSites = emptySet()
            return
        }
        blocked = p.getStringSet(Focus.BLOCKED, emptySet())!!.toSet() - Focus.NEVER_BLOCK
        blockShorts = p.getBoolean(Focus.BLOCK_SHORTS, true)
        pageTurn = p.getBoolean(Focus.PAGE_TURN, true)
        blockedSites = if (p.getBoolean(Focus.BLOCK_SITES, true)) {
            blocked.flatMap { APP_SITES[it].orEmpty() }.toSet()
        } else emptySet()
    }

    fun onEvent(e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        val type = e.eventType

        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg in blocked) {
            kick(pkg)
            return
        }

        BROWSER_URL_IDS[pkg]?.let { checkSite(pkg, it, type); return }

        if (!blockShorts) return
        val ids = SHORT_VIDEO_IDS[pkg] ?: return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            type != AccessibilityEvent.TYPE_VIEW_SCROLLED
        ) return
        val now = SystemClock.uptimeMillis()
        if (now - lastShortsCheck < 300 || now - lastKick < 1500) return
        lastShortsCheck = now
        val root = svc.rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        for (id in ids) {
            val hit = root.findAccessibilityNodeInfosByViewId(id).any { it.isVisibleToUser }
            if (hit) {
                lastKick = now
                Log.i(TAG, "short-form video blocked: $id")
                svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                toast("Short videos are blocked. Stay focused.")
                return
            }
        }
    }

    private fun kick(pkg: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastKick < 800) return
        lastKick = now
        val label = Focus.label(svc, pkg)
        Focus.noteBlocked(label)
        Log.i(TAG, "blocked app: $pkg")
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        toast("$label is blocked")
    }

    // ------------------------------------------------------------ websites

    /**
     * Reads the browser's address bar and leaves the page if it is the website of a
     * blocked app. Skipped while the address bar is being edited (it holds whatever
     * is being typed, not the page).
     */
    private fun checkSite(pkg: String, urlIds: List<String>, type: Int) {
        if (blockedSites.isEmpty()) return
        if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return
        val now = SystemClock.uptimeMillis()
        if (now - lastSiteCheck < 400 || now - lastKick < 1200) return
        lastSiteCheck = now
        val root = svc.rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return
        val bar = urlIds.asSequence()
            .flatMap { root.findAccessibilityNodeInfosByViewId(it).asSequence() }
            .firstOrNull { it.isVisibleToUser } ?: return
        if (bar.isFocused) return
        val host = hostOf(bar.text?.toString() ?: return) ?: return
        val site = blockedSites.firstOrNull { host == it || host.endsWith(".$it") } ?: return
        lastKick = now
        Log.i(TAG, "blocked site: $host")
        // Back leaves the page (and closes a tab that an app or link opened).
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        toast("$site is blocked")
    }

    private fun hostOf(url: String): String? {
        var s = url.trim().lowercase()
        if (s.isEmpty() || ' ' in s) return null // a search, not an address
        s = s.substringAfter("://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        if ('.' !in s) return null
        return s.removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
    }

    private fun toast(msg: String) =Toast.makeText(svc, msg, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------ page turning

    /** Scroll the main list/page of the foreground app by one screen. */
    fun turnPage(forward: Boolean, screenW: Int, screenH: Int) {
        val root = svc.rootInActiveWindow
        val target = root?.let { findScrollable(it) }
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val ok = target?.performAction(action) ?: false
        Log.i(TAG, "page turn ${if (forward) "fwd" else "back"}: ${target?.className}/${target?.viewIdResourceName} scrolled=$ok")
        // Already at the top/bottom of a real list: do nothing (a swipe could trigger pull-to-refresh).
        if (target == null) swipe(forward, screenW, screenH)
    }

    /** Largest visible scrollable node = the app's main content. */
    private fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        var seen = 0
        val r = Rect()
        while (q.isNotEmpty() && seen < 800) {
            val n = q.removeFirst()
            seen++
            if (n.isScrollable && n.isVisibleToUser) {
                n.getBoundsInScreen(r)
                val area = r.width() * r.height()
                if (area > bestArea) { best = n; bestArea = area }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) }
        }
        return best
    }

    /** Fallback when the app exposes no scroll action: a slow (no-fling) swipe. */
    private fun swipe(forward: Boolean, w: Int, h: Int) {
        val x = w / 2f
        val path = Path().apply {
            if (forward) { moveTo(x, h * 0.80f); lineTo(x, h * 0.25f) } else { moveTo(x, h * 0.25f); lineTo(x, h * 0.80f) }
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 450))
            .build()
        svc.dispatchGesture(g, null, null)
    }

    companion object {
        private const val TAG = "InkLayer"

        /** Address-bar view ids of common browsers. */
        val BROWSER_URL_IDS = mapOf(
            "com.android.chrome" to listOf("com.android.chrome:id/url_bar"),
            "com.chrome.beta" to listOf("com.chrome.beta:id/url_bar"),
            "com.brave.browser" to listOf("com.brave.browser:id/url_bar"),
            "com.microsoft.emmx" to listOf("com.microsoft.emmx:id/url_bar"),
            "com.sec.android.app.sbrowser" to listOf(
                "com.sec.android.app.sbrowser:id/location_bar_edit_text",
                "com.sec.android.app.sbrowser:id/custom_tab_toolbar_url_bar_text",
            ),
            "org.mozilla.firefox" to listOf("org.mozilla.firefox:id/mozac_browser_toolbar_url_view"),
            "com.opera.browser" to listOf("com.opera.browser:id/url_field"),
            "com.duckduckgo.mobile.android" to listOf("com.duckduckgo.mobile.android:id/omnibarTextInput"),
        )

        /** Websites that give the same feed as a blocked app. */
        val APP_SITES = mapOf(
            "com.instagram.android" to listOf("instagram.com"),
            "com.instagram.lite" to listOf("instagram.com"),
            "com.facebook.katana" to listOf("facebook.com", "fb.com", "fb.watch"),
            "com.facebook.lite" to listOf("facebook.com", "fb.com", "fb.watch"),
            "com.snapchat.android" to listOf("snapchat.com"),
            "com.zhiliaoapp.musically" to listOf("tiktok.com"),
            "com.ss.android.ugc.trill" to listOf("tiktok.com"),
            "com.reddit.frontpage" to listOf("reddit.com", "redd.it"),
            "com.twitter.android" to listOf("x.com", "twitter.com"),
            "com.pinterest" to listOf("pinterest.com", "pin.it", "pinterest.co.in"),
            "tv.twitch.android.app" to listOf("twitch.tv"),
            "com.netflix.mediaclient" to listOf("netflix.com"),
            "com.amazon.avod.thirdpartyclient" to listOf("primevideo.com"),
            "in.startv.hotstar" to listOf("hotstar.com"),
            "com.jio.media.ondemand" to listOf("jiocinema.com"),
            "com.sonyliv" to listOf("sonyliv.com"),
            "com.graymatrix.did" to listOf("zee5.com"),
            "com.mxtech.videoplayer.ad" to listOf("mxplayer.in"),
            "com.moj.app" to listOf("mojapp.in"),
            "com.google.android.youtube" to listOf("youtube.com", "youtu.be"),
            "app.revanced.android.youtube" to listOf("youtube.com", "youtu.be"),
            "app.mihon" to listOf("mangadex.org"),
            "com.app.dream11Pro" to listOf("dream11.com"),
            "com.dream11.fantasy.cricket.football.kabaddi" to listOf("dream11.com"),
        )

        /** View ids that only exist while a short-form video player is on screen. */
        // reel_recycler verified on YouTube 2026-12-08. Patched builds (ReVanced) may keep the
        // original resource namespace or use their own package name, so try both.
        private val YT_REEL = listOf("reel_recycler", "reel_player_page_container", "reel_watch_player")
        private fun yt(pkg: String) =
            YT_REEL.flatMap { listOf("com.google.android.youtube:id/$it", "$pkg:id/$it") }.distinct()

        val SHORT_VIDEO_IDS = mapOf(
            "com.google.android.youtube" to yt("com.google.android.youtube"),
            "app.revanced.android.youtube" to yt("app.revanced.android.youtube"),
            "app.rvx.android.youtube" to yt("app.rvx.android.youtube"),
            "com.instagram.android" to listOf(
                "com.instagram.android:id/clips_viewer_view_pager",
                "com.instagram.android:id/clips_viewer_container",
                "com.instagram.android:id/root_clips_layout",
            ),
            "com.facebook.katana" to listOf(
                "com.facebook.katana:id/reels_viewer_container",
            ),
        )
    }
}
