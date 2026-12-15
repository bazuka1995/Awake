package dev.awake

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Quick Settings tile: one tap keeps the screen on (using the timer chosen in the app). */
class AwakeTileService : TileService() {
    override fun onStartListening() {
        SettingsStore.init(this)
        refresh()
    }

    override fun onClick() {
        SettingsStore.init(this)
        SettingsStore.setKeepOn(!SettingsStore.value.keepOn)
        AwakeService.sync(this)
        refresh()
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val s = SettingsStore.value
        tile.state = if (s.keepOn) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when {
                !s.keepOn -> "Off"
                s.timerMinutes > 0 -> "${s.timerMinutes} min"
                else -> "On"
            }
        }
        tile.updateTile()
    }
}
