package dev.awake

import androidx.core.content.edit
import android.annotation.SuppressLint
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.tan

// ===================== Schedules =====================

enum class TriggerKind(val label: String) {
    TIME("Time"), SUNRISE("Sunrise"), SUNSET("Sunset"),
    /** End only: when the falling-asleep check decides you've fallen asleep. */
    ASLEEP("Fell asleep"),
}

/** [minutes]: minutes after midnight for TIME, an offset (+/-) for sunrise and sunset. */
data class Trigger(val kind: TriggerKind, val minutes: Int = 0)

/** What a schedule changes while it's active; null = leave as set. */
data class Overrides(
    val keepOn: Boolean? = null,
    val faceMode: Boolean? = null,
    val asleepMode: Boolean? = null,
    val heldMode: Boolean? = null,
    val tiltMode: Boolean? = null,
    val rotation: RotationMode? = null,
) {
    val usesCamera get() = faceMode == true || asleepMode == true || rotation == RotationMode.FACE
}

data class Schedule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val start: Trigger = Trigger(TriggerKind.SUNSET),
    val end: Trigger = Trigger(TriggerKind.ASLEEP),
    /** Calendar.SUNDAY..SATURDAY (1..7) the schedule may start on. */
    val days: Set<Int> = (1..7).toSet(),
    val changes: Overrides = Overrides(),
) {
    /** Ends when you fall asleep, but nothing watches for that while it runs: it would last its full 16 hours. */
    fun cannotSeeSleep(s: Settings) = end.kind == TriggerKind.ASLEEP && !(changes.asleepMode ?: s.asleepMode)
    /** With Falling asleep on if it ends that way. */
    fun settled() = if (end.kind == TriggerKind.ASLEEP) copy(changes = changes.copy(asleepMode = true)) else this
}

object ScheduleJson {
    private fun trig(t: Trigger) = JSONObject().put("k", t.kind.name).put("m", t.minutes)
    private fun trigOf(o: JSONObject) = Trigger(
        TriggerKind.entries.firstOrNull { it.name == o.optString("k") } ?: TriggerKind.TIME, o.optInt("m"))

    private fun JSONObject.bool(k: String): Boolean? = if (has(k) && !isNull(k)) getBoolean(k) else null

    fun encode(list: List<Schedule>) = JSONArray().apply {
        list.forEach { s ->
            val c = s.changes
            put(JSONObject().put("id", s.id).put("name", s.name).put("on", s.enabled)
                .put("start", trig(s.start)).put("end", trig(s.end)).put("days", JSONArray(s.days.toList()))
                .put("c", JSONObject().put("keepOn", c.keepOn ?: JSONObject.NULL).put("face", c.faceMode ?: JSONObject.NULL)
                    .put("asleep", c.asleepMode ?: JSONObject.NULL).put("held", c.heldMode ?: JSONObject.NULL)
                    .put("tilt", c.tiltMode ?: JSONObject.NULL).put("rot", c.rotation?.name ?: JSONObject.NULL)))
        }
    }.toString()

    fun decode(json: String?): List<Schedule> = runCatching {
        val a = JSONArray(json ?: return emptyList())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val c = o.getJSONObject("c")
            val d = o.getJSONArray("days")
            Schedule(
                o.getString("id"), o.getString("name"), o.optBoolean("on", true),
                trigOf(o.getJSONObject("start")), trigOf(o.getJSONObject("end")),
                (0 until d.length()).map { d.getInt(it) }.toSet(),
                Overrides(c.bool("keepOn"), c.bool("face"), c.bool("asleep"), c.bool("held"), c.bool("tilt"),
                    if (c.isNull("rot")) null else RotationMode.entries.firstOrNull { it.name == c.getString("rot") }),
            )
        }
    }.getOrDefault(emptyList())
}

/** Works out which schedules are active right now. */
object Scheduler {
    /** Minutes after midnight of a trigger on the given day, or null for "fell asleep". */
    fun minutesOf(t: Trigger, day: Calendar, lat: Double?, lon: Double?): Int? = when (t.kind) {
        TriggerKind.TIME -> t.minutes
        TriggerKind.SUNRISE -> (Sun.times(day, lat, lon).first + t.minutes).mod(1440)
        TriggerKind.SUNSET -> (Sun.times(day, lat, lon).second + t.minutes).mod(1440)
        TriggerKind.ASLEEP -> null
    }

    /**
     * Active if it started (today, or yesterday when it runs past midnight) and hasn't ended yet.
     * "Fell asleep" ends it at the first sleep detected after it started, or after 16 hours at most.
     */
    fun isActive(s: Schedule, nowMs: Long, lat: Double?, lon: Double?, lastAsleepAt: Long): Boolean {
        if (!s.enabled) return false
        for (daysBack in 0..1) {
            val day = Calendar.getInstance().apply { timeInMillis = nowMs; add(Calendar.DAY_OF_YEAR, -daysBack) }
            if (day.get(Calendar.DAY_OF_WEEK) !in s.days) continue
            val startMin = minutesOf(s.start, day, lat, lon) ?: continue
            val startMs = day.atMinute(startMin)
            if (startMs > nowMs) continue
            val endMs = when (s.end.kind) {
                TriggerKind.ASLEEP -> if (lastAsleepAt >= startMs) lastAsleepAt else startMs + 16 * 3_600_000L
                else -> {
                    // Already past when it starts: the next day's, worked out for that day (the sun's time moves, by an
                    // hour when the clocks change overnight).
                    fun endOn(d: Calendar) = d.atMinute(minutesOf(s.end, d, lat, lon)!!)
                    endOn(day).let { if (it <= startMs) endOn((day.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }) else it }
                }
            }
            if (nowMs < endMs) return true
        }
        return false
    }

    private fun Calendar.atMinute(m: Int): Long = (clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, m / 60); set(Calendar.MINUTE, m % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun describe(t: Trigger): String = when (t.kind) {
        // As the phone shows times (10:00 PM or 22:00).
        TriggerKind.TIME -> java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.GregorianCalendar(2026, 0, 1, t.minutes / 60, t.minutes % 60).time)
        TriggerKind.SUNRISE, TriggerKind.SUNSET -> t.kind.label + when {
            t.minutes > 0 -> " + ${t.minutes} min"
            t.minutes < 0 -> " − ${-t.minutes} min"
            else -> ""
        }
        TriggerKind.ASLEEP -> "you fall asleep"
    }
}

/** Sunrise and sunset (NOAA's simple algorithm), in local minutes after midnight. */
object Sun {
    fun times(day: Calendar, lat: Double?, lon: Double?): Pair<Int, Int> {
        if (lat == null || lon == null) return 6 * 60 to 18 * 60 // no location yet: a reasonable guess
        val n = day.get(Calendar.DAY_OF_YEAR)
        // The offset at noon: clocks change in the small hours, so sunrise and sunset both have that day's new one,
        // even when it's still the old one at the time in [day].
        val noon = (day.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 12) }
        val tzHours = noon.timeZone.getOffset(noon.timeInMillis) / 3_600_000.0
        fun calc(rising: Boolean): Int {
            val lngHour = lon / 15
            val t = n + ((if (rising) 6 else 18) - lngHour) / 24
            val m = 0.9856 * t - 3.289
            var l = m + 1.916 * sin(m.rad) + 0.020 * sin(2 * m.rad) + 282.634
            l = l.mod(360.0)
            var ra = atan(0.91764 * tan(l.rad)).deg.mod(360.0)
            ra += floor(l / 90) * 90 - floor(ra / 90) * 90
            ra /= 15
            val sinDec = 0.39782 * sin(l.rad)
            val cosDec = cos(asin(sinDec))
            val cosH = (cos(90.833.rad) - sinDec * sin(lat.rad)) / (cosDec * cos(lat.rad))
            if (cosH > 1 || cosH < -1) return if (rising) 6 * 60 else 18 * 60 // polar day/night
            var h = if (rising) 360 - acos(cosH).deg else acos(cosH).deg
            h /= 15
            val localT = h + ra - 0.06571 * t - 6.622
            val ut = (localT - lngHour).mod(24.0)
            return (((ut + tzHours).mod(24.0)) * 60).toInt()
        }
        return calc(true) to calc(false)
    }

    private val Double.rad get() = this * PI / 180
    private val Double.deg get() = this * 180 / PI
}

// ===================== Going to sleep =====================

/**
 * When the screen dims and sleeps once nothing keeps it on. Awake can't turn the screen off itself: it lets go, and
 * Android's own timeout ([timeoutMs]) then starts over. So Awake lets go early enough for the dimmed seconds ([warnMs])
 * to be the last ones of that timeout. [from]: when the last reason ended, or the last touch since (elapsedRealtime).
 */
class SleepPlan(from: Long, timeoutMs: Long, warnMs: Long) {
    /** Held on until here: only when the timeout is too short for a last look and the warning. */
    val holdUntil = from + maxOf(0, warnMs + LOOK_MS - timeoutMs)
    val sleepAt = holdUntil + timeoutMs
    val dimAt = sleepAt - warnMs
    /** One more look for you, so the dimming only starts if it misses. */
    val lookAt = dimAt - LOOK_MS

    companion object { const val LOOK_MS = 3_000L }
}

// ===================== History log =====================

enum class LogKind { ON, OFF, WARN, ROTATE, APP, SLEEP, SCHEDULE, INFO }

/** [id]: for the History list only, so rows keep their place as entries arrive; not saved. */
data class LogEntry(val at: Long, val kind: LogKind, val text: String, val id: Long = logIds.getAndIncrement())

/**
 * Diagnostics: the detailed look-by-look lines (what the camera saw, how the phone was turned, what Awake decided).
 * They always go to Android's debug log, which is small and soon overwritten; with the setting on they are also kept
 * in files/diagnostics.txt, so a test away from the computer can be shared later ([share]) or read over USB
 * (adb shell run-as dev.awake cat files/diagnostics.txt). Two files of up to 1 MB: the older one is dropped.
 */
object Diag {
    @Volatile var on = false
        private set
    private var dir: java.io.File? = null
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    // Only used on the writer thread.
    private val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss.SSS", java.util.Locale.US)

    fun init(c: Context, enabled: Boolean) {
        dir = c.applicationContext.filesDir
        on = enabled
    }

    fun setOn(enabled: Boolean) {
        if (enabled) { on = true; d("Awake", "=== diagnostics on") } else { d("Awake", "=== diagnostics off"); on = false }
    }

    fun d(tag: String, msg: String) {
        android.util.Log.d(tag, msg)
        if (!on) return
        val d = dir ?: return
        val t = System.currentTimeMillis()
        writer.execute {
            runCatching {
                val f = java.io.File(d, "diagnostics.txt")
                if (f.length() > 1_000_000) f.renameTo(java.io.File(d, "diagnostics.old.txt"))
                f.appendText("${time.format(java.util.Date(t))} $tag: $msg\n")
            }
        }
    }

    /** Size of what's recorded, in KB. */
    fun sizeKb(): Long = dir?.let { (java.io.File(it, "diagnostics.txt").length() + java.io.File(it, "diagnostics.old.txt").length()) / 1024 } ?: 0

    fun clear() {
        writer.execute { dir?.let { java.io.File(it, "diagnostics.txt").delete(); java.io.File(it, "diagnostics.old.txt").delete() } }
    }

    /**
     * Opens Android's share sheet with one text file: [about], the history, then the recorded diagnostics (if any).
     * Main thread; the file is made on the writer thread, after everything already waiting to be written.
     * [failed] is called on the main thread if that doesn't work.
     */
    fun share(c: Context, about: String, failed: () -> Unit) {
        val history = EventLog.entries.value
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        writer.execute {
            val uri = runCatching {
                val folder = java.io.File(c.cacheDir, "share").apply { mkdirs() }
                val f = java.io.File(folder, "awake-log.txt")
                f.bufferedWriter().use { out ->
                    writeReport(out, about, history, listOf("diagnostics.old.txt", "diagnostics.txt").map { java.io.File(c.filesDir, it) })
                }
                androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".files", f)
            }.onFailure { android.util.Log.w("Awake", "making the log to share failed", it) }.getOrNull()
            main.post {
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(android.content.Intent.EXTRA_STREAM, uri)
                    .putExtra(android.content.Intent.EXTRA_SUBJECT, "Awake log")
                    .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                // The clip lets the share sheet itself read the file too, for its preview.
                send.clipData = uri?.let { android.content.ClipData.newRawUri("Awake log", it) }
                if (uri == null || runCatching { c.startActivity(android.content.Intent.createChooser(send, "Share Awake's log")) }.isFailure) failed()
            }
        }
    }

    /**
     * Copies [about] and the latest part of the log, to paste into a chat. All of it can be 2 MB, and Android refuses
     * to copy more than about 1 MB (at two bytes a letter). Main thread; [done] gets the size in KB there, or null if
     * it didn't work.
     */
    fun copyRecent(c: Context, about: String, done: (Int?) -> Unit) {
        val history = EventLog.entries.value
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        writer.execute {
            val text = runCatching {
                recentReport(about, history, listOf("diagnostics.old.txt", "diagnostics.txt").map { java.io.File(c.filesDir, it) })
            }.onFailure { android.util.Log.w("Awake", "making the log to copy failed", it) }.getOrNull()
            main.post {
                val copied = text != null && runCatching {
                    c.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("Awake log", text))
                }.isSuccess
                done(if (copied && text != null) (text.length + 1023) / 1024 else null)
            }
        }
    }

    /** The report of [writeReport] with only the latest whole lines of each part, together at most about [limit] letters. */
    internal fun recentReport(about: String, history: List<LogEntry>, files: List<java.io.File>, limit: Int = COPY_LIMIT): String {
        val full = java.io.StringWriter().also { writeReport(it, about, history, files) }.toString()
        val split = full.lastIndexOf("\n=== Diagnostics\n")
        val start = full.indexOf("=== History\n") + "=== History\n".length
        val recorded = full.substring(split + "\n=== Diagnostics\n".length)
        // Recorded diagnostics hold the history too, so its own list only gets a fifth, or whatever they leave free.
        val list = latest(full.substring(start, split), maxOf(limit / 5, limit - recorded.length))
        return full.substring(0, start) + list + "\n=== Diagnostics\n" + latest(recorded, limit - list.length)
    }

    /** The end of [text], from the start of a line. */
    private fun latest(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val line = text.indexOf('\n', text.length - limit - 1) + 1
        return "(older lines left out)\n" + text.substring(line)
    }

    private const val COPY_LIMIT = 100_000

    /** The history names the Google account you back up to: nobody you share a log with needs that. */
    private val EMAIL = Regex("""[^\s@]+@[^\s@]+""")
    internal fun withoutEmails(text: String) = text.replace(EMAIL, "(email)")

    /** Oldest first throughout, so it reads in the order things happened. [history] is newest first, as it's kept. */
    internal fun writeReport(out: java.io.Writer, about: String, history: List<LogEntry>, files: List<java.io.File>) {
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
        out.write("$about\n\n=== History\n")
        history.asReversed().forEach { out.write("${time.format(java.util.Date(it.at))} ${it.kind}: ${withoutEmails(it.text)}\n") }
        out.write("\n=== Diagnostics\n")
        val kept = files.filter { it.length() > 0 }
        if (kept.isEmpty()) out.write("(nothing recorded)\n")
        kept.forEach { f -> f.forEachLine { out.write(withoutEmails(it) + "\n") } }
    }
}

private val logIds = java.util.concurrent.atomic.AtomicLong()

/** "Why did my screen turn off?": the last few hundred decisions, kept across restarts. */
@android.annotation.SuppressLint("StaticFieldLeak") // holds only the application context
object EventLog {
    private const val MAX = 1000 // about a day of normal use
    val entries = MutableStateFlow<List<LogEntry>>(emptyList())
    private var context: Context? = null

    fun init(c: Context) {
        if (context != null) return
        context = c.applicationContext
        val json = c.getSharedPreferences("awake_log", Context.MODE_PRIVATE).getString("log", null)
        entries.value = runCatching {
            val a = JSONArray(json ?: "[]")
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                LogEntry(o.getLong("t"), LogKind.valueOf(o.getString("k")), o.getString("x"))
            }
        }.getOrDefault(emptyList())
    }

    // Saving the whole list is the costly part, so entries are saved in batches: 10 s after the last one, off the
    // main thread (and right away when the service stops).
    // One writer thread, so saves land in order and a clear can't be undone by an older save.
    private val saver = android.os.Handler(android.os.Looper.getMainLooper())
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val savePending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val saveSoon = Runnable { savePending.set(false); val list = entries.value; writer.execute { write(list) } }

    /** From any thread (Drive backups log from theirs): an entry added at the same moment isn't lost. */
    fun add(kind: LogKind, text: String) {
        val e = LogEntry(System.currentTimeMillis(), kind, text)
        entries.update { (listOf(e) + it).take(MAX) }
        if (Diag.on) Diag.d("History", text)
        // At most 10 s after the first unsaved entry (a steady trickle can't keep putting it off).
        if (savePending.compareAndSet(false, true)) saver.postDelayed(saveSoon, 10_000)
    }

    /** Save now (the service is stopping), and wait briefly for it. */
    fun flush() {
        saver.removeCallbacks(saveSoon); savePending.set(false)
        val list = entries.value
        runCatching { writer.submit { write(list) }.get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    // Written and waited for here, on the writer thread: apply() would leave the write for Android to finish on the
    // main thread when the service stops (and flush() wouldn't really wait for it).
    @SuppressLint("ApplySharedPref")
    private fun write(list: List<LogEntry>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("t", it.at).put("k", it.kind.name).put("x", it.text)) }
        context?.getSharedPreferences("awake_log", Context.MODE_PRIVATE)?.edit(commit = true) { putString("log", a.toString()) }
    }

    @SuppressLint("ApplySharedPref")
    fun clear() {
        saver.removeCallbacks(saveSoon); savePending.set(false)
        entries.value = emptyList()
        val c = context
        writer.execute { c?.getSharedPreferences("awake_log", Context.MODE_PRIVATE)?.edit(commit = true) { clear() } }
    }
}
