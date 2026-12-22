package dev.awake

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process

/**
 * Which app is in front, from Android's usage events (needs "Usage access").
 * Polled once a second by the service; each poll only reads the events since the last one.
 */
class ForegroundApp(private val context: Context) {
    private val usm = context.getSystemService(UsageStatsManager::class.java)
    /** Events up to here are read. 0: none yet (or reset), so the next poll looks back [lookBack] to find the app. */
    private var since = 0L
    private var lookBack = 60 * 60_000L // the first poll: the last hour
    private val labels = HashMap<String, String>()

    var current: String? = null; private set

    private val allowed = Cached(5_000) {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }
    val permitted: Boolean get() = allowed.get()
    fun invalidate() = allowed.invalidate()

    /** Each activity's last event: resumed or not, and when. */
    private val activities = HashMap<String, Pair<Boolean, Long>>()

    /** Apps on screen now, newest first: more than one in split screen. */
    var onScreen: List<String> = emptyList(); private set

    /**
     * The screen went off: polling stops until it's on and unlocked again, and the next poll shouldn't read the whole
     * night's events in one go. Every activity pauses now and logs a fresh resume when it shows again: on unlock, or
     * as the screen comes on for one shown over the lock screen ([screenOn]).
     */
    fun reset() {
        activities.clear()
        since = 0L
        lookBack = 10 * 60_000L
    }

    /**
     * The screen came on: the first poll, after unlocking, reads from here. An app shown over the lock screen (navigation,
     * a call) resumed just now and stays resumed through the unlock, however long that takes.
     */
    fun screenOn() {
        if (since == 0L) since = System.currentTimeMillis() - 5_000
    }

    fun poll(): String? {
        if (!permitted) { current = null; onScreen = emptyList(); return null }
        val now = System.currentTimeMillis()
        // The clock was set back: what was seen would all look newer than anything to come. Start afresh.
        if (since != 0L && now < since - 60_000) { activities.clear(); since = 0L }
        if (since == 0L) since = now - lookBack
        // Events are stored a moment after their timestamp: look back a few seconds so one that landed late is
        // still seen. Each activity keeps only its newest event.
        val events = usm.queryEvents(since - 5_000, now)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            // The invisible notification-button activity isn't "the app in front".
            if (e.className == NotifActionActivity::class.java.name) continue
            val resumed = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> true
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> false
                else -> continue
            }
            val key = e.packageName + "/" + e.className
            if (e.timeStamp >= (activities[key]?.second ?: 0L)) activities[key] = resumed to e.timeStamp
        }
        since = now
        // Forget activities that left a while ago.
        activities.entries.removeAll { !it.value.first && now - it.value.second > 10 * 60_000L }
        // The newest activity still resumed is in front. Tracking pauses (not just the newest resume) means a quick
        // flash of Recents that closes again hands back to the app still open underneath; in split screen both
        // apps stay resumed.
        onScreen = activities.entries.filter { it.value.first }.sortedByDescending { it.value.second }
            .map { it.key.substringBefore('/') }.distinct()
        onScreen.firstOrNull()?.let { current = it }
        return current
    }

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                else @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrElse { readable(pkg) }
    }
}

/**
 * A name for an app Android won't tell us about (hidden from Awake): the last useful part of its package,
 * e.g. "com.google.android.apps.nexuslauncher" → "Nexuslauncher".
 */
private fun readable(pkg: String): String {
    val generic = setOf("android", "app", "apps", "mobile", "client", "main", "free", "pro")
    val part = pkg.split('.').lastOrNull { it.length > 2 && it.lowercase() !in generic } ?: pkg
    return part.replaceFirstChar { it.uppercase() }
}
