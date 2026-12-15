package dev.awake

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
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings as SysSettings
import android.service.quicksettings.TileService
import android.util.Log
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
        private const val CH_MIN = "status_min"
        private const val CH_LOW = "status_low"
        private const val CH_HIGH = "status_high"
        private const val NOTIF_ID = 1
        private const val ACTION_OFF = "dev.awake.OFF"
        private const val ACTION_KEEP = "dev.awake.KEEP"
        private const val ACTION_ROTATE = "dev.awake.ROTATE"
        private const val TAG = "Awake"
        /** Below this the front camera can't make out a face, so don't bother opening it. */
        private const val DARK_LUX = 3f
        /** Longest gap between Follow-face checks once the picture has been steady for a while. */
        private const val MAX_ROTATION_LOOK_SEC = 30
        /** Trust the last face direction this long without seeing the face again (e.g. a dark room). */
        private const val HEAD_MEMORY_MS = 10 * 60_000L

        /** Starts the service if something needs it; it stops itself when nothing does. */
        fun sync(context: Context) {
            if (SettingsStore.value.needsService) {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, AwakeService::class.java))
                } catch (e: Exception) {
                    // Android 12+ refuses to start it from the background; the app or tile will start it next time.
                }
            }
            TileService.requestListeningState(context, ComponentName(context, AwakeTileService::class.java))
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
    private var lastBrightness: Int? = null
    private var lastReasons: List<String>? = null
    private var eyesOpen: Boolean? = null
    private var headAngle: Int? = null
    private var headSeenAt = 0L
    /** Follow-face checks in a row that found the head pointing the same way. */
    private var steadyLooks = 0
    private var lastDownEdge: Int? = null
    private var fgTypes = -1
    private var cameraNote: String? = null
    private var lastNotif: NotifContent? = null
    private var lastNotifKey: Any? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; face.cancel() }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> { screenOn = true; lastLookAt = 0 }
                Intent.ACTION_BATTERY_CHANGED -> charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            }
            evaluate()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            evaluate()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        settings = SettingsStore.value
        screen = ScreenController(this)
        tilt = TiltWatcher(this)
        face = FaceWatcher(this, ::onFace).also { it.onError = { msg -> cameraNote = msg } }
        apps = ForegroundApp(this)
        screenOn = getSystemService(PowerManager::class.java).isInteractive
        createChannel()
        goForeground()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        lifecycleScope.launch {
            SettingsStore.flow.collect { s ->
                val cameraChanged = s.needsCamera != settings.needsCamera
                settings = s
                if (!s.needsService) { stopSelf(); return@collect }
                if (cameraChanged) goForeground()
                evaluate()
            }
        }
        handler.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_OFF -> SettingsStore.update { it.allOff() }
            ACTION_KEEP -> SettingsStore.setKeepOn(!SettingsStore.value.keepOn)
            ACTION_ROTATE -> cycleRotation()
        }
        if (!SettingsStore.value.needsService) {
            stopSelf()
            return START_NOT_STICKY
        }
        goForeground()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(receiver) }
        tilt.stop()
        face.shutdown()
        screen.release()
        StatusStore.flow.value = Status(running = false)
        TileService.requestListeningState(this, ComponentName(this, AwakeTileService::class.java))
        super.onDestroy()
    }

    /** Notification button: next rotation mode, for the app in front if it has a rule, else the default. */
    private fun cycleRotation() {
        val s = SettingsStore.value
        val pkg = apps.current
        val rule = if (s.appRulesOn && pkg != null) s.ruleFor(pkg) else null
        val current = rule?.rotation ?: s.rotation
        val next = RotationMode.entries[(current.ordinal + 1) % RotationMode.entries.size]
        val preset = pkg?.let { p -> s.presets.firstOrNull { p in it.apps } }
        when {
            rule == null || pkg == null -> SettingsStore.update { it.copy(rotation = next) }
            pkg in s.appRules -> SettingsStore.setRule(pkg, rule.copy(rotation = next))
            preset != null -> SettingsStore.setPreset(preset.copy(rule = preset.rule.copy(rotation = next)))
        }
    }

    private val hasCameraPermission
        get() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** (Re)enters the foreground, including the camera type only when the camera is needed and allowed. */
    private fun goForeground() {
        val wantCamera = settings.needsCamera && hasCameraPermission
        val n = buildNotification(lastNotif ?: NotifContent("Awake", "Starting…", "", false))
        if (Build.VERSION.SDK_INT < 34) {
            if (fgTypes == -1) startForeground(NOTIF_ID, n)
            fgTypes = 0
            return
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (wantCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (types == fgTypes) return
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, n, types)
            fgTypes = types
            cameraNote = null
        } catch (e: Exception) {
            // Android 14+ only lets the camera be used from here if the app was open when it started.
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            fgTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (wantCamera) cameraNote = "Open the Awake app once to let it use the camera."
        }
    }

    private val cameraUsable
        get() = hasCameraPermission &&
            (Build.VERSION.SDK_INT < 34 || fgTypes and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA != 0)

    private fun onFace(r: FaceResult) {
        val now = SystemClock.elapsedRealtime()
        if (r.found) {
            eyesOpen = r.eyesOpen
            steadyLooks = if (r.headAngle == headAngle) steadyLooks + 1 else 0
            headAngle = r.headAngle
            headSeenAt = now
            if (r.eyesOpen || !settings.requireEyesOpen) lastFaceAt = now
            lastTooDarkAt = 0
        } else {
            eyesOpen = null
            if (r.tooDark) lastTooDarkAt = now
        }
        lastBrightness = r.brightness
        evaluate()
    }

    private fun evaluate() {
        val s = settings
        if (!s.needsService) return
        val now = SystemClock.elapsedRealtime()

        if (s.keepOn && s.timerEndsAt > 0 && System.currentTimeMillis() >= s.timerEndsAt) {
            SettingsStore.update { it.copy(keepOn = false, timerEndsAt = 0) }
            return
        }

        // The app in front, and its rule.
        val rulesLive = s.rulesLive
        val pkg = if (rulesLive && screenOn) apps.poll() else null
        val rule = pkg?.let { s.ruleFor(it) }
        val rotationMode = rule?.rotation ?: s.rotation
        val appLabel = pkg?.let { apps.label(it) }

        // Sensors only while the screen is on.
        val watchMotion = s.tiltMode || s.heldMode || (s.faceMode && s.darkFallback)
        val useFace = s.faceMode || rotationMode == RotationMode.FACE
        // The light sensor rides along with the motion sensors; face features want it to skip pointless dark looks.
        // Also while controlling rotation, so the Rotate tab can say which way the phone is turned.
        if (screenOn && (watchMotion || useFace || rotationMode != RotationMode.SYSTEM)) tilt.start() else tilt.stop()
        tilt.threshold = when (s.motionSensitivity) { 0 -> 0.03f; 2 -> 0.008f; else -> 0.015f }

        val t = tilt.tilt
        // Held above you lying down and face down on a table both read ~180°. Tell them apart:
        // face down with the proximity sensor covered, or perfectly still for a while = on a surface.
        val faceDownOnSurface = t != null && t > 135 && tilt.proximityNear
        val resting = faceDownOnSurface || tilt.stillFor(s.restSec)
        val tiltOk = t != null && t in s.tiltMin..s.tiltMax && !(s.ignoreResting && resting)
        val faceRecent = lastFaceAt > 0 && now - lastFaceAt < s.faceGraceSec * 1000L

        // Too dark for the camera: the light sensor says so before looking, or the last look came back black.
        val lux = tilt.lux
        val luxDark = lux != null && lux < DARK_LUX
        val dark = luxDark || (lastTooDarkAt > 0 && now - lastTooDarkAt < maxOf(s.faceIntervalSec * 2_000L, 10_000L))

        val others = buildList {
            if (s.keepOn) add(if (s.timerEndsAt > 0) "Timer" else "Always on")
            if (rule?.keepOn == true) add(appLabel ?: "App rule")
            if (s.whileCharging && charging) add("Charging")
            if (s.tiltMode && tiltOk) add("Angle")
            if (s.heldMode && t != null && !resting) add("In hand")
        }
        val reasons = when {
            !s.faceMode -> others
            faceRecent -> others + "Looking"
            // Can't see you: fall back to KinScreen-style "is it in a hand?"
            dark && s.darkFallback && t != null && !resting -> others + "Dark, in hand"
            else -> others
        }
        val awake = reasons.isNotEmpty()
        if (reasons != lastReasons) {
            Log.d(TAG, "awake=$awake reasons=$reasons app=$pkg rotation=$rotationMode tilt=$t resting=$resting lux=$lux dark=$dark")
            lastReasons = reasons
        }

        // Turning the phone or rolling over: look again right away.
        val edge = tilt.downEdge
        if (edge != null && edge != lastDownEdge) {
            if (lastDownEdge != null) { lastLookAt = 0; steadyLooks = 0 }
            lastDownEdge = edge
        }

        // Look for a face when it matters: to decide on staying awake, or to set the rotation.
        // Not when the light sensor already says it's too dark to see anything.
        val lookForAwake = s.faceMode && others.isEmpty()
        val lookForRotation = rotationMode == RotationMode.FACE
        val interval = when {
            lookForAwake -> s.faceIntervalSec
            // Picture steady: back off (5 s, 10 s, 20 s, 30 s) to save battery during long videos.
            else -> minOf(MAX_ROTATION_LOOK_SEC, s.faceIntervalSec shl minOf(steadyLooks, 4))
        }
        if (screenOn && cameraUsable && !luxDark && (lookForAwake || lookForRotation) &&
            !face.isLooking && now - lastLookAt >= interval * 1000L
        ) {
            lastLookAt = now
            face.look()
        }

        // Follow face: the last direction seen, or gravity when the face hasn't been seen for a long time.
        val head = headAngle?.takeIf { now - headSeenAt < HEAD_MEMORY_MS } ?: edge?.times(90)
        val orientation = when (rotationMode) {
            RotationMode.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            RotationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            RotationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            RotationMode.FACE -> orientationForHead(head, s.swapSides)
        }
        screen.apply(awake, orientation)
        // Also set the system rotation lock: the only thing large screens (the inner display) obey.
        screen.lockRotation(
            when (orientation) {
                ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR -> ScreenController.AUTO_ROTATE
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> Surface.ROTATION_0
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> Surface.ROTATION_90
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT -> Surface.ROTATION_180
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE -> Surface.ROTATION_270
                else -> null
            }
        )

        val timerLeft = if (s.keepOn && s.timerEndsAt > 0)
            ((s.timerEndsAt - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0) else null
        val note = when {
            !screen.canOverlay && rotationMode != RotationMode.SYSTEM -> "Allow \"Display over other apps\" for rotation control."
            rulesLive && !apps.permitted -> "Allow \"Usage access\" in Settings so app rules know which app is open."
            s.needsCamera && !hasCameraPermission -> "Camera permission is needed for face features."
            else -> cameraNote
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
            nextLookSec = if (screenOn && cameraUsable && !luxDark && (lookForAwake || lookForRotation))
                ((interval * 1000L - (now - lastLookAt)) / 1000).toInt().coerceAtLeast(0) else null,
            proximityNear = tilt.proximityNear,
            phoneUpAngle = edge?.times(90),
            phoneFlat = t != null && t !in 35..145,
            motionThreshold = tilt.threshold,
            faceSecondsAgo = if (lastFaceAt > 0) ((now - lastFaceAt) / 1000).toInt() else null,
            eyesOpen = eyesOpen,
            headAngle = headAngle,
            orientationLabel = orientationLabel(orientation),
            rotationMode = rotationMode,
            foregroundApp = pkg,
            foregroundLabel = appLabel,
            appRuleActive = rule != null,
            timerLeftSec = timerLeft,
            note = note,
        )
        StatusStore.flow.value = status
        updateNotification(status, s, faceKnown = head != null && headAngle != null && now - headSeenAt < HEAD_MEMORY_MS)
    }

    private fun orientationForHead(angle: Int?, swap: Boolean): Int = when (angle) {
        null, 0 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        90 -> if (swap) ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        180 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        else -> if (swap) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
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
     * A channel's importance can't change after it's made, so there is one per look:
     * no status bar icon (min), low (Silent section) and high (top of the shade, still silent).
     */
    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("awake") // from earlier versions
        fun channel(id: String, name: String, importance: Int, desc: String) = NotificationChannel(id, name, importance).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            description = desc
        }
        nm.createNotificationChannels(listOf(
            channel(CH_MIN, "Status (no status bar icon)", NotificationManager.IMPORTANCE_MIN,
                "Used while the status bar icon is hidden"),
            channel(CH_LOW, "Status (low priority)", NotificationManager.IMPORTANCE_LOW,
                "In the Silent section of the shade"),
            channel(CH_HIGH, "Status (high priority)", NotificationManager.IMPORTANCE_DEFAULT,
                "Near the top of the shade, without sound"),
        ))
    }

    private fun channelFor(s: Settings, awake: Boolean): String {
        val icon = s.notifIcon == NotifIcon.ALWAYS || (s.notifIcon == NotifIcon.WHILE_AWAKE && awake)
        return when {
            !icon -> CH_MIN
            s.notifHighPriority -> CH_HIGH
            else -> CH_LOW
        }
    }

    private fun screenTimeoutText(): String {
        val ms = SysSettings.System.getInt(contentResolver, SysSettings.System.SCREEN_OFF_TIMEOUT, 30_000)
        return if (ms >= 60_000) "${ms / 60_000} min" else "${ms / 1000} s"
    }

    private fun updateNotification(st: Status, s: Settings, faceKnown: Boolean) {
        val title = when {
            st.awake -> "Screen staying on"
            else -> "Screen sleeps normally"
        }
        val short = if (st.awake) st.reasons.joinToString(" · ") else "Sleeps after ${screenTimeoutText()} without a touch"
        val lines = buildList {
            add(if (st.awake) "Kept on by: ${st.reasons.joinToString(", ")}" else "Nothing is keeping it on (sleeps after ${screenTimeoutText()})")
            st.timerLeftSec?.let { add("Timer: %d:%02d left".format(it / 60, it % 60)) }
            if (st.foregroundLabel != null) {
                val pkg = st.foregroundApp!!
                val rule = s.ruleFor(pkg)
                add(
                    "App: ${st.foregroundLabel}" + if (rule == null) " (no rule)" else " (${s.ruleSource(pkg)}: " +
                        listOfNotNull(rule.rotation?.label, "keep on".takeIf { rule.keepOn }).joinToString(", ").ifEmpty { "default" } + ")"
                )
            }
            add(
                "Rotation: " + when (st.rotationMode) {
                    RotationMode.SYSTEM -> "not controlled"
                    RotationMode.AUTO -> "auto-rotate"
                    RotationMode.PORTRAIT -> "locked portrait"
                    RotationMode.FACE -> "${st.orientationLabel}, " +
                        if (faceKnown) "following your face" else "following gravity until it sees you"
                } + if (st.appRuleActive && st.rotationMode != RotationMode.SYSTEM) " (app rule)" else ""
            )
            if (s.faceMode || st.rotationMode == RotationMode.FACE) {
                add(
                    "Face: " + when {
                        st.dark -> "too dark to see" + (st.lux?.let { " (%.0f lux)".format(it) } ?: "")
                        st.faceSecondsAgo == null -> "not seen yet"
                        st.faceSecondsAgo < 2 -> "seen just now" + (if (st.eyesOpen == false) ", eyes closed" else "")
                        else -> "seen ${st.faceSecondsAgo} s ago"
                    }
                )
            }
            if (st.tiltDeg != null && st.holdState != null) add("Phone: ${st.tiltDeg}°, ${st.holdState.lowercase()}")
            st.note?.let { add(it) }
        }
        val n = NotifContent(title, short, lines.joinToString("\n"), st.awake)
        // Rebuild only when something shown changes (text, look settings, or the buttons' labels).
        val key = listOf(n, s.notifIcon, s.notifHighPriority, s.notifStateIcon, s.notifDetails, s.notifButtons,
            s.notifOnLockScreen, s.keepOn, st.rotationMode)
        if (key == lastNotifKey) return
        lastNotifKey = key
        lastNotif = n
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(n))
    }

    private data class NotifContent(val title: String, val short: String, val details: String, val awake: Boolean)

    private fun buildNotification(n: NotifContent): Notification {
        val s = SettingsStore.value
        fun action(a: String, code: Int) = PendingIntent.getService(this, code,
            Intent(this, AwakeService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val rotation = StatusStore.flow.value.rotationMode
        val nextRotation = RotationMode.entries[(rotation.ordinal + 1) % RotationMode.entries.size]
        val b = NotificationCompat.Builder(this, channelFor(s, n.awake))
            .setSmallIcon(if (s.notifStateIcon && !n.awake) R.drawable.ic_sleep else R.drawable.ic_awake)
            .setContentTitle(n.title)
            .setContentText(n.short)
            .setContentIntent(open)
            .setVisibility(if (s.notifOnLockScreen) NotificationCompat.VISIBILITY_PUBLIC else NotificationCompat.VISIBILITY_SECRET)
            .setPriority(
                when (channelFor(s, n.awake)) {
                    CH_MIN -> NotificationCompat.PRIORITY_MIN
                    CH_HIGH -> NotificationCompat.PRIORITY_DEFAULT
                    else -> NotificationCompat.PRIORITY_LOW
                }
            )
        if (s.notifDetails && n.details.isNotEmpty()) b.setStyle(NotificationCompat.BigTextStyle().bigText(n.details))
        if (s.notifButtons) {
            b.addAction(0, if (s.keepOn) "Stop keeping on" else "Keep on", action(ACTION_KEEP, 1))
                .addAction(0, "Rotate: ${nextRotation.label}", action(ACTION_ROTATE, 2))
                .addAction(0, "All off", action(ACTION_OFF, 3))
        }
        return b
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
