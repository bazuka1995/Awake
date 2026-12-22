package dev.awake

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A Quick Settings tile that follows the settings while it's showing: the notification's buttons, timers, automation
 * and schedules change them too, and a tile left showing an old state would make the next tap do the opposite.
 */
abstract class FollowingTile : TileService() {
    private var job: Job? = null

    override fun onStartListening() {
        SettingsStore.init(this)
        job?.cancel()
        job = CoroutineScope(Dispatchers.Main.immediate).launch { SettingsStore.flow.collect { refresh() } }
    }

    override fun onStopListening() {
        job?.cancel()
        job = null
    }

    abstract fun refresh()

    /** Opens Awake (closing the shade), e.g. to ask for a permission the tile can't. */
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") // only below Android 14, where it's the only way
    protected fun openApp(ask: String? = null) {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (ask != null) i.putExtra(MainActivity.EXTRA_ASK, ask)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // Its own request code and action: with the notification's (code 0, same activity) FLAG_UPDATE_CURRENT would
            // write the "ask" extra into the notification's tap too.
            i.action = "dev.awake.TILE_OPEN"
            startActivityAndCollapse(PendingIntent.getActivity(this, 50, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }

    protected fun hasCamera() = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
}

class AwakeTileService : FollowingTile() {
    private var pendingOn: Boolean? = null

    override fun onClick() {
        SettingsStore.init(this)
        // A second quick tap goes from what the first one showed, not from settings not saved yet.
        val on = !(pendingOn ?: SettingsStore.value.keepOn)
        pendingOn = on
        // Flip the tile first, so it answers the tap at once; the rest (saving, starting the service, the
        // notification) happens just after, without holding the tile up.
        refresh()
        Handler(Looper.getMainLooper()).post {
            SettingsStore.setKeepOn(on)
            if (pendingOn == on) pendingOn = null
            AwakeService.sync(this)
        }
    }

    override fun refresh() {
        val tile = qsTile ?: return
        val s = SettingsStore.value
        val on = pendingOn ?: s.keepOn
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !on -> "Off"
                s.timerMinutes > 0 -> "${s.timerMinutes} min"
                else -> "On"
            }
        }
        tile.updateTile()
    }
}
