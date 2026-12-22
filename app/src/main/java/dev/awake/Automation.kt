package dev.awake

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Commands from MacroDroid, Tasker and the like: send a broadcast with action [ACTION] and any of these extras
 * (true / false / toggle can be given as text or as a boolean):
 *
 *  - keep_on       true | false | toggle     the big keep-on button
 *  - timer         minutes (0 = no timer)    used with keep_on
 *  - rotation      system | auto | portrait | face
 *  - eyes          true | false | toggle     keep on while looking
 *  - hand          true | false | toggle     keep on while in your hand
 *  - angle         true | false | toggle     keep on at certain angles
 *  - asleep        true | false | toggle     pause when you fall asleep
 *  - charging      true | false | toggle     keep on while charging
 *  - schedules     true | false | toggle
 *  - app_rules     true | false | toggle
 *  - all_off       anything                  turn everything off
 *
 * Awake also broadcasts [STATE] whenever what keeps the screen on changes, with extras
 * awake (boolean), reasons (text), rotation (system, auto, portrait or face) and app (package or empty).
 */
class CommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION = "dev.awake.COMMAND"
        const val STATE = "dev.awake.STATE"
        @Volatile private var lastIgnoredLogAt = 0L
    }

    override fun onReceive(context: Context, intent: Intent) {
        // Any app can send this: a malformed extra must not crash Awake (and its service with it).
        runCatching { handle(context, intent) }.onFailure { android.util.Log.w("Awake", "bad command", it) }
    }

    private fun handle(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        SettingsStore.init(context)
        EventLog.init(context)
        val x = intent.extras ?: return
        // Only your own macros know the token: anything else is ignored (and noted in the history).
        val token = SettingsStore.value.automationToken
        if (token.isEmpty() || x.getString("token") != token) {
            // Noted at most once a minute, so a flood of them can't push the real history out.
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastIgnoredLogAt == 0L || now - lastIgnoredLogAt > 60_000) {
                lastIgnoredLogAt = now
                EventLog.add(LogKind.WARN, "Ignored an automation command without the right token")
            }
            return
        }

        fun flag(key: String, current: Boolean): Boolean? {
            if (!x.containsKey(key)) return null
            return when (val v = x.get(key)) {
                is Boolean -> v
                else -> when (v?.toString()?.trim()?.lowercase()) {
                    "true", "on", "1", "yes" -> true
                    "false", "off", "0", "no" -> false
                    "toggle", "" -> !current
                    else -> null
                }
            }
        }

        // Calibration: look every second for this many minutes and log the angles (for tuning Follow face).
        x.get("debug_looks")?.toString()?.toIntOrNull()?.let { min ->
            AwakeService.debugLooksUntil = android.os.SystemClock.elapsedRealtime() + min.coerceIn(0, 15) * 60_000L
            EventLog.add(LogKind.INFO, "Calibration recording for $min min")
            return
        }
        if (x.containsKey("all_off")) {
            SettingsStore.update { it.allOff() }
            EventLog.add(LogKind.INFO, "Automation: everything off")
            AwakeService.sync(context)
            return
        }
        val before = SettingsStore.value
        SettingsStore.update { s ->
            var n = s
            x.get("timer")?.toString()?.toIntOrNull()?.let { n = n.copy(timerMinutes = it.coerceAtLeast(0)) }
            flag("keep_on", n.keepOn)?.let { on ->
                n = n.copy(keepOn = on, timerEndsAt = if (on && n.timerMinutes > 0) System.currentTimeMillis() + n.timerMinutes * 60_000L else 0)
            }
            x.getString("rotation")?.let { r ->
                RotationMode.entries.firstOrNull { it.name.equals(r.trim(), true) || it.label.equals(r.trim(), true) }
                    ?.let { n = if (AwakeService.isUnfolded(context) && n.unfoldedRotation != null) n.copy(unfoldedRotation = it) else n.copy(rotation = it) }
            }
            flag("eyes", n.faceMode)?.let { n = n.copy(faceMode = it) }
            flag("hand", n.heldMode)?.let { n = n.copy(heldMode = it) }
            flag("angle", n.tiltMode)?.let { n = n.copy(tiltMode = it) }
            flag("asleep", n.asleepMode)?.let { n = n.copy(asleepMode = it) }
            flag("charging", n.whileCharging)?.let { n = n.copy(whileCharging = it) }
            flag("schedules", n.schedulesOn)?.let { n = n.copy(schedulesOn = it) }
            flag("app_rules", n.appRulesOn)?.let { n = n.copy(appRulesOn = it) }
            n
        }
        if (SettingsStore.value != before) EventLog.add(LogKind.INFO, "Automation changed settings (" + x.keySet().filter { it != "token" }.joinToString() + ")")
        // Started from the background, Android may refuse (allowed with Unrestricted battery): say so.
        if (!AwakeService.sync(context)) EventLog.add(LogKind.WARN,
            "Couldn't start Awake from the background: allow Unrestricted battery in Settings, or keep \"Always show status\" on")
    }
}

object Tiles {
    fun set(tile: Tile?, active: Boolean, subtitle: String) {
        tile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = subtitle
        tile.updateTile()
    }
}

/** Quick Settings tile: tap to go through System → Auto → Portrait → Follow face. */
class RotationTileService : FollowingTile() {

    override fun onClick() {
        SettingsStore.init(this)
        AwakeService.cycleDefaultRotation(this)
        AwakeService.sync(this)
    }

    override fun refresh() {
        val r = AwakeService.defaultRotation(this)
        Tiles.set(qsTile, r != RotationMode.SYSTEM, r.label)
    }
}

/** Quick Settings tile: Eye presence (keep on while looking) on or off. */
class EyesTileService : FollowingTile() {
    override fun onClick() {
        SettingsStore.init(this)
        val on = !SettingsStore.value.faceMode
        // It needs the camera: without it, open Awake to ask rather than switch on something that can't work.
        if (on && !hasCamera()) { openApp(MainActivity.ASK_EYES); return }
        SettingsStore.update { it.copy(faceMode = on) }
        AwakeService.sync(this)
    }

    override fun refresh() {
        val on = SettingsStore.value.faceMode
        val cam = hasCamera()
        Tiles.set(qsTile, on && cam, if (!on) "Off" else if (cam) "Watching" else "Needs camera")
    }
}

/**
 * After a reboot or an update the service isn't restarted by Android, and a rotation lock Awake set would stay stuck:
 * start it again so it carries on (or gives rotation back to you).
 */
class RestartReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        SettingsStore.init(context)
        AwakeService.sync(context)
    }
}
