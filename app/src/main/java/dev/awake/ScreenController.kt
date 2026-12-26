package dev.awake

import androidx.core.content.edit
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

    private val overlayAllowed = Cached(2_000) { SysSettings.canDrawOverlays(context) }
    val canOverlay get() = overlayAllowed.get()

    /** [watchTouches]: keep the invisible window even when it isn't needed for anything else, to notice touches. */
    fun apply(keepOn: Boolean, orientation: Int, watchTouches: Boolean = false) {
        if (canOverlay) {
            releaseWakeLock()
            val wantOverlay = keepOn || watchTouches || orientation != ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (!wantOverlay) { removeOverlay(); return }
            val p = params ?: newParams()
            val flags = baseFlags or (if (keepOn) WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON else 0)
            val v = view
            if (v == null) {
                p.flags = flags
                p.screenOrientation = orientation
                val nv = newView()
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
        dimView?.let { it.animate().cancel(); runCatching { wm.removeView(it) } }
        dimView = null
        removeOverlay()
        releaseWakeLock()
        lockRotation(null)
        context.contentResolver.unregisterContentObserver(rotationObserver)
    }

    // ----- System rotation lock -----
    // Android ignores apps' orientation requests on large screens such as a foldable's inner display,
    // but the user's own rotation lock still applies. With "Modify system settings" Awake sets that
    // lock directly, which works on every screen, and puts the user's setting back afterwards.

    private val saved = context.getSharedPreferences("awake_rotation", Context.MODE_PRIVATE)

    private val writeAllowed = Cached(5_000) { SysSettings.System.canWrite(context) }
    fun invalidatePermissions() { overlayAllowed.invalidate(); writeAllowed.invalidate() }
    val canWriteSettings get() = writeAllowed.get()

    companion object {
        /** Pass to [lockRotation] to turn Android's auto-rotate on. */
        const val AUTO_ROTATE = -1
        private const val DIM_IN_MS = 1_200L
        private const val DIM_OUT_MS = 400L
    }

    /** What Awake last set (accelerometer on/off, locked rotation), to tell its own changes from the user's. */
    private var expectAccel: Int? = null
    private var expectUser: Int? = null

    /** Called when someone else (you, in Quick Settings or with the rotate button) changes the rotation setting. */
    var onUserRotation: (() -> Unit)? = null
    /** Folding or unfolding can make the system rewrite rotation itself: those changes aren't you. */
    var ignoreRotationChangesUntil = 0L

    private val rotationObserver = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            val ea = expectAccel ?: return
            if (android.os.SystemClock.elapsedRealtime() < ignoreRotationChangesUntil) return
            val cr = context.contentResolver
            val accel = SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1)
            val user = SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, 0)
            if (accel != ea || (ea == 0 && expectUser != null && user != expectUser)) onUserRotation?.invoke()
        }
    }

    init {
        val cr = context.contentResolver
        cr.registerContentObserver(SysSettings.System.getUriFor(SysSettings.System.ACCELEROMETER_ROTATION), false, rotationObserver)
        cr.registerContentObserver(SysSettings.System.getUriFor(SysSettings.System.USER_ROTATION), false, rotationObserver)
    }

    /** Android's own rotation setting right now, for the diagnostics. */
    fun systemRotation(): String {
        val cr = context.contentResolver
        return if (SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1) == 1) "auto-rotates"
            else "locked at ${SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, 0) * 90}°"
    }

    /** You changed rotation yourself: keep your setting (don't put the old one back) and stop setting it. */
    fun releaseToUser() {
        expectAccel = null
        expectUser = null
        saved.edit { clear() }
    }

    /** [rotation] is a Surface.ROTATION_* value, [AUTO_ROTATE], or null to give rotation back to the user. */
    fun lockRotation(rotation: Int?) {
        if (!canWriteSettings) return
        val cr = context.contentResolver
        try {
            if (rotation == null) {
                expectAccel = null
                expectUser = null
                if (saved.contains("accel")) {
                    val accel = saved.getInt("accel", 1)
                    val user = saved.getInt("user", 0)
                    // Android re-reads these on its own thread, possibly between two writes: back to a lock, set its
                    // direction first (ignored while auto-rotate is on); back to auto-rotate, switch that on first. Either
                    // way the screen turns once, not to an in-between direction and then again.
                    if (accel == 0) {
                        SysSettings.System.putInt(cr, SysSettings.System.USER_ROTATION, user)
                        SysSettings.System.putInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, accel)
                    } else {
                        SysSettings.System.putInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, accel)
                        SysSettings.System.putInt(cr, SysSettings.System.USER_ROTATION, user)
                    }
                    saved.edit { clear() }
                }
                return
            }
            expectAccel = if (rotation == AUTO_ROTATE) 1 else 0
            expectUser = if (rotation == AUTO_ROTATE) null else rotation
            if (!saved.contains("accel")) {
                saved.edit {
                    putInt("accel", SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1))
                    putInt("user", SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, 0))
                }
            }
            val wantAccel = if (rotation == AUTO_ROTATE) 1 else 0
            // The direction before the lock (it's ignored while auto-rotate is still on): Android re-reads these on its
            // own thread, and in between it would lock to the old direction first, turning the screen twice.
            if (rotation != AUTO_ROTATE && SysSettings.System.getInt(cr, SysSettings.System.USER_ROTATION, -1) != rotation) {
                SysSettings.System.putInt(cr, SysSettings.System.USER_ROTATION, rotation)
            }
            if (SysSettings.System.getInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, 1) != wantAccel) {
                SysSettings.System.putInt(cr, SysSettings.System.ACCELEROMETER_ROTATION, wantAccel)
            }
        } catch (e: Exception) {
            android.util.Log.w("Awake", "rotation lock failed", e)
        }
    }

    // Touchable only at its single pixel, but told about every touch elsewhere (ACTION_OUTSIDE),
    // without taking them: how Awake knows you touched the screen, e.g. to cancel a dim warning.
    private val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

    /** Called on any touch on the screen while the keep-on window is up. */
    var onTouch: (() -> Unit)? = null

    @SuppressLint("ClickableViewAccessibility")
    private fun newView() = View(context).apply {
        setOnTouchListener { _, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_OUTSIDE || e.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                onTouch?.invoke()
            }
            false
        }
    }

    // ----- Dim warning -----

    private var dimView: View? = null

    /** A see-through dark layer over everything, before the screen is allowed to sleep. Touches pass through. */
    fun setDim(on: Boolean) {
        if (!canOverlay) return
        if (on && dimView == null) {
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                // Below Android's 0.8 limit, so touches still reach the app underneath.
                alpha = 0.6f
                if (android.os.Build.VERSION.SDK_INT >= 30) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                // Cover the status and navigation bars too, not just the app area.
                if (android.os.Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            }
            // The layer itself fades in, so the screen eases darker instead of snapping.
            val v = View(context).apply { setBackgroundColor(android.graphics.Color.BLACK); alpha = 0f }
            runCatching { wm.addView(v, p) }.onSuccess {
                dimView = v
                v.animate().alpha(1f).setDuration(DIM_IN_MS).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).start()
            }
        } else if (on) {
            // Dimming again while it was fading out: fade back in.
            dimView?.animate()?.cancel()
            dimView?.animate()?.alpha(1f)?.setDuration(DIM_IN_MS)?.start()
        } else {
            val v = dimView ?: return
            dimView = null
            v.animate().cancel()
            v.animate().alpha(0f).setDuration(DIM_OUT_MS)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { runCatching { wm.removeView(v) } }
                .start()
        }
    }

    private fun newParams() = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        baseFlags,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        // Fully transparent so Android 12+ doesn't treat it as covering anything.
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

/** A value that costs a call into the system to read (a permission, say): read at most every [ttlMs]. */
internal class Cached<T>(private val ttlMs: Long, private val read: () -> T) {
    private var at = 0L
    private var has = false
    private var value: T? = null

    @Suppress("UNCHECKED_CAST")
    fun get(): T {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!has || now - at >= ttlMs) { value = read(); at = now; has = true }
        return value as T
    }

    /** Read afresh next time (e.g. after coming back from a permission screen). */
    fun invalidate() { has = false }
}
