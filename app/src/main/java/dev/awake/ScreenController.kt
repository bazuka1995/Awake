package dev.awake

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.PixelFormat
import android.os.PowerManager
import android.provider.Settings as SysSettings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * Keeps the screen on and forces its orientation through an invisible 1x1 overlay window.
 * A window can carry FLAG_KEEP_SCREEN_ON and a screenOrientation request, and the system
 * honours both while the window is attached, whatever app is in front.
 * Without the "display over other apps" permission it falls back to a screen wake lock
 * (keep-on only; rotation needs the overlay).
 */
class ScreenController(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val pm = context.getSystemService(PowerManager::class.java)
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var wakeLock: PowerManager.WakeLock? = null

    val canOverlay get() = SysSettings.canDrawOverlays(context)

    fun apply(keepOn: Boolean, orientation: Int) {
        if (canOverlay) {
            releaseWakeLock()
            val wantOverlay = keepOn || orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (!wantOverlay) { removeOverlay(); return }
            val p = params ?: newParams()
            val flags = baseFlags or (if (keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
            val v = view
            if (v == null) {
                p.flags = flags
                p.screenOrientation = orientation
                val nv = View(context)
                runCatching { wm.addView(nv, p) }.onSuccess { view = nv; params = p }
            } else if (p.flags != flags || p.screenOrientation != orientation) {
                p.flags = flags
                p.screenOrientation = orientation
                runCatching { wm.updateViewLayout(v, p) }
            }
        } else {
            removeOverlay()
            if (keepOn) acquireWakeLock() else releaseWakeLock()
        }
    }

    fun release() {
        removeOverlay()
        releaseWakeLock()
    }

    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

    private fun newParams() = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Fully transparent so Android 12+ lets touches pass straight through.
        alpha = 0f
    }

    private fun removeOverlay() {
        view?.let { runCatching { wm.removeView(it) } }
        view = null
        params = null
    }

    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
            "Awake:screen",
        ).apply { acquire() }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}
