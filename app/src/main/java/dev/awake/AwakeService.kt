package dev.awake

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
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
import android.util.Log
import android.view.Surface
import android.service.quicksettings.TileService
import android.content.ComponentName
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Runs while any feature is on. Every second it decides whether the screen should be kept on
 * and which way it should face, from: the manual switch (with timer), charging, the tilt of
 * the phone, and the last time the front camera saw your face.
 */
class AwakeService : LifecycleService() {

    companion object {
        private const val CHANNEL = "awake"
        private const val NOTIF_ID = 1
        private const val ACTION_OFF = "dev.awake.OFF"
        private const val TAG = "Awake"
        /** Below this the front camera can't make out a face, so don't bother opening it. */
        private const val DARK_LUX = 3f

        /** Starts the service if a feature needs it; it stops itself when none does. */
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
    private var fgTypes = -1
    private var cameraNote: String? = null
    private var lastNotifText = ""

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOn = false; face.cancel() }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> screenOn = true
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
        if (intent?.action == ACTION_OFF) {
            SettingsStore.update {
                it.copy(keepOn = false, timerEndsAt = 0, whileCharging = false, tiltMode = false,
                    faceMode = false, rotation = RotationMode.SYSTEM)
            }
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

    private val hasCameraPermission
        get() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** (Re)enters the foreground, including the camera type only when the camera is needed and allowed. */
    private fun goForeground() {
        val wantCamera = settings.needsCamera && hasCameraPermission
        if (Build.VERSION.SDK_INT < 34) {
            if (fgTypes == -1) startForeground(NOTIF_ID, buildNotification(""))
            fgTypes = 0
            return
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (wantCamera) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (types == fgTypes) return
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(lastNotifText), types)
            fgTypes = types
            cameraNote = null
        } catch (e: Exception) {
            // Android 14+ only lets the camera be used from here if the app was open when it started.
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(lastNotifText),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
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
            headAngle = r.headAngle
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

        // Sensors only while the screen is on.
        val watchMotion = s.tiltMode || s.heldMode || (s.faceMode && s.darkFallback)
        // The light sensor rides along with the motion sensors; face mode wants it to skip pointless dark looks.
        if (screenOn && (watchMotion || s.needsCamera)) tilt.start() else tilt.stop()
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
            Log.d(TAG, "awake=$awake reasons=$reasons tilt=$t resting=$resting lux=$lux dark=$dark motion=${tilt.motion}")
            lastReasons = reasons
        }

        // Look for a face when it matters: to decide on staying awake, or to set the rotation.
        // Not when the light sensor already says it's too dark to see anything.
        val needLook = screenOn && cameraUsable && !luxDark &&
            (s.rotation == RotationMode.FACE || (s.faceMode && others.isEmpty()))
        if (needLook && !face.isLooking && now - lastLookAt >= s.faceIntervalSec * 1000L) {
            lastLookAt = now
            face.look()
        }

        val orientation = when (s.rotation) {
            RotationMode.SYSTEM -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            RotationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            RotationMode.FACE -> orientationForHead(headAngle, s.swapSides)
        }
        screen.apply(awake, orientation)
        // Also set the system rotation lock: the only thing large screens (the inner display) obey.
        screen.lockRotation(
            when (orientation) {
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
            !screen.canOverlay && s.rotation != RotationMode.SYSTEM -> "Allow \"Display over other apps\" for rotation control."
            s.needsCamera && !hasCameraPermission -> "Camera permission is needed for face features."
            else -> cameraNote
        }
        StatusStore.flow.value = Status(
            running = true,
            awake = awake,
            reasons = reasons,
            tiltDeg = t,
            holdState = if (watchMotion && t != null) (if (resting) "Resting on a surface" else "In your hand") else null,
            motion = tilt.motion,
            lux = lux,
            dark = s.faceMode && dark,
            cameraBrightness = lastBrightness,
            faceSecondsAgo = if (lastFaceAt > 0) ((now - lastFaceAt) / 1000).toInt() else null,
            eyesOpen = eyesOpen,
            headAngle = headAngle,
            orientationLabel = orientationLabel(orientation),
            timerLeftSec = timerLeft,
            note = note,
        )
        updateNotification(
            if (awake) "Keeping screen on: ${reasons.joinToString()}" +
                (timerLeft?.let { " (${it / 60}:${"%02d".format(it % 60)} left)" } ?: "")
            else "Screen will sleep normally"
        )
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
        else -> "System"
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Awake status", NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val off = PendingIntent.getService(this, 1, Intent(this, AwakeService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_awake)
            .setContentTitle("Awake")
            .setContentText(text.ifEmpty { "Running" })
            .setContentIntent(open)
            .addAction(0, "Turn all off", off)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        if (text == lastNotifText) return
        lastNotifText = text
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }
}
