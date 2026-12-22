package dev.awake

import android.content.Context
import kotlin.math.abs
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

data class FaceResult(
    val found: Boolean,
    val eyesOpen: Boolean,
    /** Which way the head points, degrees clockwise from the top of the phone: 0, 90, 180 or 270. */
    val headAngle: Int,
    /** No face, and the picture was too dark to say there isn't one. */
    val tooDark: Boolean = false,
    /** Brightest frame's average brightness, 0–255. */
    val brightness: Int = 0,
    /** The head is clearly at [headAngle]: tilted well under halfway towards the next direction. */
    val headSure: Boolean = true,
    /** The eyes were actually classified (not a plain look, and not too small to tell). */
    val eyesChecked: Boolean = false,
    /** The camera delivered no picture at all in time (another app has it, or it isn't allowed right now). */
    val noFrames: Boolean = false,
    /** The face's own tilt in the picture (ML Kit's roll), degrees. */
    val roll: Float = 0f,
    /** The camera couldn't be set up at all (no front camera, CameraX failed): what to tell you. Comes with [noFrames]. */
    val error: String? = null,
)

/**
 * Takes short looks through the front camera. The camera is opened only for each look
 * (about a second) and closed in between, to save battery and keep the camera free.
 *
 * Each frame is searched at four rotations, so a face is found even when it is sideways
 * to the phone (lying on your side); the rotation that finds it says which way the head points.
 */
class FaceWatcher(private val context: Context, private val onResult: (FaceResult) -> Unit) : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    // Two detectors: the eye-open classifier costs extra, so it only runs when something needs the eyes.
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun cameraId(info: androidx.camera.core.CameraInfo) =
        runCatching { androidx.camera.camera2.interop.Camera2CameraInfo.from(info).cameraId }.getOrDefault("?")

    private fun detectorWith(eyes: Boolean) = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(if (eyes) FaceDetectorOptions.CLASSIFICATION_MODE_ALL else FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
            .setMinFaceSize(0.1f)
            .build()
    )
    private val eyeLazy = lazy { detectorWith(true) }
    private val plainLazy = lazy { detectorWith(false) }
    private val eyeDetector by eyeLazy
    private val plainDetector by plainLazy
    @Volatile private var needEyes = true
    @Volatile private var darkFrames = 0
    @Volatile private var washedFrames = 0
    /** Which way the face most likely points (the way the phone is held), to search first. */
    @Volatile private var hint: Int? = null
    @Volatile private var sweptAll = false
    /** What this look has cost so far, for the diagnostics: searches run, and the time they took. */
    @Volatile private var searches = 0
    @Volatile private var searchMs = 0L
    /** This look found a face with the eyes read as closed; kept while the other frames try for an open reading. */
    @Volatile private var closedResult: FaceResult? = null

    private var provider: ProcessCameraProvider? = null
    private var bound = false
    /**
     * The look in progress (its [generation]), 0 when none. A frame or a timeout carries the look it belongs to, so a
     * late one from a look that already ended can't end the next look (and close the camera it just opened).
     */
    private val active = AtomicInteger(0)
    /** The look the pending timeout belongs to (main thread). */
    private var timeoutGen = 0
    @Volatile private var frames = 0
    @Volatile private var brightest = 0
    @Volatile private var lastExtra = 0
    /** Counts looks (main thread), so a finished look's cleanup never touches the next one. */
    @Volatile private var generation = 0

    val isLooking get() = active.get() != 0

    init {
        registry.currentState = Lifecycle.State.CREATED
    }

    private fun bind(then: () -> Unit) {
        if (bound) { then(); return }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val analysis = ImageAnalysis.Builder()
                    // Fixed to the phone's natural (portrait) orientation, whatever the screen is doing.
                    .setTargetRotation(Surface.ROTATION_0)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
                            ).build()
                    )
                    .build()
                analysis.setAnalyzer(executor, ::analyze)
                p.unbindAll()
                val cam = p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, analysis)
                // Foldables have a front camera on each screen: note which one this is, to check it faces you unfolded.
                Diag.d(TAG, "camera " + cameraId(cam.cameraInfo) + " of " + p.availableCameraInfos.count { it.lensFacing == CameraSelector.LENS_FACING_FRONT } + " front")
                bound = true
                then()
            } catch (e: Exception) {
                Log.w(TAG, "camera bind failed", e)
                // Reported like a look that got no picture, so the service waits (longer each time) before trying again.
                val gen = active.getAndSet(0)
                if (gen != 0) onResult(FaceResult(false, false, lastExtra, noFrames = true, error = "Camera unavailable: ${e.message}"))
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /** Opens the camera for one look. Must be called on the main thread. */
    fun look(eyes: Boolean = true, hint: Int? = null) {
        if (active.get() != 0) return
        val gen = ++generation
        needEyes = eyes
        this.hint = hint
        sweptAll = false
        searches = 0
        searchMs = 0
        closedResult = null
        frames = 0
        darkFrames = 0
        washedFrames = 0
        brightest = 0
        active.set(gen) // last: frames only count for this look once everything above is reset for it
        bind {
            if (active.get() != gen) return@bind // cancelled (screen off) while the camera was being set up
            registry.currentState = Lifecycle.State.RESUMED // opens the camera
            main.removeCallbacks(timeout) // an earlier look's, if its cleanup hasn't run yet
            timeoutGen = gen
            main.postDelayed(timeout, LOOK_TIMEOUT_MS)
        }
    }

    private val timeout = Runnable {
        val gen = timeoutGen
        // Ran out of time with a closed-eye sighting in hand: that's the answer.
        closedResult?.let { finish(it, gen); return@Runnable }
        // No frame got as far as being looked at: the camera never delivered (busy, or not allowed). That isn't darkness.
        val analysed = frames > SKIP_FRAMES
        finish(FaceResult(false, false, lastExtra, tooDark = analysed && brightest < DARK_LUMA, brightness = brightest,
            noFrames = frames == 0), gen)
    }

    /** Ends look [gen] with [r], unless that look is already over. */
    private fun finish(r: FaceResult, gen: Int) {
        if (!active.compareAndSet(gen, 0)) return
        main.post {
            // A new look may have started in between: then the camera and its timeout are that look's now.
            if (gen == generation) {
                main.removeCallbacks(timeout)
                if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    registry.currentState = Lifecycle.State.CREATED // closes the camera
                }
            }
            onResult(r)
        }
    }

    fun cancel() {
        main.removeCallbacks(timeout)
        active.set(0)
        if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            registry.currentState = Lifecycle.State.CREATED
        }
    }

    fun shutdown() {
        cancel()
        provider?.unbindAll()
        bound = false
        registry.currentState = Lifecycle.State.DESTROYED
        if (eyeLazy.isInitialized()) eyeDetector.close()
        if (plainLazy.isInitialized()) plainDetector.close()
        executor.shutdown()
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        var closeLater = false
        try {
            val gen = active.get() // the look this frame belongs to
            if (gen == 0) return
            val media = proxy.image ?: return
            val base = proxy.imageInfo.rotationDegrees
            frames++
            // Skip the first couple of frames while auto-exposure settles.
            if (frames <= SKIP_FRAMES) return
            val luma = averageLuma(media)
            brightest = maxOf(brightest, luma)
            // Black frames (covered camera, pitch dark): no face can be found, so don't run the detector, and stop early.
            // Merely dim frames still get the detector: a face lit by the screen can be found in them.
            if (luma < BLACK_LUMA) {
                if (++darkFrames >= 2) finish(FaceResult(false, false, lastExtra, tooDark = true, brightness = brightest), gen)
                return
            }
            // Washed-out frames (lying flat under ceiling lights, the exposure still set for a darker room from the last
            // look): a face can't be found in them yet. Wait for the exposure to settle instead of counting them.
            if (luma > WASHED_LUMA && washedFrames < MAX_WASHED_FRAMES) {
                washedFrames++
                return
            }
            val detector = if (needEyes) eyeDetector else plainDetector
            // All four directions (a face can be sideways, lying on your side) on the first and the last analysed frame.
            // The frames in between try only the last direction found and the one the phone's position suggests, if any:
            // they are there for a blurred picture or a blink, and searching them all made an empty room cost the most.
            val lastFrame = frames - washedFrames >= SKIP_FRAMES + MAX_FRAMES
            val full = listOf(lastExtra) + listOf(0, 90, 270, 180).filter { it != lastExtra }
            val order = if (!sweptAll || lastFrame) full.also { sweptAll = true }
                else listOfNotNull(lastExtra, hint).distinct()
            for (extra in order) {
                val started = SystemClock.elapsedRealtime()
                val image = InputImage.fromMediaImage(media, (base + extra) % 360)
                // Bounded: a detector call that never returns would otherwise hold up every later frame and look.
                val task = detector.process(image)
                val faces = try { Tasks.await(task, 2, TimeUnit.SECONDS) } catch (e: TimeoutException) {
                    // It may still be reading the picture: close it once the detector is done, not underneath it.
                    closeLater = true
                    task.addOnCompleteListener { proxy.close() }
                    throw e
                }
                searches++
                searchMs += SystemClock.elapsedRealtime() - started
                val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() } ?: continue
                lastExtra = extra
                val eyes = listOfNotNull(face.leftEyeOpenProbability, face.rightEyeOpenProbability)
                val eyesOpen = eyes.isEmpty() || eyes.max() > EYES_OPEN
                // The camera sees you mirrored, so a face that needed turning by `extra`
                // clockwise in the camera image has its head pointing `extra` clockwise on the screen.
                val sizePct = face.boundingBox.width() * 100 / maxOf(1, image.width)
                Diag.d(TAG, "face at +$extra° (camera $base°), size $sizePct%, eyes open $eyesOpen " +
                    "(${eyes.joinToString("/") { "%.2f".format(it) }}), roll ${face.headEulerAngleZ.toInt()}°, " +
                    "pitch ${face.headEulerAngleX.toInt()}°, yaw ${face.headEulerAngleY.toInt()}°, brightness $brightest, " +
                    "$searches searches in $searchMs ms")
                // The detector also finds faces tilted up to ~45°, so a head halfway between two directions can match
                // either. Its own tilt estimate says how far off it is; past [SURE_ROLL] the direction is a guess.
                val sure = abs(face.headEulerAngleZ) < SURE_ROLL
                val result = FaceResult(true, eyesOpen, extra, brightness = brightest, headSure = sure, eyesChecked = eyes.isNotEmpty(),
                    roll = face.headEulerAngleZ)
                // Eyes read as closed (a blink, or looking down at a phone lying flat): try the look's other frames for
                // an open reading before saying so. Falling asleep still gets "closed" when every frame agrees.
                if (!eyesOpen && !lastFrame) { if (active.get() == gen) closedResult = result; return }
                finish(result, gen)
                return
            }
            if (lastFrame) {
                closedResult?.let { finish(it, gen); return }
                Diag.d(TAG, "no face, brightest frame $brightest, $washedFrames washed out, $searches searches in $searchMs ms")
                finish(FaceResult(false, false, lastExtra, tooDark = brightest < DARK_LUMA, brightness = brightest), gen)
            }
        } catch (e: Exception) {
            Log.w(TAG, "face detection failed", e)
        } finally {
            if (!closeLater) proxy.close()
        }
    }

    /** Mean brightness 0–255 of the picture, from every 8th pixel of the Y (luma) plane. */
    private fun averageLuma(media: android.media.Image): Int {
        val plane = media.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val px = plane.pixelStride
        var sum = 0L
        var n = 0
        var y = 0
        while (y < media.height) {
            var x = 0
            while (x < media.width) {
                val i = y * rowStride + x * px
                if (i < buf.limit()) { sum += buf.get(i).toInt() and 0xFF; n++ }
                x += 8
            }
            y += 8
        }
        return if (n == 0) 0 else (sum / n).toInt()
    }

    companion object {
        private const val TAG = "FaceWatcher"
        /** Below this the picture is too dark to judge, so "no face" means "can't tell". */
        private const val DARK_LUMA = 30
        private const val BLACK_LUMA = 10
        /** Average brightness of a frame too bright to find a face in: the exposure hasn't caught up yet. */
        private const val WASHED_LUMA = 215
        /** At most this many washed-out frames are waited out (about half a second); then the look goes on. */
        private const val MAX_WASHED_FRAMES = 15
        private const val LOOK_TIMEOUT_MS = 3_000L
        private const val SKIP_FRAMES = 2
        private const val MAX_FRAMES = 4
        private const val EYES_OPEN = 0.35f
        private const val SURE_ROLL = 28f
    }
}
