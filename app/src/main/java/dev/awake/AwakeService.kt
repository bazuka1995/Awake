package dev.awake

import androidx.core.content.edit
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.service.quicksettings.TileService
import android.util.Log
import android.view.KeyEvent
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Runs while anything is on (and, by default, always, for the status notification).
 * Every second it decides whether the screen should be kept on and which way it should face, from:
 * the manual switch (with timer), charging, the app in front, the tilt and wobble of the phone,
 * and the last time the front camera saw your face.
 */
class AwakeService : LifecycleService() {

    companion object {
        private const val CH_LOW = "status_low"
        private const val CH_HIGH = "status_high"
        /** While Awake shows in the Essentials Island: its own channel, so you can switch just this one off in Android. */
        const val CH_ISLAND = "status_island"
        private const val NOTIF_ID = 1
        private const val ACTION_OFF = "dev.awake.OFF"
        private const val ACTION_KEEP = "dev.awake.KEEP"
        private const val ACTION_CAFFEINATE_OFF = "dev.awake.CAFFEINATE_OFF"
        private const val ACTION_ROTATE = "dev.awake.ROTATE"
        /** Notification timer buttons: the minutes follow, e.g. dev.awake.TIMER_30 (0 = no limit). */
        private const val ACTION_TIMER = "dev.awake.TIMER_"
        private const val TAG = "Awake"
        /** Until when (elapsedRealtime) to look every second and log the angles, for calibrating Follow face. */
        @Volatile var debugLooksUntil = 0L
        /** Below this the front camera can't make out a face, so don't bother opening it. */
        private const val DARK_LUX = 3f
        /** Darker than this with the proximity sensor covered: in a pocket or bag. */
        private const val POCKET_LUX = 10f
        /** Longest gap between Follow-face checks once the picture has been steady for a while. */
        private const val MAX_ROTATION_LOOK_SEC = 30
        /** The screen can go off this much later than worked out; past it, something else is keeping it on. */
        private const val WARN_OVERTIME_MS = 4_000L
        /** Lying this flat, face up, counts as put down after [FLAT_STILL_SEC] without movement: no hand is that level. */
        private const val FLAT_DEG = 4
        private const val FLAT_STILL_SEC = 5
        /** The phone this far from the way the screen faces: look before Android rotates. */
        private const val EARLY_LOOK_DEG = 25f
        /** Your head this far from upright (by gravity) counts as turned with the phone. */
        private const val HEAD_TURNED_DEG = 40f
        /** Trust the last face direction this long without seeing the face again (e.g. a dark room). */
        private const val HEAD_MEMORY_MS = 10 * 60_000L
        /** A new face direction only counts if the phone was turned within this long. */
        private const val TURN_WINDOW_MS = 20_000L
        /** Heat protection: battery temperatures (°C) for warm, hot and very hot. */
        private val HEAT_C = floatArrayOf(40f, 43f, 46f)
        private val EYES_CLOSED_SECONDS = Regex("""Eyes closed \d+s""")
        private val HEAT_WORDS = listOf("normal", "warm", "hot", "very hot")
        /** Reasons that all mean "you're using it": one taking over from another isn't logged. */
        private val PRESENCE = setOf("Looking", "Touching", "Dark, in hand", "You looked")

        /** The inner (large) screen is showing. */
        fun isUnfolded(context: Context) = context.resources.configuration.smallestScreenWidthDp >= 600

        /** The default rotation for the screen in use: the inner screen can have its own. */
        fun defaultRotation(context: Context, s: Settings = SettingsStore.value): RotationMode =
            s.unfoldedRotation?.takeIf { isUnfolded(context) } ?: s.rotation

        /** Tile, widget and notification: the next mode for the screen in use. */
        fun cycleDefaultRotation(context: Context) {
            val inner = isUnfolded(context)
            SettingsStore.update {
                if (inner && it.unfoldedRotation != null) it.copy(unfoldedRotation = it.unfoldedRotation.next())
                else it.copy(rotation = it.rotation.next())
            }
        }

        private fun RotationMode.next() = RotationMode.entries[(ordinal + 1) % RotationMode.entries.size]

        /**
         * Starts the service if something needs it; it stops itself when nothing does. False if Android refused to
         * start it (from the background on Android 12+, without Unrestricted battery); the app or a tile starts it later.
         */
        fun sync(context: Context): Boolean {
            if (!SettingsStore.value.needsService) return true
            return try {
                ContextCompat.startForegroundService(context, Intent(context, AwakeService::class.java))
                true
            } catch (e: Exception) {
                false
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var screen: ScreenController
    private lateinit var tilt: TiltWatcher
    private lateinit var face: FaceWatcher
    private lateinit var apps: ForegroundApp

    private var settings = Settings()
    private var screenOn = true
    private var charging = false
    private var lastFaceAt = 0L
    private var lastLookAt = 0L
    private var lastTooDarkAt = 0L
    /** The last look found nobody: while a sighting is still running, retry quickly. */
    private var lastLookMissed = false
    private var lastFgRetryAt = 0L
    /** A sighting keeps "Looking" until then; its length is fixed when it happens (cooling down can't cut it short). */
    private var faceSeenUntil = 0L
    private var lastFaceWall = 0L
    private var lastBrightness: Int? = null
    private var lastReasons: List<String>? = null
    private var eyesOpen: Boolean? = null
    private var headAngle: Int? = null
    private var headSeenAt = 0L
    /** When a look last showed your eyes the way [headAngle] says (Follow face holds the screen only after one since the last turn). */
    private var headConfirmedAt = 0L
    /** Follow-face checks in a row that found the head pointing the same way. */
    private var steadyLooks = 0
    private var lastDownEdge: Int? = null
    /** A different direction the face seemed to point; it needs a second matching check (and the phone turned) to count. */
    private var pendingHead: Int? = null
    private var pendingCount = 0
    /** When [pendingHead] was first seen, and how many matching checks it needs. */
    private var pendingSince = 0L
    private var pendingNeeded = 2
    /** Presence looks in a row that found nobody (they back off while another app holds the screen on). */
    private var missedLooks = 0
    /** When Awake last stopped holding the screen (reasons and warning gone). */
    private var releasedAt = 0L
    /** The last look got no picture at all (camera busy or not allowed): don't retry for a while. */
    private var lastNoFramesAt = 0L
    /**
     * No-picture looks in a row: the wait before the next try doubles, 15 s up to a minute. The screen coming on, or
     * another app letting go of a camera ([cameraFreed]), tries again at once.
     */
    private var noFramesStreak = 0
    private fun noFramesWaitMs() = 15_000L shl (noFramesStreak - 1).coerceIn(0, 2)
    /** A camera came free (a video call ended): after a look that got no picture, look again now instead of waiting. */
    private val cameraFreed = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            // Awake closing the camera after its own look lands here too, just after the result: that one doesn't count.
            if (lastNoFramesAt > 0 && SystemClock.elapsedRealtime() - lastNoFramesAt > 2_000) {
                lastNoFramesAt = 0; noFramesStreak = 0; lastLookAt = 0
            }
        }
    }
    /** When the screen last came on: the sensors need a moment before a look can know it's dark or upright. */
    private var screenOnAt = 0L
    /** The light sensor says it's too dark for the camera (with a little hysteresis, see evaluate). */
    private var luxDarkState = false
    private var lastClosedAt = 0L
    private var fgRetryDelay = 10_000L
    /** Upright enough for gravity to say which way is down, with a little hysteresis at the edges. */
    private var uprightBand = false
    /** You changed rotation yourself: Awake leaves it alone until then. */
    private var rotationHandsOffUntil = 0L
    private var pocketSince = 0L
    private var wasPocketed = false
    private var wasGravityRules = false
    private var lastUnfolded: Boolean? = null
    private var fgTypes = -1
    private var cameraNote: String? = null
    private var lastNotif: NotifContent? = null
    private var lastNotifKey: Any? = null

    // Warn before sleeping: dimmed until the screen goes off, expected at [warnUntil].
    private var wasAwake = false
    private var warnUntil = 0L
    /** The last reason to stay on ended (0: there is one): the phone's own timeout runs from here, or your last touch. */
    private var letGoAt = 0L
    /** Before dimming, one more look: due by this time. */
    private var preCheckUntil = 0L
    private var lastTouchAt = 0L
    /** Seeing you during a warning keeps the screen on this long, even with Eye presence off. */
    private var lookedUntil = 0L
    // Falling asleep.
    private var eyesClosedSince = 0L
    /** Closed-eye checks in a row while holding the phone; the countdown starts at the second (a blink can't start it). */
    private var closedStreak = 0
    private var firstClosedAt = 0L
    /** Held in a hand right now (not resting on a table or bedside), from the last evaluate. */
    private var inHand = false
    /** After pausing for sleep: keep nothing on until the screen goes off or you touch it. */
    private var asleepHold = false
    private var lastAsleepAt = 0L
    // Battery.
    private var batteryLevel: Int? = null
    private var batteryTemp: Float? = null
    private var guardReason: String? = null
    // Heat protection: 0 normal, 1 warm (fewer checks), 2 hot (no camera), 3 very hot (screen left to sleep too).
    private var heatLevel = 0
    private var thermalStatus = 0
    private val recentLooks = ArrayDeque<Long>()
    private var awakeSince = 0L
    private var chargingSince = 0L
    // Camera use today.
    private var lookStartedAt = 0L
    private var looksToday = 0
    private var cameraMsToday = 0L
    private var nextMidnight = 0L
    // Cached so evaluate() doesn't ask other processes every second.
    private var screenTimeoutMs = 30_000L
    private var keyguardLocked = false
    private val keyguard by lazy { getSystemService(android.app.KeyguardManager::class.java) }
    private val timeoutObserver = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { readScreenTimeout() }
    }
    // Active schedules, worked out once a minute (see evaluate).
    private var schedulesActive: List<Schedule> = emptyList()
    private var schedulesMinute = -1L
    private var schedulesFor: Settings? = null
    private var schedulesAsleepAt = -1L
    // For the history log.
    private var activeScheduleIds: Set<String> = emptySet()
    private var schedulesSeen = false
    private var lastEvalPkg: String? = null
    private var faceModeWasOn = false
    private var lastChosenRotation: List<Any?>? = null
    private var lastOrientation: Int? = null
    /** The rotation state last written to the diagnostics, so only changes are. */
    private var lastRotationDiag = ""
    private var lastRulePkg: String? = null
    private var lastStateKey: Any? = null
    private var lastWidgetKey: Any? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (screenOn) EventLog.add(LogKind.OFF, "Screen turned off" + if (lastReasons.isNullOrEmpty()) lastOffWhy else "")
                    screenOn = false; face.cancel(); lookStartedAt = 0; endWarning(); asleepHold = false; eyesClosedSince = 0; letGoAt = 0; lookedUntil = 0
                    apps.reset()
                    preCheckUntil = 0
                    // You turned the screen off: Caffeinate (and its timer) ends with it, if you want that.
                    val s = SettingsStore.value
                    if (s.keepOn && s.caffeinateOffWithScreen) {
                        EventLog.add(LogKind.OFF, "Caffeinate off: screen turned off")
                        SettingsStore.update { it.copy(keepOn = false, timerEndsAt = 0) }
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    keyguardLocked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
                    if (!screenOn) {
                        EventLog.add(LogKind.INFO, "Screen turned on"); lastOffWhy = ""; missedLooks = 0
                        screenOnAt = SystemClock.elapsedRealtime()
                        // Whatever held the camera (a call) may be done by now: the first look goes at once.
                        lastNoFramesAt = 0; noFramesStreak = 0
                        apps.screenOn()
                        Island.forget() // the pills go again, in case the Island lost them meanwhile
                    }
                    screenOn = true; lastLookAt = 0; lastTouchAt = SystemClock.elapsedRealtime()
                    // Back to a tick a second right away (the screen-off tick may be up to 15 s away).
                    handler.removeCallbacks(tick); handler.post(tick)
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val before = Triple(charging, batteryLevel, batteryTemp)
                    val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (plugged && !charging) chargingSince = SystemClock.elapsedRealtime()
                    charging = plugged
                    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (level >= 0 && scale > 0) batteryLevel = level * 100 / scale
                    i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
                        ?.let { batteryTemp = it / 10f }
                    // It also fires for voltage-only changes, often while charging: only re-decide when something used changed.
                    val tempMoved = before.third == null || batteryTemp == null || kotlin.math.abs(batteryTemp!! - before.third!!) >= 0.5f
                    if (before.first == charging && before.second == batteryLevel && !tempMoved) return
                }
            }
            evaluate()
        }
    }

    /** Why the last keep-on ended, added to "Screen turned off" in the log. */
    private var lastOffWhy = ""

    private val tick = object : Runnable {
        override fun run() {
            evaluate()
            // Screen off: almost nothing to decide (it wakes everything again via SCREEN_ON), so tick rarely.
            handler.postDelayed(this, if (screenOn) 1000L else 15_000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        settings = SettingsStore.value
        screen = ScreenController(this)
        tilt = TiltWatcher(this)
        face = FaceWatcher(this, ::onFace)
        apps = ForegroundApp(this)
        screen.onTouch = ::onUserTouch
        screen.onUserRotation = ::onUserRotation
        lastAsleepAt = getSharedPreferences("awake_state", MODE_PRIVATE).getLong("lastAsleepAt", 0)
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        keyguardLocked = getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked
        readScreenTimeout()
        contentResolver.registerContentObserver(SysSettings.System.getUriFor(SysSettings.System.SCREEN_OFF_TIMEOUT), false, timeoutObserver)
        if (Build.VERSION.SDK_INT >= 29) getSystemService(PowerManager::class.java).let { pm ->
            thermalStatus = pm.currentThermalStatus
            pm.addThermalStatusListener(mainExecutor, thermalListener)
        }
        createChannel()
        goForeground()
        if (fgRefused) return // stopping: onDestroy undoes the little set up so far
        // A fold or unfold is a change from this, not the first configuration change of any kind.
        lastUnfolded = unfolded
        getSystemService(android.hardware.camera2.CameraManager::class.java).registerAvailabilityCallback(cameraFreed, handler)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        // Island taps in the bridge's open mode come as a broadcast to no app in particular, which Android only delivers
        // to receivers registered while running (not to the manifest one). Checked for Awake's secret like any tap.
        ContextCompat.registerReceiver(this, islandTaps, IntentFilter(Island.TAPPED), ContextCompat.RECEIVER_EXPORTED)

        lifecycleScope.launch {
            SettingsStore.flow.collect { s ->
                val cameraChanged = wantsCamera(s) != wantsCamera(settings)
                // You turned Caffeinate on (after a fell-asleep pause): that's you, awake and asking for it.
                if (s.keepOn && !settings.keepOn) asleepHold = false
                if (settings.islandEnabled && !s.islandEnabled) Island.remove(this@AwakeService)
                settings = s
                if (!s.needsService) { stopSelf(); return@collect }
                if (cameraChanged) goForeground()
                evaluate()
            }
        }
        handler.post(tick)
    }

    private val islandTaps = IslandTapReceiver()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Refused the foreground: don't come back by itself (the app, a tile or the next boot starts it again).
        if (fgRefused) { stopSelf(); return START_NOT_STICKY }
        when (intent?.action) {
            ACTION_OFF -> SettingsStore.update { it.allOff() }
            ACTION_KEEP -> SettingsStore.toggleKeepOn()
            ACTION_ROTATE -> cycleRotation()
            ACTION_CAFFEINATE_OFF -> if (SettingsStore.value.keepOn) SettingsStore.setKeepOn(false)
            else -> intent?.action?.takeIf { it.startsWith(ACTION_TIMER) }?.removePrefix(ACTION_TIMER)?.toIntOrNull()
                ?.let { SettingsStore.setTimer(it) }
        }
        if (!SettingsStore.value.needsService) {
            stopSelf()
            return START_NOT_STICKY
        }
        // Started from the app, a tile or the notification: permissions may have just changed, read them afresh.
        cameraAllowed.invalidate(); apps.invalidate(); screen.invalidatePermissions()
        fgRetryDelay = 10_000L
        lastNoFramesAt = 0; noFramesStreak = 0 // opening Awake is what lets the camera work after a restart: try again now
        goForeground()
        if (::tilt.isInitialized) evaluate()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        EventLog.flush()
        runCatching { unregisterReceiver(receiver) }
        runCatching { unregisterReceiver(islandTaps) }
        runCatching { getSystemService(android.hardware.camera2.CameraManager::class.java).unregisterAvailabilityCallback(cameraFreed) }
        contentResolver.unregisterContentObserver(timeoutObserver)
        if (Build.VERSION.SDK_INT >= 29) runCatching { getSystemService(PowerManager::class.java).removeThermalStatusListener(thermalListener) }
        tilt.stop()
        face.shutdown()
        screen.release()
        StatusStore.flow.value = Status(running = false)
        Island.remove(this)
        val app = applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { AwakeWidget.refresh(app) }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (unfolded != lastUnfolded) { lastUnfolded = unfolded; screen.ignoreRotationChangesUntil = SystemClock.elapsedRealtime() + 3_000 }
        evaluate()
    }

    /** The big inner screen is in use. */
    private val unfolded get() = isUnfolded(this)

    /** A touch anywhere: you're there, so stop any warning and any "fell asleep" hold. */
    private fun onUserTouch() {
        lastTouchAt = SystemClock.elapsedRealtime()
        if (warnUntil > 0) { EventLog.add(LogKind.WARN, "Warning cancelled: screen touched") }
        endWarning()
        preCheckUntil = 0
        asleepHold = false
        // A touch means you're awake: a closed-eye countdown starts again from scratch.
        eyesClosedSince = 0; closedStreak = 0
        missedLooks = 0
    }

    /**
     * A face check saw your head pointing [h]. Follow face only switches to a new direction when two checks agree
     * and the phone was actually turned recently: one odd reading while you hold it still can't flip the screen.
     */
    private fun updateHead(h: Int, sure: Boolean, now: Long) {
        Diag.d(TAG, "head look: face $h° sure=$sure, eyes were $headAngle, pending $pendingHead x$pendingCount, phone edge ${tilt.downEdge}, turned ${now - tilt.lastTurnAt} ms ago")
        // Head tilted about halfway between two directions: the face counts as seen, but says nothing about rotation.
        if (!sure) {
            Diag.d(TAG, "face direction unclear (tilted ~45°): ignored for rotation")
            // Nothing new to follow: back off like a steady look, unless a turn is being confirmed right now.
            if (pendingHead == null && now - tilt.lastTurnAt >= TURN_WINDOW_MS) steadyLooks++
            return
        }
        // Phone upright and gravity says otherwise: gravity is the more reliable of the two, unless you chose to let
        // the camera win (reading lying on your side), and then it needs one more matching check than usual.
        val gravity = uprightGravityAngle()
        val disagrees = gravity != null && h != gravity
        if (disagrees && !settings.faceBeatsGravity) {
            pendingHead = null; pendingCount = 0; steadyLooks++
            Diag.d(TAG, "face says $h, gravity says $gravity: going with gravity")
            return
        }
        headSeenAt = now
        val current = headAngle
        when {
            current == null && pendingHead == null && h == tilt.downEdge?.times(90) -> { headAngle = h; steadyLooks = 0; headConfirmedAt = now }
            h == current -> { pendingHead = null; pendingCount = 0; steadyLooks++; headConfirmedAt = now }
            else -> {
                if (h == pendingHead) pendingCount++ else { pendingHead = h; pendingCount = 1; pendingSince = now }
                // Turned shortly before this direction was first seen: a confirming look that lands later still counts.
                val turned = tilt.lastTurnAt >= pendingSince - TURN_WINDOW_MS && now - pendingSince < 60_000
                val needed = settings.rotationConfirmLooks.coerceIn(1, 4) + if (disagrees) 1 else 0
                pendingNeeded = needed
                if (pendingCount >= needed && (turned || current == null)) {
                    headAngle = h; pendingHead = null; pendingCount = 0; steadyLooks = 0; headConfirmedAt = now
                } else if (pendingCount >= needed) {
                    Diag.d(TAG, "face says $h but the phone hasn't turned: staying at $current")
                    steadyLooks++ // stays pending (a turn can still confirm it) but checks at the normal pace again
                }
            }
        }
    }

    /** How long a sighting keeps "Looking": the grace time, or long enough to reach the next look (twice as far apart while warm). */
    private fun graceMsNow(): Long = settings.faceHoldSec(warm = heatLevel == 1) * 1000L

    /** Which way is down when the phone is upright enough for gravity to say (null lying flat, e.g. held above you). */
    private fun uprightGravityAngle(): Int? {
        val t = tilt.tilt ?: run { uprightBand = false; return null }
        // Enter at 40–140°, leave outside 30–150°: a phone held right at the edge doesn't flip back and forth.
        uprightBand = if (uprightBand) t in 30..150 else t in 40..140
        return if (uprightBand) tilt.downEdge?.times(90) else null
    }

    /** Follow face's "Swap landscape sides" fixes the camera's direction only: gravity's is already right. */
    private fun cameraToScreen(h: Int) = if (settings.swapSides && h % 180 == 90) (h + 180) % 360 else h

    /** The latest look showed your head turned with the phone (lying down): hold the screen through the turn. */
    private var headWithPhone = false
    /** An early look has been asked for during this turn. */
    private var earlyLooked = false

    private fun displayRotation(): Int? = getSystemService(android.hardware.display.DisplayManager::class.java)
        .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation

    /** Signed difference a − b in degrees, in −180..180. */
    private fun angleBetween(a: Float, b: Float) = ((a - b) % 360 + 540) % 360 - 180

    /**
     * Is your head upright, or turned with the phone? The phone's turn (gravity) minus your face's direction and tilt in
     * the picture is your head's own tilt from upright: near 0 sitting up whichever way you hold the phone, near the
     * phone's turn when you lie down with it (measured 16 Dec: sitting within ±10°, 26° mid-way through a quick turn;
     * lying 85–90°).
     */
    private fun checkHeadWithPhone(r: FaceResult, now: Long) {
        // The face directions are swapped there: not calibrated (and an earlier "turned with the phone" mustn't stay).
        if (settings.swapSides) { headWithPhone = false; return }
        val turn = tilt.turnAngle ?: return // flat or face down: gravity says nothing about the turn
        val head = kotlin.math.abs(angleBetween(turn, r.headAngle + r.roll))
        val seen = cameraToScreen(r.headAngle)
        if (head > HEAD_TURNED_DEG && r.headSure) {
            if (headAngle == null && HeadRules.oneLookIsEnough(seen)) headAngle = seen
            if (seen == headAngle) {
                if (!headWithPhone) EventLog.add(LogKind.ROTATE, "Your head is turned with the phone (${head.toInt()}°): holding the screen")
                headWithPhone = true
                headConfirmedAt = now
            }
        } else if (head < HEAD_TURNED_DEG - 15) {
            headWithPhone = false
        }
    }

    /** Displays whose natural (rotation 0) orientation is landscape, e.g. tablets: portrait is rotation 270 there. */
    private fun naturalLandscape(): Boolean {
        val rot = getSystemService(android.hardware.display.DisplayManager::class.java)
            .getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: return false
        val land = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        return (rot == Surface.ROTATION_0 || rot == Surface.ROTATION_180) == land
    }

    /** You changed rotation yourself (Quick Settings, or the rotate button): leave it to you for a while. */
    private fun onUserRotation() {
        val min = settings.rotationPauseMin
        rotationHandsOffUntil = SystemClock.elapsedRealtime() + min * 60_000L
        screen.releaseToUser()
        EventLog.add(LogKind.ROTATE, "You changed rotation yourself: leaving it to you for $min min")
        evaluate()
    }

    @get:androidx.annotation.RequiresApi(29)
    private val thermalListener by lazy { PowerManager.OnThermalStatusChangedListener { thermalStatus = it } }

    /**
     * Heat protection (always on): Android's own thermal status and the battery temperature pick a level. Going up is
     * immediate; coming down waits until it's ~2° cooler, so it doesn't bounce. Each change is logged with what was
     * probably warming the phone.
     */
    private fun updateHeat(now: Long, caffeinated: Boolean) {
        while (recentLooks.isNotEmpty() && now - recentLooks.first() > 10 * 60_000L) recentLooks.removeFirst()
        val temp = batteryTemp
        fun levelFor(margin: Float): Int {
            val byTemp = if (temp == null) 0 else HEAT_C.count { temp >= it - margin }
            val byThermal = when {
                thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL -> 3
                thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> 2
                thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> 1
                else -> 0
            }
            return maxOf(byTemp, byThermal)
        }
        val up = levelFor(0f)
        val level = if (up >= heatLevel) up else maxOf(up, levelFor(2f).coerceAtMost(heatLevel))
        if (level == heatLevel) return
        val tempText = temp?.let { " (${it.toInt()}°C)" } ?: ""
        if (level < heatLevel && level == 0) {
            EventLog.add(LogKind.INFO, "Phone cooled down$tempText: back to normal")
        } else {
            val action = when (level) {
                1 -> "checking the camera half as often"
                2 -> "camera checks paused"
                else -> "camera paused and the screen left to sleep" + if (caffeinated) " (except Caffeinate)" else ""
            }
            val causes = buildList {
                if (charging) add("charging" + if (chargingSince > 0) " for ${(now - chargingSince) / 60_000} min" else "")
                if (recentLooks.size >= 20) add("${recentLooks.size} camera checks in the last 10 min")
                if (awakeSince > 0 && now - awakeSince > 15 * 60_000L) add("screen kept on for ${(now - awakeSince) / 60_000} min")
                if (caffeinated) add("Caffeinate is on")
            }
            EventLog.add(LogKind.WARN, "Phone is ${HEAT_WORDS[level]}$tempText: $action. " +
                if (causes.isEmpty()) "Not from Awake: probably another app, the sun or a case" else "Likely: " + causes.joinToString())
        }
        heatLevel = level
    }

    private fun endWarning() {
        warnUntil = 0
        screen.setDim(false)
    }

    /** Notification button: next rotation mode, for the app in front if it has a rule, else the default. */
    private fun cycleRotation() {
        val s = SettingsStore.value
        val pkg = lastEvalPkg // null on the lock screen: the default is what applies there
        val rule = if (s.appRulesOn && pkg != null) s.ruleFor(pkg) else null
        if (rule == null || pkg == null) { cycleDefaultRotation(this); return }
        val next = (rule.rotation ?: defaultRotation(this, s)).next()
        val preset = s.presets.firstOrNull { pkg in it.apps }
        when {
            pkg in s.appRules -> SettingsStore.setRule(pkg, rule.copy(rotation = next))
            preset != null -> SettingsStore.setPreset(preset.copy(rule = preset.rule.copy(rotation = next)))
        }
    }

    private val cameraAllowed = Cached(5_000) {
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }
    private val hasCameraPermission get() = cameraAllowed.get()

    /**
     * The camera is wanted: a face feature, or Dim first's look before dimming. Once the service holds the camera type
     * it keeps it (it costs nothing until a look): Android 14+ may not give it back while Awake is in the background,
     * e.g. when Eye presence is switched on again from a tile, the Island or an automation.
     */
    private fun wantsCamera(s: Settings) = s.needsCamera || s.warnBeforeSleep ||
        (Build.VERSION.SDK_INT >= 34 && fgTypes > 0 && fgTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0)

    /** Android wouldn't let the service into the foreground (e.g. restarted in the background): stop instead of crashing. */
    private var fgRefused = false

    private fun refuseForeground(e: Exception) {
        Log.w(TAG, "Couldn't enter the foreground", e)
        EventLog.add(LogKind.WARN, "Android didn't let Awake start in the background: open Awake to start it again")
        fgRefused = true
        stopSelf()
    }

    /** (Re)enters the foreground, including the camera type only when the camera is needed and allowed. */
    private fun goForeground() {
        // Read fresh here (not the 5 s cache): this runs right after the permission is granted.
        val wantCamera = wantsCamera(settings) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        // Built only when it's posted (most calls find nothing to change).
        fun n() = buildNotification(lastNotif ?: NotifContent("Awake", "Starting…", "", false, R.drawable.ic_awake))
        if (Build.VERSION.SDK_INT < 34) {
            if (fgTypes == -1) try { startForeground(NOTIF_ID, n()) } catch (e: Exception) { refuseForeground(e); return }
            fgTypes = 0
            return
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (wantCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (types == fgTypes) return
        val n = n()
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, n, types)
            fgTypes = types
            cameraNote = null
        } catch (e: Exception) {
            // Android 14+ only lets the camera be used from here if the app was open when it started. Already in the
            // foreground without it: nothing changed, so don't post the notification again.
            if (fgTypes != ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) try {
                ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } catch (e2: Exception) { refuseForeground(e2); return }
            fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (wantCamera) cameraNote = "Open the Awake app once to let it use the camera."
        }
    }

    private val cameraUsable
        get() = hasCameraPermission &&
            (Build.VERSION.SDK_INT < 34 || fgTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0)

    private fun onFace(r: FaceResult) {
        if (Diag.on || SystemClock.elapsedRealtime() < debugLooksUntil) Diag.d(TAG, "calib: phone turn ${tilt.turnAngle?.toInt()}° tilt ${tilt.tilt}° edge ${tilt.downEdge}, " +
            (if (r.found) "face +${r.headAngle}° roll ${r.roll.toInt()}°" else "no face") + ", screen rotation ${getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation}")
        val now = SystemClock.elapsedRealtime()
        if (lookStartedAt > 0) {
            looksToday++
            cameraMsToday += now - lookStartedAt
            lookStartedAt = 0
        }
        // No picture at all: the camera is busy (a video call, face unlock) or not allowed from the background. That's
        // not darkness and not "nobody there": say so, and try again later.
        if (r.noFrames) {
            lastNoFramesAt = now
            noFramesStreak++
            cameraNote = r.error ?: ("Couldn't open the camera: another app may be using it" +
                if (Build.VERSION.SDK_INT < 34) " (or open Awake once after a restart)" else "")
            evaluate()
            return
        }
        cameraNote = null // a look came back: the camera works again
        lastNoFramesAt = 0; noFramesStreak = 0
        // "Missed" = this look didn't renew the sighting (nobody, or eyes shut when they must be open): retry soon.
        lastLookMissed = !(r.found && (r.eyesOpen || !settings.requireEyesOpen))
        if (lastLookMissed) missedLooks++ else missedLooks = 0
        // Falling asleep: time how long the eyes stay shut. Not seeing the face (phone fell over) keeps the count going.
        if (r.found) {
            // Only a look that really saw the eyes says you're awake (a plain look calls every face "open").
            if (r.eyesOpen && r.eyesChecked) { eyesClosedSince = 0; closedStreak = 0; asleepHold = false }
            else if (r.eyesChecked && eyesClosedSince == 0L) {
                // Only while holding the phone: eyes closed with it on the bedside (listening to music) doesn't count.
                if (inHand) {
                    // A closed reading long after the last one (looks paused in the dark, by heat...) starts a new streak.
                    val stale = now - lastClosedAt > settings.faceIntervalSec * 4_000L + 10_000L
                    if (closedStreak == 0 || stale) { closedStreak = 0; firstClosedAt = now }
                    lastClosedAt = now
                    if (++closedStreak >= 2) eyesClosedSince = firstClosedAt
                } else closedStreak = 0
            }
        } else if (eyesClosedSince == 0L) {
            closedStreak = 0 // not seen: a single closed-eye check before this doesn't carry on
        }
        // Still there after a warning was cancelled by a look: keep it going.
        if (r.found && (r.eyesOpen || !settings.requireEyesOpen) && now < lookedUntil) lookedUntil = now + maxOf(graceMsNow(), 10_000L)
        // The look before dimming saw you: stay on, and keep checking while you keep looking.
        if (r.found && (r.eyesOpen || !settings.requireEyesOpen) && preCheckUntil > 0) lookedUntil = now + maxOf(graceMsNow(), 10_000L)
        if (r.found && (r.eyesOpen || !settings.requireEyesOpen) && warnUntil > 0) {
            EventLog.add(LogKind.WARN, "Warning cancelled: saw you looking")
            lookedUntil = now + maxOf(graceMsNow(), 10_000L)
            endWarning()
        }
        if (r.found) {
            eyesOpen = r.eyesOpen
            // Only while Follow face is in effect (it starts fresh whenever it comes back into effect).
            if (faceModeWasOn) {
                val seen = cameraToScreen(r.headAngle)
                val gravity = uprightGravityAngle()
                if (HeadRules.isImpossible(seen, gravity)) {
                    Diag.d(TAG, "face says $seen, phone upright at $gravity: upside down can't be right, ignored for rotation")
                    if (pendingHead == null && now - tilt.lastTurnAt >= TURN_WINDOW_MS) steadyLooks++ // like an unclear look
                } else {
                    updateHead(seen, r.headSure, now)
                    checkHeadWithPhone(r, now)
                }
            }
            if (r.eyesOpen || !settings.requireEyesOpen) { lastFaceAt = now; lastFaceWall = System.currentTimeMillis(); faceSeenUntil = now + graceMsNow() }
            lastTooDarkAt = 0
        } else {
            eyesOpen = null
            // Nobody there: nothing new to follow, so check less often too (turning the phone still checks at once).
            steadyLooks++
            lastTooDarkAt = if (r.tooDark) now else 0
        }
        lastBrightness = r.brightness
        evaluate()
    }

    private fun evaluate() {
        val base = settings
        if (!base.needsService) return
        val now = SystemClock.elapsedRealtime()
        val wallNow = System.currentTimeMillis()

        if (base.keepOn && base.timerEndsAt > 0 && wallNow >= base.timerEndsAt) {
            EventLog.add(LogKind.OFF, "Caffeinate timer finished")
            SettingsStore.update { it.copy(keepOn = false, timerEndsAt = 0) }
            return
        }

        // Schedules: what's active now changes the settings on top of yours. Starts and ends fall on whole minutes, so
        // the answer only changes with the minute, the settings or a fell-asleep (no calendar and sun maths every second).
        val activeSchedules = if (!base.schedulesOn) emptyList() else {
            val minute = wallNow / 60_000
            if (minute != schedulesMinute || base !== schedulesFor || lastAsleepAt != schedulesAsleepAt) {
                schedulesActive = base.schedules.filter { Scheduler.isActive(it, wallNow, base.lat, base.lon, lastAsleepAt) }
                schedulesMinute = minute; schedulesFor = base; schedulesAsleepAt = lastAsleepAt
            }
            schedulesActive
        }
        val ids = activeSchedules.map { it.id }.toSet()
        if (ids != activeScheduleIds) {
            activeSchedules.filter { it.id !in activeScheduleIds }.forEach { EventLog.add(LogKind.SCHEDULE, "Schedule \"${it.name}\" " + if (schedulesSeen) "started" else "is on") }
            base.schedules.filter { it.id in activeScheduleIds && it.id !in ids }.forEach { EventLog.add(LogKind.SCHEDULE, "Schedule \"${it.name}\" ended") }
            // A schedule that sets Caffeinate off turns it off once as it starts (you can turn it back on).
            // Not on the service's first run: a restart isn't a schedule starting.
            val turnsOff = activeSchedules.firstOrNull { it.id !in activeScheduleIds && it.changes.keepOn == false }
            activeScheduleIds = ids
            if (schedulesSeen && turnsOff != null && base.keepOn) {
                EventLog.add(LogKind.OFF, "Caffeinate off: schedule \"${turnsOff.name}\" started")
                SettingsStore.update { it.copy(keepOn = false, timerEndsAt = 0) }
                return // the settings change runs evaluate again
            }
        }
        schedulesSeen = true
        val s = activeSchedules.fold(base) { acc, sc -> acc.with(sc.changes) }

        // Camera use today, and the battery guard.
        if (wallNow >= nextMidnight) {
            val c = java.util.Calendar.getInstance()
            looksToday = 0; cameraMsToday = 0
            c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0)
            c.set(java.util.Calendar.MILLISECOND, 0); c.add(java.util.Calendar.DAY_OF_YEAR, 1)
            nextMidnight = c.timeInMillis
        }
        val guard = when {
            !s.batteryGuard -> null
            !charging && batteryLevel != null && batteryLevel!! < s.minBattery -> "Battery at $batteryLevel%"
            else -> null
        }
        // Logged when it starts and ends, not for every percent on the way down.
        if ((guard != null) != (guardReason != null)) {
            EventLog.add(LogKind.INFO, if (guard != null) "Battery guard: camera paused ($guard)" else "Battery guard: camera back on")
        }
        guardReason = guard
        updateHeat(now, base.keepOn)
        // Camera allowed now but the service was started without camera access (after a restart, from the background):
        // ask again while the screen is on, less and less often (opening Awake asks straight away).
        if (screenOn && wantsCamera(settings) && hasCameraPermission && !cameraUsable && now - lastFgRetryAt > fgRetryDelay) {
            lastFgRetryAt = now
            fgRetryDelay = (fgRetryDelay * 2).coerceAtMost(10 * 60_000L)
            goForeground()
        }
        val cameraOk = cameraUsable && guard == null && heatLevel < 2

        // The app in front, and its rule. The inner screen can have its own rotation.
        val isUnfolded = unfolded
        val rulesLive = s.rulesLive
        // Asked each time rather than remembered from the unlock broadcast: that broadcast doesn't always arrive (on
        // 16 Dec it was missed, and app rules were ignored for 23 minutes as if the phone were still locked).
        // Only with the screen on: off, nobody sees the lock state, and keeping the last one saves rebuilding the
        // notification's buttons twice for every glance at the lock screen.
        if (screenOn) keyguardLocked = keyguard.isKeyguardLocked
        // Not on the lock screen: the last app before the screen went off isn't what you're looking at.
        val polled = if (rulesLive && screenOn && !keyguardLocked) apps.poll() else null
        // Split screen: if either app has a rule, it applies.
        val pkg = polled?.let { apps.onScreen.firstOrNull { p -> s.ruleFor(p) != null } ?: it }
        lastEvalPkg = pkg
        val rule = pkg?.let { s.ruleFor(it) }
        val rotationMode = rule?.rotation ?: (if (isUnfolded) s.unfoldedRotation else null) ?: s.rotation
        // Follow face coming back into effect (e.g. reopening a Face app): the direction it remembers may be long
        // stale and you may not turn the phone again, so start fresh from gravity and look soon.
        val faceNow = rotationMode == RotationMode.FACE
        if (faceNow && !faceModeWasOn) { headAngle = null; headWithPhone = false; pendingHead = null; pendingCount = 0; lastLookAt = 0; steadyLooks = 0 }
        faceModeWasOn = faceNow
        val appLabel = pkg?.let { apps.label(it) }
        val rulePkg = pkg?.takeIf { rule != null }
        if (rulePkg != lastRulePkg) {
            if (rulePkg != null) EventLog.add(LogKind.APP, "$appLabel opened: ${s.ruleSource(rulePkg) ?: "app rule"}" +
                (rule?.rotation?.let { ", ${it.label}" } ?: "") + if (rule?.keepOn == true) ", keep on" else "")
            lastRulePkg = rulePkg
        }

        // Caffeinate, a schedule or an app rule that keeps the screen on outranks everything else: it is the only
        // reason shown, and the angle, hand and face checks rest meanwhile (saving battery).
        val overarching = when {
            base.keepOn -> "Caffeinate"
            s.keepOn -> activeSchedules.firstOrNull { it.changes.keepOn == true }?.name ?: "Schedule"
            rule?.keepOn == true -> appLabel ?: "App rule"
            else -> null
        }

        // Sensors only while the screen is on.
        // Falling asleep only watches while something plays (or a schedule ends at sleep).
        val mediaPlaying = s.asleepMode && screenOn && getSystemService(AudioManager::class.java).isMusicActive
        val asleepWatch = s.asleepMode && screenOn && (mediaPlaying || activeSchedules.any { it.end.kind == TriggerKind.ASLEEP })
        val watchMotion = overarching == null && (s.tiltMode || s.heldMode || (s.faceMode && s.darkFallback))
        val useFace = (s.faceMode && overarching == null) || rotationMode == RotationMode.FACE
        // The light sensor rides along with the motion sensors; face features want it to skip pointless dark looks.
        // Auto and Portrait need no sensors: only while Awake is open, so the Rotate tab can say which way it's turned.
        if (screenOn && (watchMotion || useFace || asleepWatch || (MainActivity.visible && rotationMode != RotationMode.SYSTEM) ||
                (s.pocketDetection && overarching == null && ((s.whileCharging && charging) || (s.unfoldedKeepOn && isUnfolded)))))
            tilt.start(motion = watchMotion || asleepWatch || rotationMode == RotationMode.FACE || MainActivity.visible) else tilt.stop()
        tilt.threshold = s.motionThreshold

        val t = tilt.tilt
        // Held above you lying down and face down on a table both read ~180°. Tell them apart:
        // face down with the proximity sensor covered, or perfectly still for a while = on a surface.
        val faceDownOnSurface = t != null && t > 135 && tilt.proximityNear
        val flatDown = t != null && t <= FLAT_DEG && tilt.stillFor(minOf(s.restSec, FLAT_STILL_SEC))
        val resting = faceDownOnSurface || flatDown || tilt.stillFor(s.restSec)
        val tiltOk = t != null && t in s.tiltMin..s.tiltMax && !(s.ignoreResting && resting)
        // Checking less often than the grace period: a sighting has to last until the next check.
        val faceRecent = lastFaceAt > 0 && now < faceSeenUntil
        // Touching the screen means you're there: no need for the camera (or its status bar icon) until you stop.
        val touchRecent = screenOn && lastTouchAt > 0 && now - lastTouchAt < s.faceGraceSec * 1000L

        // Too dark for the camera: the light sensor says so before looking, or the last look came back black.
        val lux = tilt.lux
        // A dim room's light sensor wanders around the line (it moves with what's on screen): only light a little above
        // it ends "dark", so it doesn't flip every few seconds where the camera can't confirm it.
        luxDarkState = lux != null && lux < (if (luxDarkState) DARK_LUX + 2f else DARK_LUX)
        val luxDark = luxDarkState
        // Dark by the light sensor counts like a dark look: it holds until a look says otherwise, so "Dark, in hand"
        // doesn't drop for a second when the light comes up a little (only when the camera can look to check).
        if (luxDark && cameraOk) lastTooDarkAt = now
        val dark = luxDark || (lastTooDarkAt > 0 && now - lastTooDarkAt < (s.faceIntervalSec * 2_000L).coerceIn(10_000L, 60_000L))

        // Pocket or bag (or the sensor and camera covered): the proximity sensor is covered and it's dark. Then nothing
        // automatic keeps the screen on and the camera isn't used; only Caffeinate, a schedule or an app rule still do.
        val pocketNow = s.pocketDetection && screenOn && tilt.proximityNear && lux != null && lux < POCKET_LUX && !faceRecent &&
            now - lastTouchAt > 3_000 // touching it means you're using it, whatever the sensor says
        if (!pocketNow) pocketSince = 0 else if (pocketSince == 0L) pocketSince = now
        val pocketed = pocketSince > 0 && now - pocketSince >= 2_000
        if (pocketed != wasPocketed) {
            if (screenOn) EventLog.add(LogKind.INFO, if (pocketed) "In a pocket or covered: nothing automatic keeps it on" else "Out of the pocket / uncovered")
            wasPocketed = pocketed
        }

        val others = if (overarching != null) listOf(overarching) else if (pocketed) emptyList() else buildList {
            if (s.whileCharging && charging) add("Charging")
            if (s.unfoldedKeepOn && isUnfolded) add("Unfolded")
            if (s.tiltMode && tiltOk) add("Angle")
            if (s.heldMode && t != null && !resting) add("In hand")
        }
        val found = when {
            !s.faceMode || overarching != null || pocketed -> others
            faceRecent -> others + "Looking"
            touchRecent -> others + "Touching"
            // Can't see you: fall back to KinScreen-style "is it in a hand?"
            dark && s.darkFallback && t != null && !resting -> others + "Dark, in hand"
            else -> others
        }
            .let { if (overarching == null && !pocketed && now < lookedUntil && "Looking" !in it) it + "You looked" else it }

        // Falling asleep: eyes shut long enough while something plays = pause it and let the screen sleep.
        inHand = t != null && !resting
        if (!asleepWatch) { eyesClosedSince = 0; closedStreak = 0 }
        // Put down: no sleep check runs while it rests, so a single closed reading from before can't carry over.
        if (!inHand && eyesClosedSince == 0L) closedStreak = 0
        val closedSec = if (eyesClosedSince > 0) ((now - eyesClosedSince) / 1000).toInt() else 0
        if (asleepWatch && eyesClosedSince > 0 && closedSec >= s.asleepSec) {
            if (mediaPlaying) pauseMedia()
            lastAsleepAt = wallNow
            getSharedPreferences("awake_state", MODE_PRIVATE).edit { putLong("lastAsleepAt", wallNow) }
            EventLog.add(LogKind.SLEEP, "You fell asleep (eyes closed ${closedSec}s)" + if (mediaPlaying) ": paused playback" else "")
            asleepHold = true
            eyesClosedSince = 0; closedStreak = 0
            lastOffWhy = " (you fell asleep)"
            endWarning()
            // Caffeinate: falling asleep ends it too, unless you chose to keep the screen on regardless.
            if (base.keepOn && s.asleepEndsCaffeinate) {
                EventLog.add(LogKind.OFF, "Caffeinate off: you fell asleep")
                SettingsStore.update { it.copy(keepOn = false, timerEndsAt = 0) }
                return // the settings change runs evaluate again with Caffeinate off
            }
        }
        val reasons = when {
            asleepHold && !(base.keepOn && !s.asleepEndsCaffeinate) -> emptyList()
            // Very hot: only Caffeinate (your own choice) still holds the screen on.
            heatLevel >= 3 && !base.keepOn -> emptyList()
            else -> found
        }

        // History: what started keeping it on, and what ended. Nothing with the screen off (the sensors stop, and
        // charging overnight isn't news): what holds it on is logged afresh when the screen comes on.
        if (!screenOn) lastReasons = emptyList()
        else if (reasons != lastReasons) {
            Diag.d(TAG, "reasons=$reasons app=$pkg rotation=$rotationMode tilt=$t resting=$resting wobble=${"%.4f".format(tilt.motion)} lux=$lux dark=$dark")
            val prev = lastReasons.orEmpty()
            // Looking, Touching, Dark in hand and You looked all mean "you're using it": one taking over from another
            // isn't news (and its "ended" reason would be misleading).
            val swapped = prev.any { it in PRESENCE } && reasons.any { it in PRESENCE }
            val added = (reasons - prev.toSet()).filterNot { swapped && it in PRESENCE }
            if (added.isNotEmpty()) EventLog.add(LogKind.ON, "Kept on: " + added.joinToString())
            val ended = (prev - reasons.toSet()).filterNot { swapped && it in PRESENCE }
            if (ended.isNotEmpty() && !asleepHold) {
                val why = when {
                    pocketed && overarching == null -> "in a pocket or covered"
                    heatLevel >= 3 && !base.keepOn -> "phone very hot"
                    // The others didn't end: they step aside while Caffeinate (or a schedule or app rule) is in charge.
                    overarching != null && overarching in reasons -> "$overarching takes over"
                    else -> ended.joinToString { endedWhy(it, s, t, resting) }
                }
                EventLog.add(if (reasons.isEmpty()) LogKind.OFF else LogKind.INFO,
                    (if (reasons.isEmpty()) "Nothing keeping it on: " else "Stopped: ") + why)
                if (reasons.isEmpty()) lastOffWhy = " ($why)"
            }
            lastReasons = reasons
        }
        val stateKey = listOf(reasons.isNotEmpty(), reasons, rotationMode, pkg)
        if (stateKey != lastStateKey) {
            lastStateKey = stateKey
            // Only if you turned it on: any app can receive it, and it says which app is open.
            if (base.stateBroadcast) sendBroadcast(Intent(CommandReceiver.STATE)
                .putExtra("awake", reasons.isNotEmpty())
                .putExtra("reasons", reasons.joinToString(", "))
                .putExtra("rotation", rotationMode.name.lowercase())
                .putExtra("app", pkg ?: ""))
        }

        // Warn before sleeping: when the last reason ends, let the phone's own timeout run (see [SleepPlan]) and stay
        // dimmed for its last seconds, until the screen goes off. A touch or a look cancels.
        val reasonsAwake = reasons.isNotEmpty()
        var hold = reasonsAwake
        if (reasonsAwake) {
            if (warnUntil > 0) endWarning()
            if (preCheckUntil > 0) EventLog.add(LogKind.WARN, "Saw you on the last look: staying on")
            preCheckUntil = 0; letGoAt = 0
        } else if (wasAwake && screenOn && s.warnBeforeSleep && !asleepHold && !pocketed && screen.canOverlay) {
            if (letGoAt == 0L) letGoAt = now
            val plan = SleepPlan(maxOf(letGoAt, lastTouchAt), systemTimeoutMs(), s.warnSec * 1000L)
            hold = now < plan.holdUntil
            if (warnUntil == 0L) {
                // When the camera can see, look once more just before dimming: a check that just missed you, or Hand
                // presence letting go while you watch a phone on a stand, doesn't dim it.
                val canLook = cameraOk && !luxDark && (lastNoFramesAt == 0L || now - lastNoFramesAt > noFramesWaitMs())
                if (now >= plan.dimAt) {
                    preCheckUntil = 0
                    warnUntil = plan.sleepAt
                    screen.setDim(true)
                    lastLookAt = 0 // look right away: seeing you cancels it
                    EventLog.add(LogKind.WARN, "Dimmed: sleeping in ${(warnUntil - now + 500) / 1000}s unless you touch or look")
                } else if (now >= plan.lookAt && canLook && preCheckUntil == 0L) {
                    preCheckUntil = plan.dimAt
                    lastLookAt = 0 // look right away
                    EventLog.add(LogKind.WARN, "Nothing keeping it on: one more look before dimming")
                }
            }
        } else if (warnUntil == 0L) {
            letGoAt = 0; preCheckUntil = 0 // in a pocket, fell asleep, or Dim first is off: no warning
        }
        // The screen should be off by now. Still on: another app holds it, so stop dimming it.
        if (warnUntil > 0 && now > warnUntil + WARN_OVERTIME_MS) { endWarning(); letGoAt = 0 }
        val preChecking = preCheckUntil > 0
        val warning = warnUntil > 0 // looking for you right up to the moment it goes off
        wasAwake = reasonsAwake || letGoAt > 0
        val awake = reasonsAwake || warning
        // Time actually kept on (with the screen on), for the heat log's "screen kept on for N min".
        if (awake && screenOn && awakeSince == 0L) awakeSince = now else if (!awake || !screenOn) awakeSince = 0
        if (awake) releasedAt = 0 else if (releasedAt == 0L) releasedAt = now

        // Turning the phone or rolling over: look again right away.
        val edge = tilt.downEdge
        if (edge != null && edge != lastDownEdge) {
            if (lastDownEdge != null) { lastLookAt = 0; steadyLooks = 0; missedLooks = 0; pendingHead = null; pendingCount = 0 }
            lastDownEdge = edge
        }

        // You turned rotation yourself a moment ago: hands off until the pause is over.
        // Choosing a rotation in Awake (tab, tile, widget, notification, automation) ends the pause at once.
        val chosen = listOf(base.rotation, base.unfoldedRotation, base.appRules.mapValues { it.value.rotation },
            base.presets.map { it.id to it.rule.rotation })
        if (chosen != lastChosenRotation) {
            if (lastChosenRotation != null && now < rotationHandsOffUntil) rotationHandsOffUntil = now
            lastChosenRotation = chosen
        }
        val handsOff = now < rotationHandsOffUntil
        if (!handsOff && rotationHandsOffUntil > 0) {
            rotationHandsOffUntil = 0
            // Follow face didn't look during the pause: start fresh from gravity and look now.
            headAngle = null; headWithPhone = false; pendingHead = null; pendingCount = 0; lastLookAt = 0; steadyLooks = 0
            EventLog.add(LogKind.ROTATE, "Taking rotation back over (${rotationMode.label})")
        }

        // Look for a face when it matters: to decide on staying awake, to set the rotation, or to see if you fell asleep.
        val lookForAwake = !pocketed && (((s.faceMode || now < lookedUntil) && others.isEmpty() && !asleepHold && !(touchRecent && now - lastTouchAt < s.faceGraceSec * 1000L - 8_000)) || warning || preChecking)
        // Follow face with gravity in charge while upright: the camera only matters lying flat (held above you).
        val gravityRules = rotationMode == RotationMode.FACE && !s.faceBeatsGravity && uprightGravityAngle() != null
        val lookForRotation = rotationMode == RotationMode.FACE && !pocketed && !gravityRules && !handsOff
        // The phone is starting to turn away from the way the screen faces: look now, before Android's auto-rotate
        // acts (it turns at about 45–60°). If your head is turning with the phone (lying down), the look locks the
        // screen in time and nothing flips; sitting up, it changes nothing.
        if (lookForRotation && screenOn) {
            val turn = tilt.turnAngle
            val shown = displayRotation()
            if (turn != null && shown != null) {
                val away = kotlin.math.abs(angleBetween(turn, shown * 90f))
                if (away > EARLY_LOOK_DEG && !earlyLooked) { earlyLooked = true; lastLookAt = 0 }
                else if (away < EARLY_LOOK_DEG - 10) earlyLooked = false
            }
        }
        // Just laid flat (or above you): gravity can't tell any more, so look right away.
        if (wasGravityRules && !gravityRules && lookForRotation) { lastLookAt = 0; steadyLooks = 0 }
        wasGravityRules = gravityRules
        // Falling asleep only counts with the phone in your hand, and a touch starts the count again: no checks while
        // it rests or while you're touching it (unless a countdown is already running).
        val lookForAsleep = asleepWatch && !asleepHold && (eyesClosedSince > 0 || closedStreak > 0 ||
            (inHand && !(touchRecent && now - lastTouchAt < s.faceGraceSec * 1000L - 8_000)))
        val warm = if (heatLevel == 1) 2 else 1 // warm: half as many checks
        // Each purpose keeps its own pace and the camera goes at the earliest one due; one look serves them all.
        // A forced look (phone turned, screen on, warning: lastLookAt = 0) goes at once.
        val presenceDue = when {
            !lookForAwake -> Long.MAX_VALUE
            lastLookAt == 0L -> 0L
            // About to sleep: check quickly, again 2 s after a miss.
            warning -> lastLookAt + (if (lastLookMissed) 2 else s.faceIntervalSec) * 1000L
            // Just seen you: that sighting keeps the screen on for the grace time, so the next look only needs to land
            // shortly before it runs out (the camera is the costliest thing Awake does), with room for a quick retry.
            faceRecent && lastLookMissed -> maxOf(lastLookAt + 2_000, faceSeenUntil - 8_000)
            faceRecent -> maxOf(lastLookAt + s.faceIntervalSec * warm * 1000L, faceSeenUntil - 8_000)
            else -> {
                // Nobody seen, and the screen is on well past the phone's own timeout without Awake: another app holds
                // it (a video playing to an empty room). Check less and less often until you're seen or touch it.
                val heldElsewhere = screen.canOverlay && releasedAt > 0 &&
                    now - maxOf(lastTouchAt, releasedAt) > systemTimeoutMs()
                val sec = if (heldElsewhere) minOf(60, s.faceIntervalSec shl minOf(missedLooks, 4)) else s.faceIntervalSec
                lastLookAt + maxOf(s.faceIntervalSec, sec) * warm * 1000L
            }
        }
        // A new direction was seen: check again soon to confirm it (for a short while; then the normal pace).
        val confirming = pendingHead != null && pendingCount < pendingNeeded && now - pendingSince < 12_000
        val rotationDue = if (!lookForRotation) Long.MAX_VALUE else lastLookAt + warm * 1000L *
            // Picture steady: back off (5 s, 10 s, 20 s, 30 s) to save battery during long videos.
            (if (confirming) 2 else maxOf(s.faceIntervalSec, minOf(MAX_ROTATION_LOOK_SEC, s.faceIntervalSec shl minOf(steadyLooks, 4))))
        // In the dark the screen may still light your face: sleep checks go on there, a little less often.
        val asleepDue = if (!lookForAsleep) Long.MAX_VALUE else
            lastLookAt + (if (luxDark) maxOf(s.faceIntervalSec, 15) else s.faceIntervalSec) * warm * 1000L
        var dueAt = minOf(presenceDue, rotationDue, asleepDue)
        // The camera couldn't be opened last time (busy, or not allowed yet): wait a bit before trying again.
        if (lastNoFramesAt > 0) dueAt = maxOf(dueAt, lastNoFramesAt + noFramesWaitMs())
        // Calibration recording (automation "debug_looks"): a look every second.
        val debugLooks = now < debugLooksUntil
        if (debugLooks) dueAt = minOf(dueAt, lastLookAt + 1_000)
        val looking = lookForAwake || lookForRotation || lookForAsleep || debugLooks
        // Too dark by the light sensor: only the sleep check still tries (two black frames end it at once).
        val darkBlocks = luxDark && !lookForAsleep
        // Just turned on: the sensors restart with the screen, and until their first readings a look can't know it's
        // dark (a glance at the clock in a dark bedroom) or upright enough for gravity. They take a fraction of a second.
        val sensorsWarming = now - screenOnAt < 1_500 && (t == null || lux == null)
        if (screenOn && cameraOk && !darkBlocks && !sensorsWarming && looking && !face.isLooking && now >= dueAt) {
            lastLookAt = now
            lookStartedAt = now
            recentLooks.addLast(now)
            // With Falling asleep on, a look must never report closed eyes as open. The hint is in the camera's frame.
            face.look(eyes = s.requireEyesOpen || s.asleepMode, hint = uprightGravityAngle()?.let(::cameraToScreen))
        }

        // Follow face: the last direction seen. When the camera can't tell (no face, too dark), keep it: only fall back to
        // gravity before the first sighting, or once that sighting is old and the phone has been turned since.
        if (headAngle != null && now - headSeenAt >= HEAD_MEMORY_MS && tilt.lastTurnAt > headSeenAt) {
            headAngle = null; headWithPhone = false; pendingHead = null; pendingCount = 0 // old and the phone moved since: start again from gravity
        }
        if (gravityRules) { headAngle = uprightGravityAngle(); pendingHead = null; pendingCount = 0 }
        // Directions are in the display's own rotation units (0 = its natural way up). Tablets and some inner screens
        // are naturally landscape, so "portrait" is rotation 270 there.
        val natLand = (rotationMode == RotationMode.PORTRAIT || rotationMode == RotationMode.FACE) && naturalLandscape()
        val head = headAngle ?: edge?.times(90) ?: if (natLand) 270 else 0
        // Follow face is auto-rotate, except while your eyes are turned with the phone (lying on your side, or on your
        // back with it above you): then it holds the screen the way your eyes are. Only a look since the phone last
        // turned counts, so turning the phone always rotates at once, like auto-rotate (and YouTube can go full screen).
        // While your head is turned with the phone it holds even mid-turn, before Android's auto-rotate can act.
        val eyesHold = rotationMode == RotationMode.FACE && headAngle != null && (headWithPhone ||
            (headConfirmedAt > tilt.lastTurnAt && (edge == null || edge * 90 != headAngle)))
        val orientation = when (rotationMode) {
            RotationMode.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            RotationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            RotationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            RotationMode.FACE -> if (eyesHold) orientationForHead(if (natLand) (head + 90) % 360 else head)
                else ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        }
        if (orientation != lastOrientation) {
            // Not while it's left to you: nothing is applied then.
            if (lastOrientation != null && screenOn && !handsOff) EventLog.add(LogKind.ROTATE, "Screen: ${orientationLabel(orientation)}" +
                when (rotationMode) {
                    RotationMode.FACE -> (if (eyesHold) " (your eyes are turned with the phone" else " (Follow face: your eyes match the phone") +
                        ": eyes ${headAngle?.let { "$it°" } ?: "not seen"}, phone ${edge?.let { "${it * 90}°" } ?: "flat"})"
                    else -> " (${rotationMode.label})"
                })
            lastOrientation = orientation
        }
        // With "Modify system settings", Awake only sets Android's rotation lock, like you would: apps that ask for a
        // direction themselves (YouTube's fullscreen, its swipe gestures and Back) still get it. Only Portrait forces
        // every app through the invisible window, and so does everything without that permission.
        val forceOrientation = when {
            handsOff -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            rotationMode == RotationMode.PORTRAIT || !screen.canWriteSettings -> orientation
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        // The invisible window also notices touches: needed for the warning's timing and to end a fell-asleep hold.
        screen.apply(hold, forceOrientation, watchTouches = s.faceMode || s.warnBeforeSleep || wasAwake || asleepHold)
        // The system rotation lock: also the only thing large screens (the inner display) obey.
        if (!handsOff) screen.lockRotation(
            when (rotationMode) {
                RotationMode.SYSTEM -> null
                RotationMode.AUTO -> ScreenController.AUTO_ROTATE
                RotationMode.PORTRAIT -> if (natLand) Surface.ROTATION_270 else Surface.ROTATION_0
                // Surface.ROTATION_0..3 are 0..3, like the head direction.
                RotationMode.FACE -> if (eyesHold) head / 90 else ScreenController.AUTO_ROTATE
            }
        )
        // Which way the screen really turned, and what was asked for. Without this the log says nothing about rotation in
        // the dark, where there are no camera looks to write it down.
        if (Diag.on && screenOn) {
            val state = "screen at ${displayRotation()?.times(90)}°, phone edge ${edge?.times(90)}°, asked ${orientationLabel(orientation)}" +
                " (window ${if (forceOrientation == ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED) "leaves it" else "forces it"}), " +
                "Android ${screen.systemRotation()}, mode $rotationMode, eyes $headAngle hold=$eyesHold withPhone=$headWithPhone " +
                "gravityRules=$gravityRules handsOff=$handsOff dark=$dark unfolded=$isUnfolded app=$pkg"
            if (state != lastRotationDiag) {
                lastRotationDiag = state
                Diag.d(TAG, "rotation: $state; turn ${tilt.turnAngle?.toInt()}° tilt ${t}° lux=$lux, " +
                    "turned ${now - tilt.lastTurnAt} ms ago, eyes confirmed ${if (headConfirmedAt > 0) "${now - headConfirmedAt} ms ago" else "never"}")
            }
        }

        // The timer belongs to your own Caffeinate (a schedule turning it off doesn't stop a timer you started).
        val timerLeft = if (base.keepOn && base.timerEndsAt > 0)
            ((base.timerEndsAt - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0) else null
        val note = when {
            !screen.canOverlay && rotationMode != RotationMode.SYSTEM -> StatusNote.OVERLAY
            rulesLive && !apps.permitted -> StatusNote.USAGE
            s.needsCamera && !hasCameraPermission -> StatusNote.CAMERA
            // Camera trouble only matters while a face feature wants it (not after they're switched off, nor for Dim
            // first's single look, which just dims without it).
            s.needsCamera -> cameraNote
            else -> null
        }
        val status = Status(
            running = true,
            awake = awake,
            reasons = reasons,
            tiltDeg = t,
            holdState = if (watchMotion && t != null) (if (resting) "Resting on a surface" else "In your hand") else null,
            motion = tilt.motion,
            lux = lux,
            dark = useFace && dark,
            cameraBrightness = lastBrightness,
            cameraActive = face.isLooking,
            nextLookSec = if (screenOn && cameraOk && !darkBlocks && looking)
                ((dueAt - now) / 1000).toInt().coerceAtLeast(0) else null,
            proximityNear = tilt.proximityNear,
            phoneUpAngle = edge?.times(90),
            phoneFlat = t != null && t !in 35..145,
            motionThreshold = tilt.threshold,
            faceSecondsAgo = if (lastFaceAt > 0) ((now - lastFaceAt) / 1000).toInt() else null,
            faceSeenAt = lastFaceWall.takeIf { lastFaceAt > 0 },
            faceHoldSec = if (s.faceMode && faceRecent) ((faceSeenUntil - now + 999) / 1000).toInt() else null,
            eyesOpen = eyesOpen,
            headAngle = headAngle,
            orientationLabel = orientationLabel(orientation),
            rotationMode = rotationMode,
            foregroundApp = pkg,
            foregroundLabel = appLabel,
            appRuleActive = rule != null,
            ruleRotation = rule?.rotation != null,
            eyesHold = eyesHold,
            // Looks come up to 30 s apart (more if you chose so, twice that while warm): one miss doesn't end it.
            faceFollowed = headAngle != null && headSeenAt > 0 &&
                now - headSeenAt < maxOf(90, maxOf(MAX_ROTATION_LOOK_SEC, s.faceIntervalSec) * warm * 2 + 10) * 1000L,
            followsTilt = gravityRules,
            timerLeftSec = timerLeft,
            note = note,
            warningSec = if (warning) ((warnUntil - now + 999) / 1000).toInt().coerceAtLeast(1) else null,
            asleepText = when {
                !s.asleepMode -> null
                asleepHold -> "Fell asleep: playback paused, screen left to sleep"
                !asleepWatch -> "Waiting for something to play"
                eyesClosedSince > 0 -> "Eyes closed ${closedSec}s (pausing at ${s.asleepSec}s)"
                !inHand -> "Phone is resting, not in your hand: not watching for sleep"
                closedStreak > 0 -> "Eyes closed once, checking again"
                dark && eyesOpen == null -> "Too dark to see your eyes (still trying)"
                else -> "Watching: eyes open"
            },
            unfolded = isUnfolded,
            activeSchedules = activeSchedules.map { it.name },
            activeScheduleIds = ids,
            batteryGuardReason = guard,
            heat = when (heatLevel) {
                0 -> null
                1 -> "Phone is warm: camera checks half as often"
                2 -> "Phone is hot: camera paused"
                else -> "Phone is very hot: camera paused, screen left to sleep"
            },
            battery = batteryLevel,
            cameraLooksToday = looksToday,
            cameraSecondsToday = (cameraMsToday / 1000).toInt(),
            rotationHandsOffSec = if (handsOff) ((rotationHandsOffUntil - now) / 1000).toInt() else null,
        )
        StatusStore.flow.value = status
        // Home screen widget: redraw when what it shows changes.
        // Only while the screen is on (nobody sees it otherwise; the first tick after it turns on catches up), and
        // without anything that changes every second or with every touch.
        val widgetKey = listOf(status.running, status.awake, status.reasons.filter { it != "Touching" && it != "Looking" },
            status.warningSec != null, status.orientationLabel, base.keepOn, base.faceMode, base.rotation, status.heat, status.dark,
            status.batteryGuardReason != null, status.rotationMode, base.unfoldedRotation, status.unfolded,
            status.foregroundLabel.takeIf { status.ruleRotation },
            // "Saw you just now" while seen in the last minute (one redraw, not one a minute), then "Saw you at …":
            // the widget only follows the status for a moment after each redraw, so the change must be in here.
            if (base.faceMode || rotationMode == RotationMode.FACE)
                (if (lastFaceAt > 0 && now - lastFaceAt < 60_000) -1L else lastFaceWall / 60_000) else null)
        if (screenOn && widgetKey != lastWidgetKey) {
            lastWidgetKey = widgetKey
            lifecycleScope.launch { AwakeWidget.refresh(this@AwakeService) }
        }
        updateNotification(status, s, faceKnown = !gravityRules && headAngle != null && now - headSeenAt < HEAD_MEMORY_MS, overarching = overarching.takeIf { reasons.isNotEmpty() })
    }

    /** Plain words for why a keep-on reason ended, for the history log. */
    private fun endedWhy(reason: String, s: Settings, t: Int?, resting: Boolean): String = when (reason) {
        "Looking" -> "no face seen for ${graceMsNow() / 1000}s"
        "Dark, in hand" -> if (resting) "dark and phone put down" else "light came back, no face seen"
        "Angle" -> when {
            t == null -> "angle unknown"
            s.ignoreResting && resting -> "phone resting at $t°"
            else -> "angle $t° outside ${s.tiltMin}–${s.tiltMax}°"
        }
        "In hand" -> "phone put down (" + (if (t != null && t <= FLAT_DEG) "lying flat and still)" else "still for ${s.restSec}s)")
        "You looked" -> "you looked away"
        "Touching" -> "no touch for ${s.faceGraceSec}s"
        "Charging" -> "unplugged"
        "Unfolded" -> "folded"
        "Caffeinate" -> "Caffeinate turned off"
        else -> "$reason ended"
    }

    private fun pauseMedia() {
        val am = getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
    }

    /** The phone's own screen timeout. */
    private fun systemTimeoutMs(): Long = screenTimeoutMs

    private fun readScreenTimeout() {
        screenTimeoutMs = SysSettings.System.getInt(contentResolver, SysSettings.System.SCREEN_OFF_TIMEOUT, 30_000).toLong()
    }

    /** A direction in rotation units (0, 90, 180, 270 on a naturally portrait display) as a screen orientation. */
    private fun orientationForHead(angle: Int): Int = when (angle) {
        0 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        90 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        180 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        else -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
    }

    private fun orientationLabel(o: Int) = when (o) {
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "Portrait"
        ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "Landscape"
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> "Landscape (flipped)"
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT -> "Upside down"
        ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR -> "Auto-rotate"
        else -> "System"
    }

    // ----- Status notification -----

    /**
     * A channel's importance can't change after it's made, so there is one per look: low (Silent section), high
     * (top of the shade, still silent, with the status bar icon) and the Island's (the smallest Android allows).
     */
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("awake") // from earlier versions
        nm.deleteNotificationChannel("status_min") // no longer used (it showed as an empty channel in Android's settings)
        fun channel(id: String, name: String, importance: Int, desc: String) = NotificationChannel(id, name, importance).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            description = desc
        }
        nm.createNotificationChannels(listOf(
            channel(CH_LOW, "Status (low priority)", NotificationManager.IMPORTANCE_LOW,
                "In the Silent section of the shade"),
            channel(CH_HIGH, "Status (high priority)", NotificationManager.IMPORTANCE_DEFAULT,
                "Near the top of the shade, without sound"),
            channel(CH_ISLAND, "Status while in the Island", NotificationManager.IMPORTANCE_MIN,
                "Android needs this while Awake runs; Awake shows in the Essentials Island instead. You can turn it off"),
        ))
    }

    private fun channelFor(s: Settings, awake: Boolean): String {
        // Caffeinate always shows its coffee cup in the status bar, Live Update or not.
        // Shown in the Essentials Island instead: no status bar icon.
        if (s.islandEnabled) return CH_ISLAND
        val icon = s.keepOn || s.notifIcon == NotifIcon.ALWAYS || (s.notifIcon == NotifIcon.WHILE_AWAKE && awake)
        // Android only shows status bar icons for notifications above "silent", so the icon needs the normal level
        // (still without sound or vibration). Without the icon it sits in the Silent section.
        return if (icon) CH_HIGH else CH_LOW
    }

    private fun screenTimeoutText(): String {
        val ms = screenTimeoutMs
        return if (ms >= 60_000) "${ms / 60_000} min" else "${ms / 1000} s"
    }

    private fun clock(wallMs: Long): String = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(wallMs))

    /**
     * Nothing here may change every second: each change rebuilds the notification, which costs battery and makes
     * Android redraw its buttons (they visibly pulse). Countdowns are left to Android's own chronometer.
     */
    private fun updateNotification(st: Status, s: Settings, faceKnown: Boolean, overarching: String?) {
        val base = SettingsStore.value
        val caffeinated = base.keepOn
        val title = when {
            st.warningSec != null -> "Going to sleep soon"
            caffeinated -> if (base.timerEndsAt > 0) "Caffeinate timer" else "Caffeinate"
            overarching != null -> "Kept on by $overarching"
            st.awake -> "Screen kept on"
            else -> "Screen sleeps normally"
        }
        val short = when {
            caffeinated && base.timerEndsAt > 0 -> "On until ${clock(base.timerEndsAt)} · tap to turn off"
            caffeinated -> "Screen stays on · tap to turn off"
            overarching != null && st.appRuleActive && st.foregroundLabel == overarching -> "While $overarching is open" +
                (ruleDoing(st)?.let { " · ${it.text}" } ?: "")
            overarching != null -> "Schedule is keeping the screen on"
            st.warningSec != null -> "Touch the screen or look at it to keep it on"
            st.awake -> st.reasons.joinToString(" · ")
            else -> "Sleeps after ${screenTimeoutText()} without a touch"
        }
        // Details only when they're shown (not with "Show details" off, nor in a Live Update): otherwise a change there
        // would rebuild a notification that looks the same.
        val showDetails = s.notifDetails && !(s.notifLiveUpdate && caffeinated) && !s.islandEnabled
        val lines = if (!showDetails) emptyList() else buildList {
            if (overarching == null) {
                add(if (st.reasons.isNotEmpty()) "Kept on by: ${st.reasons.joinToString(", ")}" else "Nothing is keeping it on (sleeps after ${screenTimeoutText()})")
            }
            if (st.warningSec != null) add("Dimmed: touch the screen or look at it to keep it on")
            if (st.activeSchedules.isNotEmpty()) add("Schedule: ${st.activeSchedules.joinToString()}")
            st.asleepText?.let { add("Falling asleep: " + it.replace(EYES_CLOSED_SECONDS, "Eyes closed")) }
            st.batteryGuardReason?.let { add("Battery guard: camera paused ($it)") }
            st.heat?.let { add(it) }
            if (st.foregroundLabel != null) {
                val pkg = st.foregroundApp!!
                val rule = s.ruleFor(pkg)
                add(
                    "App: ${st.foregroundLabel}" + if (rule == null) " (no rule)" else " (${s.ruleSource(pkg)}: " +
                        listOfNotNull(rule.rotation?.label, "keep on".takeIf { rule.keepOn }).joinToString(", ").ifEmpty { "default" } + ")"
                )
            }
            add(
                "Rotation: " + when {
                    st.rotationHandsOffSec != null -> "left to you for now"
                    else -> when (st.rotationMode) {
                        RotationMode.SYSTEM -> "not controlled"
                        RotationMode.AUTO -> "auto-rotate"
                        RotationMode.PORTRAIT -> "locked portrait"
                        RotationMode.FACE -> "${st.orientationLabel}, " +
                            if (faceKnown) "following your face" else "auto-rotate until it sees you"
                    } + if (st.ruleRotation) " (app rule)" else ""
                }
            )
            if ((s.faceMode && overarching == null) || st.rotationMode == RotationMode.FACE) {
                add(
                    "Face: " + when {
                        st.dark -> "too dark to see"
                        st.faceSecondsAgo == null -> "not seen yet"
                        st.faceSecondsAgo < 60 -> "seen in the last minute" + (if (st.eyesOpen == false) ", eyes closed" else "")
                        // A clock time, not "N min ago": that would rebuild the notification every minute all day.
                        else -> "last seen at ${clock(lastFaceWall)}"
                    }
                )
            }
            if (overarching == null && st.holdState != null) add("Phone: ${st.holdState.lowercase()}")
            st.note?.let { add(it) }
        }
        val icon = stateIcon(st, caffeinated, overarching)
        val n = NotifContent(title, short, lines.joinToString("\n"), st.awake, icon)
        // Caffeinate in a pill of its own: then the main pill doesn't repeat it (the other checks rest meanwhile).
        val cafPill = s.islandCaffeinate == IslandCaffeinate.ALWAYS || (s.islandCaffeinate == IslandCaffeinate.WHILE_ON && caffeinated)
        if (s.islandEnabled) Island.showCaffeinate(this, if (!cafPill) null else Island.Caffeinate(caffeinated,
            base.timerEndsAt.takeIf { caffeinated && it > 0 }?.let { clock(it) }, if (base.timerEndsAt > 0) base.timerMinutes else 0))
        // Caffeinate overrides everything else, so its pill replaces the main one while it's on.
        if (s.islandEnabled && cafPill && caffeinated) Island.hideMain(this)
        else if (s.islandEnabled) Island.show(this, Island.Content(
            icon = icon,
            text = when { // two words at most
                caffeinated && base.timerEndsAt > 0 -> clock(base.timerEndsAt)
                caffeinated -> "Caffeinate"
                st.warningSec != null -> "Sleeping soon"
                // An app rule: what it's doing right now ("Keeping portrait"); the app's name is in the expanded view.
                overarching != null -> (if (byAppRule(st, overarching)) ruleDoing(st)?.text else null) ?: overarching.split(" ").take(2).joinToString(" ").take(18)
                st.awake -> when (val r = st.reasons.firstOrNull()) { null -> "On"; "Dark, in hand" -> "In hand"; else -> r }
                else -> "Sleeps normally"
            },
            title = title,
            // What the app's rule is doing to the rotation, live (also when something else keeps the screen on).
            body = if (caffeinated) short else listOfNotNull(
                if (byAppRule(st, overarching)) "While $overarching is open" else short,
                ruleDoing(st)?.detail).joinToString("\n"),
            keepOn = caffeinated, eyes = s.faceMode,
            rotation = AwakeService.defaultRotation(this).label,
        ))
        lastNotif = n
        // Rebuild only when something shown changes (text, look settings, or the buttons' labels). In the Island the
        // notification is the same placeholder whatever happens; the lock state only matters where there are buttons.
        val usesActions = s.notifButtons || base.keepOn
        val key: Any = if (s.islandEnabled) "island" else listOf(n, s.notifIcon, s.notifStateIcon, s.notifDetails,
            s.notifButtons, s.notifOnLockScreen, s.notifLiveUpdate, base.keepOn, base.timerEndsAt,
            keyguardLocked.takeIf { usesActions })
        if (key == lastNotifKey) return
        lastNotifKey = key
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(n))
    }

    private data class NotifContent(val title: String, val short: String, val details: String, val awake: Boolean, val icon: Int)

    /** The screen is kept on by the rule of the app in front (not by a schedule). */
    private fun byAppRule(st: Status, overarching: String?) =
        overarching != null && st.appRuleActive && st.foregroundLabel == overarching

    /** The icon for what's happening: coffee cup, about to sleep, why it's kept on, or the moon when it sleeps normally. */
    private fun stateIcon(st: Status, caffeinated: Boolean, overarching: String?): Int = when {
        caffeinated -> R.drawable.ic_coffee
        st.warningSec != null -> R.drawable.ic_snooze
        !st.awake -> R.drawable.ic_sleep
        overarching != null -> if (byAppRule(st, overarching)) ruleDoing(st)?.icon ?: R.drawable.ic_apps else R.drawable.ic_schedule
        "Looking" in st.reasons || "You looked" in st.reasons -> R.drawable.ic_eye
        "Touching" in st.reasons -> R.drawable.ic_touch
        "In hand" in st.reasons || "Dark, in hand" in st.reasons -> R.drawable.ic_hand
        "Angle" in st.reasons -> R.drawable.ic_angle
        "Charging" in st.reasons -> R.drawable.ic_bolt
        else -> R.drawable.ic_awake
    }

    private fun buildNotification(n: NotifContent): Notification {
        val s = SettingsStore.value
        // Buttons go through an invisible activity: that's what makes Android close the shade after the tap. On the lock
        // screen an activity would ask you to unlock first, so there they go straight to the service.
        val locked = keyguardLocked
        fun action(a: String, code: Int) = if (locked) PendingIntent.getService(this, code,
            Intent(this, AwakeService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // (+100: new request codes, so the new flags apply at once instead of reusing an older record.)
        else PendingIntent.getActivity(this, code + 100,
            Intent(this, NotifActionActivity::class.java).setAction(a)
                // NO_USER_ACTION: the app underneath isn't told you're leaving it (some go to picture-in-picture or pause).
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val caffeinated = s.keepOn
        val channel = channelFor(s, n.awake)
        if (channel == CH_ISLAND) {
            // Showing in the Island: the smallest notification Android allows (no icon, buttons or details).
            return NotificationCompat.Builder(this, channel)
                .setSmallIcon(R.drawable.ic_awake)
                .setContentTitle("Awake is in the Island")
                .setContentIntent(open)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setShowWhen(false)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
        val b = NotificationCompat.Builder(this, channel)
            .setSmallIcon(
                when {
                    caffeinated -> R.drawable.ic_coffee
                    s.notifStateIcon -> n.icon
                    else -> R.drawable.ic_awake
                }
            )
            .setContentTitle(n.title)
            .setContentText(n.short)
            // While Caffeinate is on, tapping the notification turns it off: the buttons are free for timers.
            .setContentIntent(if (caffeinated) action(ACTION_CAFFEINATE_OFF, 4) else open)
            .setVisibility(if (s.notifOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_SECRET)
            .setPriority(
                when (channel) {
                    CH_HIGH -> NotificationCompat.PRIORITY_DEFAULT
                    else -> NotificationCompat.PRIORITY_LOW
                }
            )
        // Live Update (Android 16+): a status bar chip, only while Caffeinate is on.
        // Android always shows those expanded; the rest of the time it's an ordinary, collapsible notification.
        val live = s.notifLiveUpdate && caffeinated && !s.islandEnabled
        if (live) {
            b.setRequestPromotedOngoing(true)
            if (s.timerEndsAt > 0) {
                // The chip counts down by itself.
                b.setWhen(s.timerEndsAt).setUsesChronometer(true).setChronometerCountDown(true)
            } else b.setShortCriticalText("On")
        } else {
            // Android sorts notifications of the same importance newest first and expands the top one. Dated to when the
            // phone started (the time isn't shown), it sits below the others and starts shrunk when there are any.
            b.setWhen(System.currentTimeMillis() - SystemClock.elapsedRealtime())
        }
        // Android always shows Live Updates expanded, so keep them compact: no long details then.
        if (s.notifDetails && n.details.isNotEmpty() && !live) b.setStyle(NotificationCompat.BigTextStyle().bigText(n.details))
        if (s.notifButtons) {
            if (caffeinated) {
                // Change the timer from here (the notification itself turns it off). Tapping the running one restarts it.
                val current = if (s.timerEndsAt > 0) s.timerMinutes else 0
                listOf(0 to "No limit", 30 to "30 min", 60 to "1 hour").forEach { (m, label) ->
                    b.addAction(0, if (m == current) "$label ✓" else label, action(ACTION_TIMER + m, 10 + m))
                }
            }
            else b.addAction(0, "Caffeinate", action(ACTION_KEEP, 1))
                .addAction(0, "Rotate", action(ACTION_ROTATE, 2))
                .addAction(0, "All off", action(ACTION_OFF, 3))
        }
        return b
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(live && s.timerEndsAt > 0)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
