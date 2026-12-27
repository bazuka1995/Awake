package dev.awake

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class RotationMode(val label: String) {
    /** Leave rotation alone. */
    SYSTEM("System"),
    /** Turn the phone and the screen follows gravity (Android's auto-rotate). */
    AUTO("Auto-rotate"),
    PORTRAIT("Portrait"),
    /** Follow which way your eyes are, not which way is down. */
    FACE("Follow face"),
}

/** When the status notification shows its icon in the status bar. */
enum class DriveFrequency(val label: String) { ON_CHANGE("On change"), DAILY("Daily"), WEEKLY("Weekly") }
enum class IslandCaffeinate(val label: String) { OFF("Off"), WHILE_ON("While on"), ALWAYS("Always") }
enum class NotifIcon(val label: String) { ALWAYS("Always"), WHILE_AWAKE("While on"), NEVER("Never") }

/** What Awake does while one app is in front. [rotation] null = use the default from the Rotate tab. */
data class AppRule(val rotation: RotationMode? = null, val keepOn: Boolean = false)

/** One rule shared by a group of apps, e.g. all video apps. An app's own rule overrides its preset. */
data class Preset(val id: String, val name: String, val rule: AppRule, val apps: Set<String>)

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
    /** After you change rotation yourself, Awake leaves it alone this many minutes. */
    val rotationPauseMin: Int = 5,
    /** Follow face: matching camera checks in a row before the screen turns to a new direction. */
    val rotationConfirmLooks: Int = 2,
    /** Follow face, phone upright: when the camera and gravity disagree the camera wins (reading lying on your side).
     *  Off: gravity wins while upright, and the camera only decides with the phone flat (e.g. held above you). */
    val faceBeatsGravity: Boolean = true,
    /** Proximity covered in the dark: in a pocket or bag (or the sensor is covered), so nothing automatic keeps it on. */
    val pocketDetection: Boolean = true,
    /** Automation commands are only obeyed with this token (any app can send a broadcast). Made once, on first start. */
    val automationToken: String = "",
    /** Broadcast dev.awake.STATE (what keeps the screen on, the app in front). Off: other apps can't listen in. */
    val stateBroadcast: Boolean = false,
    /** Also write the detailed look-by-look log to a file, to share or read over USB later (see [Diag]). */
    val diagnostics: Boolean = false,

    /** Per-app rules, by package name. */
    val appRules: Map<String, AppRule> = emptyMap(),
    /** Rules shared by groups of apps. */
    val presets: List<Preset> = emptyList(),
    /** Master switch for all app rules ("All off" turns it off). */
    val appRulesOn: Boolean = true,
    /** Keep a status notification up even when nothing is switched on. */
    val statusNotification: Boolean = true,
    val notifIcon: NotifIcon = NotifIcon.WHILE_AWAKE,
    /** Status bar icon changes with what is happening (eye = kept on, moon = sleeps normally). */
    val notifStateIcon: Boolean = true,
    val notifDetails: Boolean = true,
    val notifButtons: Boolean = true,
    val notifOnLockScreen: Boolean = true,
    /** Ask Android 16+ to show the status as a Live Update chip in the status bar (and in islands that show them). */
    val notifLiveUpdate: Boolean = false,
    /** Show the status in the Essentials Island (through the Tasker Island Integration app) instead of a status bar icon. */
    val islandEnabled: Boolean = false,
    /** Let Android back the settings up to your Google account (see [CloudBackupAgent]). */
    val cloudBackup: Boolean = true,
    /** Google Drive backup: the signed-in account's email ("" = not signed in), and how often to back up. */
    val driveAccount: String = "",
    val driveFrequency: DriveFrequency = DriveFrequency.ON_CHANGE,
    /** The token Tasker Island Integration shows in its settings (its commands are ignored without it). */
    val islandToken: String = "",
    /** Sent with the Island's buttons and checked when a tap comes back, so other apps can't fake taps. */
    val islandSecret: String = "",
    /** Caffeinate as a pill of its own in the Island. */
    val islandCaffeinate: IslandCaffeinate = IslandCaffeinate.WHILE_ON,
    /** Essentials draws Awake's pills on a light chip (its per-app setting): send black icons to match its black text. */
    val islandChip: Boolean = false,
    /** Island pills show just the icon for what's happening (Caffeinate's adds its end time). Off: icon and text. */
    val islandIconOnly: Boolean = true,
    /** Caffeinate ends (with its timer) when the screen is turned off. */
    val caffeinateOffWithScreen: Boolean = true,
    /** Falling asleep also ends Caffeinate; otherwise it only pauses playback and the screen stays on. */
    val asleepEndsCaffeinate: Boolean = true,

    /** Dim the screen for a few seconds before letting it sleep; a touch or a look cancels. */
    val warnBeforeSleep: Boolean = true,
    val warnSec: Int = 5,
    /** From the setup wizard: wobble above this counts as "in a hand". 0 = use [motionSensitivity]. */
    val customMotionThreshold: Float = 0f,

    /** Falling asleep: eyes closed this long while something plays = pause it and let the screen sleep. */
    val asleepMode: Boolean = false,
    val asleepSec: Int = 60,

    /** Inner (unfolded) screen: its own rotation (null = same as folded) and an optional keep-on. */
    val unfoldedRotation: RotationMode? = null,
    val unfoldedKeepOn: Boolean = false,

    /** Battery guard: no camera checks below [minBattery]% or when the phone is hot. */
    val batteryGuard: Boolean = false,
    val minBattery: Int = 20,

    val schedules: List<Schedule> = emptyList(),
    /** Master switch for schedules ("All off" turns it off). */
    val schedulesOn: Boolean = true,
    /** Last known location, for sunrise and sunset. */
    val lat: Double? = null,
    val lon: Double? = null,
) {
    companion object {
        /** "Check every" choices, in seconds. */
        val FACE_INTERVALS = listOf(2, 3, 5, 10, 15, 20, 30, 45, 60, 120, 180, 300)
    }

    private val anyRules get() = appRules.isNotEmpty() || presets.any { it.apps.isNotEmpty() }
    val needsService get() = keepOn || whileCharging || tiltMode || heldMode || faceMode || asleepMode ||
        rotation != RotationMode.SYSTEM || (appRulesOn && anyRules) || statusNotification ||
        unfoldedKeepOn || unfoldedRotation != null || (schedulesOn && schedules.any { it.enabled }) ||
        // The Island's "Always" Caffeinate pill is there to start Caffeinate, so it stays while nothing else is on.
        alwaysRunsForIsland
    val alwaysRunsForIsland get() = islandEnabled && islandCaffeinate == IslandCaffeinate.ALWAYS
    val needsCamera get() = faceMode || asleepMode || rotation == RotationMode.FACE || unfoldedRotation == RotationMode.FACE ||
        liveRules.any { it.rotation == RotationMode.FACE } || liveChanges.any { it.usesCamera }

    // What's in use, for the screens: a setting only shows while something that's switched on uses it.
    /** App rules that can take effect: the master switch is on, and a preset has apps in it. */
    private val liveRules get() = if (!appRulesOn) emptyList() else
        appRules.values + presets.filter { it.apps.isNotEmpty() }.map { it.rule }
    /** What the schedules that are switched on change. */
    private val liveChanges get() = if (!schedulesOn) emptyList() else schedules.filter { it.enabled }.map { it.changes }
    /** Follow face is used somewhere: as the rotation, unfolded, in an app rule or a schedule. */
    val usesFaceRotation get() = rotation == RotationMode.FACE || unfoldedRotation == RotationMode.FACE ||
        liveRules.any { it.rotation == RotationMode.FACE } || liveChanges.any { it.rotation == RotationMode.FACE }
    /** Awake changes the rotation somewhere. */
    val controlsRotation get() = rotation != RotationMode.SYSTEM || (unfoldedRotation ?: RotationMode.SYSTEM) != RotationMode.SYSTEM ||
        liveRules.any { it.rotation != null } || liveChanges.any { it.rotation != null }
    /** What tells "in your hand" from "put down" (the wobble settings), by name. The angle only does with [ignoreResting]. */
    val handUsers get() = buildList {
        if (tiltMode && ignoreResting) add("the angle")
        if (heldMode) add("holding it")
        if (faceMode && darkFallback) add("Eye presence in the dark")
        if (asleepMode) add("Falling asleep")
        if (liveChanges.any { (it.tiltMode == true && ignoreResting) || it.heldMode == true ||
                (it.faceMode == true && darkFallback) || it.asleepMode == true }) add("a schedule")
    }
    /** Something pocket detection can stop: an automatic reason to stay on, or the camera. */
    val pocketMatters get() = whileCharging || unfoldedKeepOn || tiltMode || heldMode || needsCamera ||
        liveChanges.any { it.tiltMode == true || it.heldMode == true }

    // Features in use, by your own switch or by a schedule that turns them on: their settings show for either.
    val usesEyes get() = faceMode || liveChanges.any { it.faceMode == true }
    val usesAsleep get() = asleepMode || liveChanges.any { it.asleepMode == true }
    val usesAngle get() = tiltMode || liveChanges.any { it.tiltMode == true }

    // Settings that cover or contradict each other. The screens switch one off while the other is on; the service needs
    // no rule for them (every reason to stay on simply adds up), so a schedule or a macro can't get stuck on this.
    /** "Holding it" already keeps it on at every angle, unless a schedule switches that off for a while. */
    val darkHandCovered get() = heldMode && liveChanges.none { it.heldMode == false }
    /** The angle adds nothing then, except for a phone at rest (on a stand) with [ignoreResting] off. */
    val angleCovered get() = darkHandCovered && ignoreResting
    /** The angle can't be switched on (switching it off always works). */
    val angleBlocked get() = angleCovered && !tiltMode
    /** "At any angle" would undo the angle range: it can't be switched on while the angle limits it. */
    val heldBlocked get() = tiltMode && ignoreResting && !heldMode

    /**
     * How long a sighting keeps the screen on: the grace time, or long enough to reach the next check when those are
     * further apart (twice as far while the phone is [warm]).
     */
    fun faceHoldSec(warm: Boolean = false) = maxOf(faceGraceSec, faceIntervalSec * (if (warm) 2 else 1) + 6)

    /** How long closed eyes take to count as asleep: it needs two checks in a row, so at least the time between them. */
    val asleepAfterSec get() = maxOf(asleepSec, faceIntervalSec)

    /** These settings with a schedule's changes applied on top. */
    fun with(o: Overrides) = copy(
        keepOn = o.keepOn ?: keepOn, faceMode = o.faceMode ?: faceMode, asleepMode = o.asleepMode ?: asleepMode,
        heldMode = o.heldMode ?: heldMode, tiltMode = o.tiltMode ?: tiltMode, rotation = o.rotation ?: rotation,
        // A schedule's rotation applies to the inner screen too.
        unfoldedRotation = if (o.rotation != null) null else unfoldedRotation,
    )

    /** Wobble threshold in use. */
    val motionThreshold get() = if (customMotionThreshold > 0f) customMotionThreshold
        else when (motionSensitivity) { 0 -> 0.03f; 2 -> 0.008f; else -> 0.015f }
    val rulesLive get() = appRulesOn && anyRules

    /** The rule for an app: its own, else its preset's. */
    fun ruleFor(pkg: String): AppRule? = appRules[pkg] ?: presets.firstOrNull { pkg in it.apps }?.rule

    /** Where an app's rule comes from, for display: "own rule", a preset's name, or null. */
    fun ruleSource(pkg: String): String? =
        if (pkg in appRules) "own rule" else presets.firstOrNull { pkg in it.apps }?.name

    /** Everything off (rules and settings kept for next time). */
    fun allOff() = copy(keepOn = false, timerEndsAt = 0, whileCharging = false, tiltMode = false, heldMode = false,
        faceMode = false, rotation = RotationMode.SYSTEM, appRulesOn = false, asleepMode = false,
        unfoldedKeepOn = false, unfoldedRotation = null, schedulesOn = false)

    /** Undoes [allOff]: everything it switches off, as it was in [s]. Anything else stays as it is now. */
    fun switchesFrom(s: Settings) = copy(keepOn = s.keepOn, timerEndsAt = s.timerEndsAt, whileCharging = s.whileCharging,
        tiltMode = s.tiltMode, heldMode = s.heldMode, faceMode = s.faceMode, rotation = s.rotation, appRulesOn = s.appRulesOn,
        asleepMode = s.asleepMode, unfoldedKeepOn = s.unfoldedKeepOn, unfoldedRotation = s.unfoldedRotation, schedulesOn = s.schedulesOn)
}

object SettingsStore {
    private lateinit var sp: SharedPreferences
    private val state = MutableStateFlow(Settings())
    val flow: StateFlow<Settings> = state.asStateFlow()
    val value get() = state.value

    fun init(context: Context) {
        if (::sp.isInitialized) return
        sp = context.getSharedPreferences("awake", Context.MODE_PRIVATE)
        load(context)
    }

    private fun load(context: Context) {
        val d = Settings()
        // Typed reads that fall back to the default when a value has another type (an old or hand-edited backup):
        // SharedPreferences' own getters would throw, and every start of the app with them.
        val all = sp.all
        fun b(k: String, def: Boolean) = all[k] as? Boolean ?: def
        fun i(k: String, def: Int) = all[k] as? Int ?: def
        fun l(k: String, def: Long) = all[k] as? Long ?: def
        fun f(k: String, def: Float) = all[k] as? Float ?: def
        fun str(k: String) = all[k] as? String
        state.value = Settings(
            keepOn = b("keepOn", d.keepOn),
            timerMinutes = i("timerMinutes", d.timerMinutes),
            timerEndsAt = l("timerEndsAt", d.timerEndsAt),
            whileCharging = b("whileCharging", d.whileCharging),
            tiltMode = b("tiltMode", d.tiltMode),
            tiltMin = i("tiltMin", d.tiltMin),
            tiltMax = i("tiltMax", d.tiltMax),
            ignoreResting = b("ignoreResting", d.ignoreResting),
            restSec = i("restSec", d.restSec),
            heldMode = b("heldMode", d.heldMode),
            motionSensitivity = i("motionSensitivity", d.motionSensitivity),
            faceMode = b("faceMode", d.faceMode),
            requireEyesOpen = b("requireEyesOpen", d.requireEyesOpen),
            faceIntervalSec = i("faceIntervalSec", d.faceIntervalSec).let { v -> Settings.FACE_INTERVALS.minBy { kotlin.math.abs(it - v) } },
            faceGraceSec = i("faceGraceSec", d.faceGraceSec),
            darkFallback = b("darkFallback", d.darkFallback),
            rotation = rotationOf(str("rotation")) ?: d.rotation,
            swapSides = b("swapSides", d.swapSides),
            rotationPauseMin = i("rotationPauseMin", d.rotationPauseMin),
            rotationConfirmLooks = i("rotationConfirmLooks", d.rotationConfirmLooks),
            faceBeatsGravity = b("faceBeatsGravity", d.faceBeatsGravity),
            pocketDetection = b("pocketDetection", d.pocketDetection),
            automationToken = str("automationToken")?.ifEmpty { null } ?: newToken().also { sp.edit { putString("automationToken", it) } },
            stateBroadcast = b("stateBroadcast", d.stateBroadcast),
            diagnostics = b("diagnostics", d.diagnostics),
            appRules = decodeRules(str("appRules")),
            presets = decodePresets(str("presets")),
            appRulesOn = b("appRulesOn", d.appRulesOn),
            statusNotification = b("statusNotification", d.statusNotification),
            notifIcon = NotifIcon.entries.firstOrNull { it.name == str("notifIcon") } ?: d.notifIcon,
            notifStateIcon = b("notifStateIcon", d.notifStateIcon),
            notifDetails = b("notifDetails", d.notifDetails),
            notifButtons = b("notifButtons", d.notifButtons),
            notifOnLockScreen = b("notifOnLockScreen", d.notifOnLockScreen),
            notifLiveUpdate = b("notifLiveUpdate", d.notifLiveUpdate),
            islandEnabled = b("islandEnabled", d.islandEnabled),
            islandChip = b("islandChip", d.islandChip),
            islandIconOnly = b("islandIconOnly", d.islandIconOnly),
            islandCaffeinate = IslandCaffeinate.entries.firstOrNull { it.name == str("islandCaffeinate") } ?: d.islandCaffeinate,
            cloudBackup = b("cloudBackup", d.cloudBackup),
            driveAccount = str("driveAccount") ?: d.driveAccount,
            driveFrequency = DriveFrequency.entries.firstOrNull { it.name == str("driveFrequency") } ?: d.driveFrequency,
            islandToken = str("islandToken") ?: d.islandToken,
            islandSecret = str("islandSecret")?.ifEmpty { null } ?: newToken().also { sp.edit { putString("islandSecret", it) } },
            caffeinateOffWithScreen = b("caffeinateOffWithScreen", d.caffeinateOffWithScreen),
            asleepEndsCaffeinate = b("asleepEndsCaffeinate", d.asleepEndsCaffeinate),
            warnBeforeSleep = b("warnBeforeSleep", d.warnBeforeSleep),
            warnSec = i("warnSec", d.warnSec),
            customMotionThreshold = f("customMotionThreshold", d.customMotionThreshold),
            asleepMode = b("asleepMode", d.asleepMode),
            asleepSec = i("asleepSec", d.asleepSec),
            unfoldedRotation = rotationOf(str("unfoldedRotation")),
            unfoldedKeepOn = b("unfoldedKeepOn", d.unfoldedKeepOn),
            batteryGuard = b("batteryGuard", d.batteryGuard),
            minBattery = i("minBattery", d.minBattery),
            schedules = ScheduleJson.decode(str("schedules")),
            schedulesOn = b("schedulesOn", d.schedulesOn),
            lat = str("lat")?.toDoubleOrNull(),
            lon = str("lon")?.toDoubleOrNull(),
        )
        Diag.init(context, state.value.diagnostics)
    }

    @Synchronized
    fun update(transform: (Settings) -> Settings) {
        val s = transform(state.value)
        sp.edit {
            putBoolean("keepOn", s.keepOn)
            putInt("timerMinutes", s.timerMinutes)
            putLong("timerEndsAt", s.timerEndsAt)
            putBoolean("whileCharging", s.whileCharging)
            putBoolean("tiltMode", s.tiltMode)
            putInt("tiltMin", s.tiltMin)
            putInt("tiltMax", s.tiltMax)
            putBoolean("ignoreResting", s.ignoreResting)
            putInt("restSec", s.restSec)
            putBoolean("heldMode", s.heldMode)
            putInt("motionSensitivity", s.motionSensitivity)
            putBoolean("faceMode", s.faceMode)
            putBoolean("requireEyesOpen", s.requireEyesOpen)
            putInt("faceIntervalSec", s.faceIntervalSec)
            putInt("faceGraceSec", s.faceGraceSec)
            putBoolean("darkFallback", s.darkFallback)
            putString("rotation", s.rotation.name)
            putBoolean("swapSides", s.swapSides)
            putInt("rotationPauseMin", s.rotationPauseMin)
            putInt("rotationConfirmLooks", s.rotationConfirmLooks)
            putBoolean("faceBeatsGravity", s.faceBeatsGravity)
            putBoolean("pocketDetection", s.pocketDetection)
            putString("automationToken", s.automationToken)
            putBoolean("stateBroadcast", s.stateBroadcast)
            putBoolean("diagnostics", s.diagnostics)
            putString("appRules", encodeRules(s.appRules))
            putString("presets", encodePresets(s.presets))
            putBoolean("appRulesOn", s.appRulesOn)
            putBoolean("statusNotification", s.statusNotification)
            putString("notifIcon", s.notifIcon.name)
            putBoolean("notifStateIcon", s.notifStateIcon)
            putBoolean("notifDetails", s.notifDetails)
            putBoolean("notifButtons", s.notifButtons)
            putBoolean("notifOnLockScreen", s.notifOnLockScreen)
            putBoolean("notifLiveUpdate", s.notifLiveUpdate)
            putBoolean("islandEnabled", s.islandEnabled)
            putBoolean("islandChip", s.islandChip)
            putBoolean("islandIconOnly", s.islandIconOnly)
            putString("islandCaffeinate", s.islandCaffeinate.name)
            putBoolean("cloudBackup", s.cloudBackup)
            putString("driveAccount", s.driveAccount)
            putString("driveFrequency", s.driveFrequency.name)
            putString("islandToken", s.islandToken)
            putString("islandSecret", s.islandSecret)
            putBoolean("caffeinateOffWithScreen", s.caffeinateOffWithScreen)
            putBoolean("asleepEndsCaffeinate", s.asleepEndsCaffeinate)
            putBoolean("warnBeforeSleep", s.warnBeforeSleep)
            putInt("warnSec", s.warnSec)
            putFloat("customMotionThreshold", s.customMotionThreshold)
            putBoolean("asleepMode", s.asleepMode)
            putInt("asleepSec", s.asleepSec)
            putString("unfoldedRotation", s.unfoldedRotation?.name)
            putBoolean("unfoldedKeepOn", s.unfoldedKeepOn)
            putBoolean("batteryGuard", s.batteryGuard)
            putInt("minBattery", s.minBattery)
            putString("schedules", ScheduleJson.encode(s.schedules))
            putBoolean("schedulesOn", s.schedulesOn)
            putString("lat", s.lat?.toString())
            putString("lon", s.lon?.toString())
        }
        state.value = s
        if (s.diagnostics != Diag.on) Diag.setOn(s.diagnostics)
    }

    /**
     * Not backed up: whether Caffeinate is on right now and its timer belong to this moment, not to your setup; the Drive
     * account and the Island's secret belong to this install (the secret changes with every Island tap).
     */
    private val NOT_BACKED_UP = setOf("keepOn", "timerEndsAt", "driveAccount", "islandSecret")

    /** Every setting (app rules, schedules and presets included) as JSON, to save to a file. */
    @Synchronized
    fun export(): String {
        val out = JSONObject()
        sp.all.forEach { (k, v) ->
            if (k in NOT_BACKED_UP || v == null) return@forEach
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> return@forEach }
            out.put(k, JSONObject().put("t", t).put("v", v))
        }
        return JSONObject().put("app", "dev.awake").put("version", 1).put("settings", out).toString(2)
    }

    /** Replaces every setting with a backup from [export]. Returns false (and changes nothing) if it isn't one. */
    @Synchronized
    fun import(context: Context, json: String): Boolean {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return false
        if (root.optString("app") != "dev.awake") return false
        val settings = root.optJSONObject("settings")?.takeIf { it.length() > 0 } ?: return false
        // Kept from this phone: the Drive sign-in and the Island secret, and the automation token unless the backup
        // has one (an empty one would let any app's commands through).
        val now = state.value
        val token = settings.optJSONObject("automationToken")?.optString("v").orEmpty().ifEmpty { now.automationToken }
        sp.edit {
            clear()
            if (now.driveAccount.isNotEmpty()) putString("driveAccount", now.driveAccount)
            putString("islandSecret", now.islandSecret)
            putString("automationToken", token)
            settings.keys().forEach { k ->
                if (k in NOT_BACKED_UP || k == "automationToken") return@forEach
                val o = settings.optJSONObject(k) ?: return@forEach
                when (o.optString("t")) {
                    "b" -> putBoolean(k, o.optBoolean("v"))
                    "i" -> putInt(k, o.optInt("v"))
                    "l" -> putLong(k, o.optLong("v"))
                    "f" -> putFloat(k, o.optDouble("v").toFloat())
                    "s" -> putString(k, o.optString("v"))
                }
            }
        }
        load(context)
        // Written back in this version's types: a value of the wrong type became its default when loading.
        update { it }
        return true
    }

    /** Caffeinate on if it's off and off if it's on, decided inside the update (two quick toggles can't both turn it on). */
    fun toggleKeepOn() = update {
        val on = !it.keepOn
        it.copy(keepOn = on, timerEndsAt = if (on && it.timerMinutes > 0) System.currentTimeMillis() + it.timerMinutes * 60_000L else 0)
    }

    /** Turns manual keep-on on or off, starting its timer if one is set. */
    fun setKeepOn(on: Boolean) = update {
        it.copy(
            keepOn = on,
            timerEndsAt = if (on && it.timerMinutes > 0) System.currentTimeMillis() + it.timerMinutes * 60_000L else 0,
        )
    }

    /** Caffeinate timer: [minutes] from now (0 = no limit), starting Caffeinate if it's off. */
    fun setTimer(minutes: Int) = update {
        it.copy(keepOn = true, timerMinutes = minutes,
            timerEndsAt = if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0)
    }

    fun setRule(pkg: String, rule: AppRule?) = update {
        it.copy(appRules = if (rule == null) it.appRules - pkg else it.appRules + (pkg to rule))
    }

    private fun rotationOf(name: String?) = RotationMode.entries.firstOrNull { it.name == name }

    private fun encodeRules(rules: Map<String, AppRule>) = JSONObject().apply {
        rules.forEach { (pkg, r) ->
            put(pkg, JSONObject().put("rotation", r.rotation?.name ?: "").put("keepOn", r.keepOn))
        }
    }.toString()

    fun setPreset(p: Preset) = update { s ->
        val i = s.presets.indexOfFirst { it.id == p.id }
        s.copy(presets = if (i < 0) s.presets + p else s.presets.toMutableList().also { it[i] = p })
    }

    fun removePreset(id: String) = update { s -> s.copy(presets = s.presets.filter { it.id != id }) }

    private fun ruleJson(r: AppRule) = JSONObject().put("rotation", r.rotation?.name ?: "").put("keepOn", r.keepOn)
    private fun ruleOf(o: JSONObject) = AppRule(rotationOf(o.optString("rotation")), o.optBoolean("keepOn"))

    private fun encodePresets(presets: List<Preset>) = JSONArray().apply {
        presets.forEach { p ->
            put(JSONObject().put("id", p.id).put("name", p.name).put("rule", ruleJson(p.rule)).put("apps", JSONArray(p.apps.toList())))
        }
    }.toString()

    private fun decodePresets(json: String?): List<Preset> = runCatching {
        val a = JSONArray(json ?: return emptyList())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val apps = o.getJSONArray("apps")
            Preset(o.getString("id"), o.getString("name"), ruleOf(o.getJSONObject("rule")),
                (0 until apps.length()).map { apps.getString(it) }.toSet())
        }
    }.getOrDefault(emptyList())

    private fun decodeRules(json: String?): Map<String, AppRule> = runCatching {
        val o = JSONObject(json ?: return emptyMap())
        o.keys().asSequence().associateWith { pkg ->
            val r = o.getJSONObject(pkg)
            AppRule(rotationOf(r.optString("rotation")), r.optBoolean("keepOn"))
        }
    }.getOrDefault(emptyMap())
}

/**
 * Built-in presets, offered with whichever of their apps are installed.
 * Video apps follow your face (rotate when you turn the phone, stay portrait lying on your side);
 * they keep the screen on themselves while playing, so a paused video can still sleep.
 * Photo apps also keep the screen on while you look.
 */
val BuiltInPresets = listOf(
    Preset(
        "video", "Video apps", AppRule(RotationMode.FACE),
        setOf(
            "com.google.android.youtube", "com.netflix.mediaclient", "au.com.kayosports", "com.disney.disneyplus",
            "au.com.stan.and", "com.amazon.avod.thirdpartyclient", "com.sbs.ondemand.android",
            "com.google.android.videos", "com.synology.dsvideo", "au.net.abc.iview", "com.binge.android",
            "com.plexapp.android", "org.videolan.vlc", "com.google.android.apps.youtube.kids",
        ),
    ),
    Preset(
        "photos", "Photo apps", AppRule(RotationMode.FACE, keepOn = true),
        setOf("com.google.android.apps.photos", "com.google.android.apps.photosgo", "com.synology.dsphoto"),
    ),
)

/** Status-card notes that a tab also explains: the tab leaves its own out while the card shows the same one. */
object StatusNote {
    const val OVERLAY = "Allow \"Display over other apps\" for rotation control."
    const val USAGE = "Allow \"Usage access\" so app rules know which app is open."
    const val CAMERA = "Allow the camera for face features."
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
    /** The camera is looking right now, and seconds until the next look (null = not scheduled). */
    val cameraActive: Boolean = false,
    val nextLookSec: Int? = null,
    val proximityNear: Boolean = false,
    /** Which edge of the phone points up by gravity: 0 top, 90 right, 180 bottom, 270 left; null while flat or unknown. */
    val phoneUpAngle: Int? = null,
    val phoneFlat: Boolean = false,
    /** Wobble above this counts as "in a hand". */
    val motionThreshold: Float = 0f,
    val faceSecondsAgo: Int? = null,
    /** When the face was last seen, by the clock (for "Saw you at …"). */
    val faceSeenAt: Long? = null,
    /** Eye presence: seconds the last sighting still keeps the screen on (null when it no longer does). */
    val faceHoldSec: Int? = null,
    val eyesOpen: Boolean? = null,
    /** Which way the user's head points, in degrees clockwise from the top of the phone. */
    val headAngle: Int? = null,
    val orientationLabel: String = "System",
    /** The rotation mode in effect right now, and whether an app rule chose it. */
    val rotationMode: RotationMode = RotationMode.SYSTEM,
    val foregroundApp: String? = null,
    val foregroundLabel: String? = null,
    val appRuleActive: Boolean = false,
    /** The app rule in effect chose the rotation (not only keep-on). */
    val ruleRotation: Boolean = false,
    /** Follow face: holding the screen the way your eyes are, whichever way the phone is turned. */
    val eyesHold: Boolean = false,
    /** Follow face: it saw which way your head points lately. */
    val faceFollowed: Boolean = false,
    /** Follow face with "Trust gravity while upright": the tilt decides right now, not the camera. */
    val followsTilt: Boolean = false,
    val timerLeftSec: Int? = null,
    val note: String? = null,
    /** Dimmed, about to let the screen sleep; seconds left. */
    val warningSec: Int? = null,
    /** Falling asleep: what it's seeing ("eyes closed 40 s, pausing at 60 s"). */
    val asleepText: String? = null,
    val unfolded: Boolean = false,
    val activeSchedules: List<String> = emptyList(),
    val activeScheduleIds: Set<String> = emptySet(),
    /** Why camera checks are paused by the battery guard, or null. */
    val batteryGuardReason: String? = null,
    /** Heat protection, when it is doing something. */
    val heat: String? = null,
    val battery: Int? = null,
    val cameraLooksToday: Int = 0,
    val cameraSecondsToday: Int = 0,
    /** You changed rotation yourself: seconds until Awake takes it back, or null. */
    val rotationHandsOffSec: Int? = null,
)

/** What an app rule is doing to the rotation right now: two words at most for the pill, a sentence, and an icon. */
data class RuleDoing(val text: String, val detail: String, val icon: Int)

/** Null when the rule in effect leaves rotation alone. Nothing here changes with every look: each change is resent. */
fun ruleDoing(st: Status): RuleDoing? {
    if (!st.ruleRotation || st.rotationMode == RotationMode.SYSTEM) return null
    if (st.rotationHandsOffSec != null) return RuleDoing("Overridden", "You rotated the screen yourself, so it's left to you for now", R.drawable.ic_apps)
    val sideways = st.phoneUpAngle == 90 || st.phoneUpAngle == 270
    return when (st.rotationMode) {
        RotationMode.SYSTEM -> null
        RotationMode.AUTO -> RuleDoing("Auto-rotate", "Turning the screen with the phone", R.drawable.ic_rotate)
        RotationMode.PORTRAIT -> if (sideways) RuleDoing("Keeping portrait", "The phone is on its side, but the screen stays portrait", R.drawable.ic_portrait)
            else RuleDoing("Portrait", "Locked to portrait", R.drawable.ic_portrait)
        RotationMode.FACE -> when {
            st.eyesHold -> {
                val way = if (st.orientationLabel.startsWith("Landscape")) "landscape" else if (st.orientationLabel == "Upside down") "upside down" else "portrait"
                RuleDoing(if (way == "upside down") "Upside down" else "Keeping $way", "Your eyes are turned with the phone, so the screen stays $way",
                    if (way == "landscape") R.drawable.ic_landscape else R.drawable.ic_portrait)
            }
            st.followsTilt -> RuleDoing("Following tilt", "The phone is upright, so the screen turns with it", R.drawable.ic_rotate)
            st.faceFollowed -> RuleDoing("Following face", "It sees you: the screen turns with the phone unless you lie down with it", R.drawable.ic_face)
            st.batteryGuardReason != null || st.heat?.contains("paused") == true ->
                RuleDoing("Camera paused", "Camera checks are paused, so the screen turns with the phone", R.drawable.ic_rotate)
            st.dark -> RuleDoing("Dark", "Too dark to see you, so the screen turns with the phone", R.drawable.ic_rotate)
            else -> RuleDoing("Searching", "It hasn't seen you lately, so the screen turns with the phone", R.drawable.ic_eye)
        }
    }
}

object StatusStore {
    val flow = MutableStateFlow(Status())
}

class AwakeApp : android.app.Application() {
    override fun onCreate() {
        super.onCreate()
        SettingsStore.init(this)
        EventLog.init(this)
        DriveBackup.start(this)
    }
}

/** A random token for automation commands: 10 letters and digits, easy to type into a macro. */
fun newToken(): String {
    val chars = "abcdefghjkmnpqrstuvwxyz23456789"
    val rnd = java.security.SecureRandom()
    return (1..10).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
}
