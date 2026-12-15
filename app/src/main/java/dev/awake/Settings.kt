package dev.awake

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RotationMode { SYSTEM, PORTRAIT, FACE }

data class Settings(
    /** Wakey-style: keep the screen on no matter what. */
    val keepOn: Boolean = false,
    /** Minutes the manual keep-on lasts; 0 = until turned off. */
    val timerMinutes: Int = 0,
    /** Wall-clock end of the current manual keep-on, 0 when none. */
    val timerEndsAt: Long = 0,
    val whileCharging: Boolean = false,

    /** Keep on while the phone is held between these tilt angles (0 = flat face up, 90 = upright, 180 = face down). */
    val tiltMode: Boolean = false,
    val tiltMin: Int = 20,
    val tiltMax: Int = 180,
    /** Don't count the angle once the phone has been perfectly still this long (it's on a table, not in a hand). */
    val ignoreResting: Boolean = true,
    val restSec: Int = 10,
    /** Keep on whenever the phone is moving like it's in a hand, at any angle. */
    val heldMode: Boolean = false,
    /** 0 low, 1 medium, 2 high: how small a wobble counts as "in a hand". */
    val motionSensitivity: Int = 1,

    /** Keep on while the front camera sees a face. */
    val faceMode: Boolean = false,
    val requireEyesOpen: Boolean = true,
    val faceIntervalSec: Int = 5,
    val faceGraceSec: Int = 15,
    /** When it's too dark for the camera, keep on while the phone moves like it's in a hand. */
    val darkFallback: Boolean = true,

    val rotation: RotationMode = RotationMode.SYSTEM,
    /** Flips the two landscape directions, in case Follow face turns the picture the wrong way. */
    val swapSides: Boolean = false,
) {
    val needsService get() = keepOn || whileCharging || tiltMode || heldMode || faceMode || rotation != RotationMode.SYSTEM
    val needsCamera get() = faceMode || rotation == RotationMode.FACE
}

object SettingsStore {
    private lateinit var sp: SharedPreferences
    private val state = MutableStateFlow(Settings())
    val flow: StateFlow<Settings> = state.asStateFlow()
    val value get() = state.value

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.getSharedPreferences("awake", Context.MODE_PRIVATE)
        val d = Settings()
        state.value = Settings(
            keepOn = sp.getBoolean("keepOn", d.keepOn),
            timerMinutes = sp.getInt("timerMinutes", d.timerMinutes),
            timerEndsAt = sp.getLong("timerEndsAt", d.timerEndsAt),
            whileCharging = sp.getBoolean("whileCharging", d.whileCharging),
            tiltMode = sp.getBoolean("tiltMode", d.tiltMode),
            tiltMin = sp.getInt("tiltMin", d.tiltMin),
            tiltMax = sp.getInt("tiltMax", d.tiltMax),
            ignoreResting = sp.getBoolean("ignoreResting", d.ignoreResting),
            restSec = sp.getInt("restSec", d.restSec),
            heldMode = sp.getBoolean("heldMode", d.heldMode),
            motionSensitivity = sp.getInt("motionSensitivity", d.motionSensitivity),
            faceMode = sp.getBoolean("faceMode", d.faceMode),
            requireEyesOpen = sp.getBoolean("requireEyesOpen", d.requireEyesOpen),
            faceIntervalSec = sp.getInt("faceIntervalSec", d.faceIntervalSec),
            faceGraceSec = sp.getInt("faceGraceSec", d.faceGraceSec),
            darkFallback = sp.getBoolean("darkFallback", d.darkFallback),
            rotation = runCatching { RotationMode.valueOf(sp.getString("rotation", null)!!) }.getOrDefault(d.rotation),
            swapSides = sp.getBoolean("swapSides", d.swapSides),
        )
    }

    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val s = transform(state.value)
        sp.edit()
            .putBoolean("keepOn", s.keepOn)
            .putInt("timerMinutes", s.timerMinutes)
            .putLong("timerEndsAt", s.timerEndsAt)
            .putBoolean("whileCharging", s.whileCharging)
            .putBoolean("tiltMode", s.tiltMode)
            .putInt("tiltMin", s.tiltMin)
            .putInt("tiltMax", s.tiltMax)
            .putBoolean("ignoreResting", s.ignoreResting)
            .putInt("restSec", s.restSec)
            .putBoolean("heldMode", s.heldMode)
            .putInt("motionSensitivity", s.motionSensitivity)
            .putBoolean("faceMode", s.faceMode)
            .putBoolean("requireEyesOpen", s.requireEyesOpen)
            .putInt("faceIntervalSec", s.faceIntervalSec)
            .putInt("faceGraceSec", s.faceGraceSec)
            .putBoolean("darkFallback", s.darkFallback)
            .putString("rotation", s.rotation.name)
            .putBoolean("swapSides", s.swapSides)
            .apply()
        state.value = s
    }

    /** Turns manual keep-on on or off, starting its timer if one is set. */
    fun setKeepOn(on: Boolean) = update {
        it.copy(
            keepOn = on,
            timerEndsAt = if (on && it.timerMinutes > 0) System.currentTimeMillis() + it.timerMinutes * 60_000L else 0,
        )
    }
}

/** Live readings published by the service for the UI. */
data class Status(
    val running: Boolean = false,
    val awake: Boolean = false,
    val reasons: List<String> = emptyList(),
    val tiltDeg: Int? = null,
    /** "In hand", "Resting" or null when motion isn't being watched. */
    val holdState: String? = null,
    val motion: Float = 0f,
    val lux: Float? = null,
    /** Too dark for the camera to see a face. */
    val dark: Boolean = false,
    /** Average brightness 0–255 of the last camera look. */
    val cameraBrightness: Int? = null,
    val faceSecondsAgo: Int? = null,
    val eyesOpen: Boolean? = null,
    /** Which way the user's head points, in degrees clockwise from the top of the phone. */
    val headAngle: Int? = null,
    val orientationLabel: String = "System",
    val timerLeftSec: Int? = null,
    val note: String? = null,
)

object StatusStore {
    val flow = MutableStateFlow(Status())
}

class AwakeApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
    }
}
