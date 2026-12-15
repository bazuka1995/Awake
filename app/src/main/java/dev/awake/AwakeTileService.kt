package dev.awake

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class AwakeTileService : TileService() {
    override fun onStartListening() {
        SettingsStore.init(this)
        show(SettingsStore.value.keepOn, SettingsStore.value.timerMinutes)
    }

    private var pendingOn: Boolean? = null

    override fun onClick() {
        SettingsStore.init(this)
        // A second quick tap goes from what the first one showed, not from settings not saved yet.
        val on = !(pendingOn ?: SettingsStore.value.keepOn)
        pendingOn = on
        // Flip the tile first, so it answers the tap at once; the rest (saving, starting the service, the
        // notification) happens just after, without holding the tile up.
        show(on, SettingsStore.value.timerMinutes)
        Handler(Looper.getMainLooper()).post {
            SettingsStore.setKeepOn(on)
            if (pendingOn == on) pendingOn = null
            AwakeService.sync(this, refreshTiles = false)
        }
    }

    private fun show(on: Boolean, timerMinutes: Int) {
        val tile = qsTile ?: return
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !on -> "Off"
                timerMinutes > 0 -> "$timerMinutes min"
                else -> "On"
            }
        }
        tile.updateTile()
    }
}
