package dev.awake

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.sameerasw.island.sdk.HostGrantStore
import com.sameerasw.island.sdk.IslandCellPayload
import com.sameerasw.island.sdk.IslandExpandedPayload
import com.sameerasw.island.sdk.IslandItemPayload
import com.sameerasw.island.sdk.IslandPayload
import com.sameerasw.island.sdk.IslandSchema
import com.sameerasw.island.sdk.IslandTone
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What Awake shows in the Island (sameerasw's app, which used to be part of Essentials): a pill with an icon and a short
 * text, and a page with buttons when it's expanded. [AwakeService] says what's happening, [IslandService] passes it on.
 */
object Island {
    const val MAIN = "awake"
    const val CAFFEINATE = "caffeinate"

    /** Awake's main pill. */
    data class Content(val icon: Int, val text: String, val title: String, val body: String, val keepOn: Boolean, val eyes: Boolean, val rotation: String)

    /** Caffeinate's own pill: [until] is the timer's end as a clock time, [minutes] the running timer (0 = no limit). */
    data class Caffeinate(val on: Boolean, val until: String?, val minutes: Int)

    /** The pills there are; null: that one isn't shown. */
    data class Shown(val main: Content? = null, val caffeinate: Caffeinate? = null)

    private val state = MutableStateFlow(Shown())
    val shown: StateFlow<Shown> = state

    fun show(main: Content?, caffeinate: Caffeinate?) { state.value = Shown(main, caffeinate) }

    /** Awake's service stopped: no pills. */
    fun clear() { state.value = Shown() }

    /** A button on the page: [id] is for [press], and [on] ones have a tick. */
    data class Button(val id: String, val label: String, val on: Boolean = false)

    /** What an expanded pill shows. */
    data class Page(val icon: Int, val title: String, val body: String, val buttons: List<Button>)

    fun page(shown: Shown, key: String): Page? = when (key) {
        MAIN -> shown.main?.let { c ->
            Page(c.icon, c.title, c.body, listOf(Button("keep_on", "Caffeinate", c.keepOn), Button("eyes", "Eyes", c.eyes),
                Button("rotate", "Rotate: ${c.rotation}"), Button("all_off", "All off")))
        }
        CAFFEINATE -> shown.caffeinate?.let { c ->
            fun timer(m: Int, label: String) = Button("timer_$m", label, c.on && c.minutes == m)
            Page(R.drawable.ic_coffee, "Caffeinate",
                if (!c.on) "Keep the screen on: pick how long" else c.until?.let { "Screen stays on until $it" } ?: "Screen stays on until you turn it off",
                listOfNotNull(timer(0, "No limit"), timer(30, "30 min"), timer(60, "1 hour"), Button("caf_off", "Turn off").takeIf { c.on }))
        }
        else -> null
    }

    /** The pills as the Island wants them. An icon's id is its drawable's number (see [icons]). */
    fun payload(shown: Shown, s: Settings): IslandPayload {
        if (!s.islandEnabled) return IslandPayload()
        fun pill(key: String, icon: Int, text: String?) = IslandItemPayload(
            key = key, priority = 30, expanded = IslandExpandedPayload(heightDp = 240),
            // The picture's own colours (NONE): white on the black Island, or black on its light chip.
            compact = listOfNotNull(IslandCellPayload("$key.icon", iconId = icon.toString(), tone = IslandTone.NONE),
                text?.let { IslandCellPayload("$key.text", text = it.take(32), tone = IslandTone.NONE) }))
        return IslandPayload(items = listOfNotNull(
            shown.main?.let { pill(MAIN, it.icon, it.text.takeIf { !s.islandIconOnly }) },
            // Icon only: the cup says it all, except when it ends (a timer shows its end time).
            shown.caffeinate?.let { c -> pill(CAFFEINATE, R.drawable.ic_coffee,
                if (s.islandIconOnly) c.until.takeIf { c.on } else if (!c.on) "Off" else c.until ?: "On") },
        ))
    }

    fun icons(payload: IslandPayload): Set<Int> = payload.items.flatMap { it.compact }.mapNotNull { it.iconId?.toInt() }.toSet()

    /** A button tapped in the Island. True if it opened Awake itself. */
    fun press(context: Context, id: String): Boolean {
        val s = SettingsStore.value
        if (!s.islandEnabled) return false
        when (id) {
            "keep_on" -> SettingsStore.toggleKeepOn()
            "eyes" -> {
                // Eye presence needs the camera: without it, open Awake to ask (as the tile does).
                if (!s.faceMode && ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
                    // (Android may refuse to open it from the background; then nothing happens.)
                    return runCatching {
                        context.startActivity(Intent(context, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_ASK, MainActivity.ASK_EYES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.isSuccess
                SettingsStore.update { it.copy(faceMode = !it.faceMode) }
            }
            "rotate" -> AwakeService.cycleDefaultRotation(context)
            "caf_off" -> SettingsStore.setKeepOn(false)
            "timer_0", "timer_30", "timer_60" -> SettingsStore.setTimer(id.removePrefix("timer_").toInt())
            "all_off" -> SettingsStore.update { it.allOff() }
            else -> return false
        }
        AwakeService.sync(context)
        return false
    }

    enum class Link { NOT_INSTALLED, NOT_ALLOWED, CONNECTED }

    /** The app with the Island in it. Essentials passed it on to the Island app, so where that's installed it's the one that counts. */
    fun host(context: Context): String? = listOf(IslandSchema.ISLAND_HOST_PACKAGE, IslandSchema.DEFAULT_HOST_PACKAGE)
        .firstOrNull { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }

    /** Whether the Island is installed and you allowed Awake there. */
    fun link(context: Context): Link {
        val host = host(context) ?: return Link.NOT_INSTALLED
        return if (HostGrantStore(context).isAuthorized(host)) Link.CONNECTED else Link.NOT_ALLOWED
    }
}
