package dev.awake

import androidx.core.graphics.createBitmap
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Essentials Island, through the Tasker Island Integration app (a separate install, which Essentials lists under
 * Island → Island apps). Awake sends it a pill (icon and short text) with an expanded view holding buttons.
 *
 * Button taps come back as the bridge's TAPPED broadcast. The bridge sends that only to Tasker unless its
 * "Allow commands without a token" is on, so either a one-line Tasker profile passes it on as [TAP] or, in open
 * mode, [IslandTapReceiver] hears TAPPED itself. Either way the tap must carry [Settings.islandSecret] in `data`.
 */
object Island {
    const val BRIDGE_PACKAGE = "pl.nes0x.taskerislandintergration" // (sic: the bridge's own spelling)
    private const val BRIDGE_RECEIVER = "$BRIDGE_PACKAGE.SendReceiver"
    private const val SEND = "pl.nes0x.taskerislandintegration.SEND"
    const val TAPPED = "pl.nes0x.taskerislandintegration.TAPPED"
    /** What a Tasker relay sends Awake (extras id and data, copied from TAPPED's %id and %data). */
    const val TAP = "dev.awake.ISLAND_TAP"
    private const val KEY = "awake"

    private const val KEY_CAF = "caffeinate"
    @Volatile private var lastSent: Any? = null
    @Volatile private var lastCaf: Any? = null
    private val iconCache = HashMap<Pair<Int, Boolean>, String>()

    /**
     * Sends the pills again on the next update, even unchanged: Essentials or the bridge may have restarted and lost
     * them (an unchanging pill, like Caffeinate's, would otherwise never come back). Called when the screen turns on.
     */
    fun forget() { lastSent = null; lastCaf = null }

    fun bridgeInstalled(context: Context) = runCatching {
        context.packageManager.getPackageInfo(BRIDGE_PACKAGE, 0); true
    }.getOrDefault(false)

    /** What the Island shows. Equal content isn't sent again. */
    data class Content(val icon: Int, val text: String, val title: String, val body: String, val keepOn: Boolean, val eyes: Boolean, val rotation: String)

    /** Caffeinate's own pill: [until] is the timer's end as a clock time, [minutes] the running timer (0 = no limit). */
    data class Caffeinate(val on: Boolean, val until: String?, val minutes: Int)

    /** Caffeinate's pill, or null to take it off. */
    fun showCaffeinate(context: Context, c: Caffeinate?) {
        val s = SettingsStore.value
        if (!s.islandEnabled) return
        val key = c?.let { listOf(it, s.islandToken, s.islandSecret, s.islandChip, s.islandIconOnly) }
        if (key == lastCaf) return
        lastCaf = key
        if (c == null) { send(context, JSONObject().put("action", "remove").put("kind", "item").put("key", KEY_CAF)); return }
        fun timer(m: Int, label: String) = button(if (c.on && c.minutes == m) "$label ✓" else label, "timer_$m", s.islandSecret)
        val buttons = JSONArray().put(timer(0, "No limit")).put(timer(30, "30 min")).put(timer(60, "1 hour"))
        if (c.on) buttons.put(button("Turn off", "caf_off", s.islandSecret))
        send(context, JSONObject()
            .put("kind", "item")
            .put("key", KEY_CAF)
            .put("icon_b64", icon(context, R.drawable.ic_coffee, s.islandChip))
            .apply {
                // Icon only: the cup says it all, except when it ends (a timer shows its end time).
                val text = if (s.islandIconOnly) c.until.takeIf { c.on } else if (!c.on) "Off" else c.until?.let { "Until $it" } ?: "On"
                text?.let { put("text", it) }
            }
            .put("tone", "none")
            .put("data", s.islandSecret)
            .put("exp_title", "Caffeinate")
            .put("exp_body", if (!c.on) "Keep the screen on: pick how long" else c.until?.let { "Screen stays on until $it" } ?: "Screen stays on until you turn it off")
            .put("exp_icon_b64", icon(context, R.drawable.ic_coffee))
            .put("exp_buttons", buttons)
            .put("exp_button_columns", 2))
    }

    fun show(context: Context, c: Content) {
        val s = SettingsStore.value
        if (!s.islandEnabled) return
        val key = listOf(c, s.islandToken, s.islandSecret, s.islandChip, s.islandIconOnly)
        if (key == lastSent) return
        lastSent = key
        val buttons = JSONArray()
            .put(button(if (c.keepOn) "Caffeinate ✓" else "Caffeinate", "keep_on", s.islandSecret))
            .put(button(if (c.eyes) "Eyes ✓" else "Eyes", "eyes", s.islandSecret))
            .put(button("Rotate: ${c.rotation}", "rotate", s.islandSecret))
            .put(button("All off", "all_off", s.islandSecret))
        send(context, JSONObject()
            .put("kind", "item")
            .put("key", KEY)
            .put("icon_b64", icon(context, c.icon, s.islandChip))
            .apply { if (!s.islandIconOnly) put("text", c.text.take(32)) }
            .put("tone", "none")
            .put("data", s.islandSecret)
            .put("exp_title", c.title.take(32))
            .put("exp_body", c.body)
            .put("exp_icon_b64", icon(context, c.icon))
            .put("exp_buttons", buttons)
            .put("exp_button_columns", 2))
    }

    /** Hides the main pill (Caffeinate's own pill stands in for it); [show] brings it back. */
    fun hideMain(context: Context) {
        if (lastSent == "hidden") return
        lastSent = "hidden"
        send(context, JSONObject().put("action", "remove").put("kind", "item").put("key", KEY))
    }

    /** Takes Awake's pill off the Island (service stopped, or the setting turned off). */
    fun remove(context: Context) {
        if (lastSent == null && lastCaf == null && !SettingsStore.value.islandEnabled) return
        lastSent = null; lastCaf = null
        send(context, JSONObject().put("action", "remove").put("kind", "item").put("key", KEY))
        send(context, JSONObject().put("action", "remove").put("kind", "item").put("key", KEY_CAF))
    }

    private fun button(label: String, id: String, secret: String) =
        JSONObject().put("label", label).put("id", id).put("value", secret).put("actions", "callback")

    private fun send(context: Context, json: JSONObject) {
        val token = SettingsStore.value.islandToken
        val i = Intent(SEND).setComponent(ComponentName(BRIDGE_PACKAGE, BRIDGE_RECEIVER))
            .putExtra("json", json.toString())
            // Also when the bridge was force-stopped (or never opened since it was installed).
            .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        if (token.isNotBlank()) i.putExtra("token", token)
        runCatching { context.sendBroadcast(i) }.onFailure { android.util.Log.w("Awake", "island send failed", it) }
    }

    /**
     * A 96 px PNG of a vector icon, Base64 (the bridge wants bitmaps, not resources): white for the black Island, or
     * black ([dark]) for Essentials' light chip background, which keeps a picture's own colours.
     */
    private fun icon(context: Context, res: Int, dark: Boolean = false): String = synchronized(iconCache) {
        iconCache.getOrPut(res to dark) {
            val d = ContextCompat.getDrawable(context, res)!!.mutate()
            if (dark) d.setTint(android.graphics.Color.BLACK)
            val bmp = createBitmap(96, 96)
            d.setBounds(0, 0, 96, 96)
            d.draw(Canvas(bmp))
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)
        }
    }
}

private val TAP_IDS = setOf("keep_on", "eyes", "rotate", "all_off", "caf_off", "timer_0", "timer_30", "timer_60")

/** A button tapped in the Island: from the bridge directly (its open mode) or passed on by Tasker. */
class IslandTapReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runCatching { handle(context, intent) }.onFailure { android.util.Log.w("Awake", "bad island tap", it) }
    }

    private fun handle(context: Context, intent: Intent) {
        if (intent.action != Island.TAPPED && intent.action != Island.TAP) return
        SettingsStore.init(context)
        val s = SettingsStore.value
        if (!s.islandEnabled) return
        // Only Awake's own buttons carry the secret (as the item's data and each button's value).
        val secret = s.islandSecret
        if (secret.isEmpty() || (intent.getStringExtra("data") != secret && intent.getStringExtra("value") != secret)) return
        val id = intent.getStringExtra("id")
        if (id !in TAP_IDS) return
        // A new secret after every tap: in the bridge's open mode any app can read a tap (and the secret in it), and
        // with both a Tasker relay and open mode each tap arrives twice. Either way the secret now only works once.
        // The pills are sent again with the new one at the next update.
        SettingsStore.update { it.copy(islandSecret = newToken()) }
        when (id) {
            "keep_on" -> SettingsStore.toggleKeepOn()
            "eyes" -> {
                // Eye presence needs the camera: without it, open Awake to ask (as the tile does).
                if (!s.faceMode && ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    // (Android may refuse to open it from the background; then nothing happens.)
                    runCatching {
                        context.startActivity(Intent(context, MainActivity::class.java)
                            .putExtra(MainActivity.EXTRA_ASK, MainActivity.ASK_EYES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    return
                }
                SettingsStore.update { it.copy(faceMode = !it.faceMode) }
            }
            "rotate" -> AwakeService.cycleDefaultRotation(context)
            "caf_off" -> SettingsStore.setKeepOn(false)
            "timer_0", "timer_30", "timer_60" -> SettingsStore.setTimer(id.removePrefix("timer_").toInt())
            "all_off" -> SettingsStore.update { it.allOff() }
            else -> return
        }
        AwakeService.sync(context)
    }
}
