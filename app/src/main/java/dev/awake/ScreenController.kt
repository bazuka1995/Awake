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
        lockRotation(null)
    }

    // ----- System rotation lock -----
    // Android ignores apps' orientation requests on large screens such as a foldable's inner display,
    // but the user's own rotation lock still applies. With "Modify system settings" Awake sets that
    // lock directly, which works on every screen, and puts the user's setting back afterwards.

    private val saved = context.getSharedPreferences("awake_rotation", Context.MODE_PRIVATE)

    val canWriteSettings get() = SysSettings.System.canWrite(context)

    companion object {
        /** Pass to [lockRotation] to turn Android's auto-rotate on. */
        const val AUTO_ROTATE = -1
    }

    /** [rotation] is a Surface.ROTATION_* value, [AUTO_ROTATE], or null to give rotation back to the user. */
    fun lockRotation(rotation: Int?) {
        if (!canWriteSettings) return
        val cr = context.contentResolver
        try {
            if (rotation == null) {
                if (saved.contains("accel")) {
                    SysSettings.System.putInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, saved.getInt("accel", 1))
                    SysSettings.System.putInt(cr, SysSettings.System.USER_ROTATION, saved.getInt("user", 0))
                    saved.edit().clear().apply()
                }
                return
            }
            if (!saved.contains("accel")) {
                saved.edit()
                    .putInt("accel", SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1))
                    .putInt("user", SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, 0))
                    .apply()
            }
            val wantAccel = if (rotation == AUTO_ROTATE) 1 else 0
            if (SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1) != wantAccel) {
                SysSettings.System.putInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, wantAccel)
            }
            if (rotation == AUTO_ROTATE) return
            if (SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, -1) != rotation) {
                SysSettings.System.putInt(cr, SysSettings.System.USER_ROTATION, rotation)
            }
        } catch (e: Exception) {
            android.util.Log.w("Awake", "rotation lock failed", e)
        }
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
