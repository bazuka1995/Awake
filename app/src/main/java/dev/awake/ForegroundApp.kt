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
    private var since = System.currentTimeMillis() - 60 * 60_000L // first poll: the last hour, to find the current app
    private val labels = HashMap<String, String>()

    var current: String? = null; private set
    private var currentAt = 0L

    private val allowed = Cached(5_000) {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val mode = if (android.os.Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        mode == AppOpsManager.MODE_ALLOWED
    }
    val permitted: Boolean get() = allowed.get()
    fun invalidate() = allowed.invalidate()

    fun poll(): String? {
        if (!permitted) { current = null; return null }
        val now = System.currentTimeMillis()
        // Events are stored a moment after their timestamp: look back a few seconds so one that landed late is
        // still seen, and keep the newest by time.
        val events = usm.queryEvents(since - 5_000, now)
        val e = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(e)
            // The invisible notification-button activity isn't "the app in front".
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED && e.className != NotifActionActivity::class.java.name &&
                e.timeStamp >= currentAt) { current = e.packageName; currentAt = e.timeStamp }
        }
        since = now
        return current
    }

    fun label(pkg: String): String = labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            val info = if (android.os.Build.VERSION.SDK_INT >= 33) pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                else @Suppress("DEPRECATION") pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }
}
