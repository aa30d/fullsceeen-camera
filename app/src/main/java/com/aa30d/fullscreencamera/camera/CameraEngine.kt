package com.aa30d.fullscreencamera.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import com.aa30d.fullscreencamera.R
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the camera and the OpenGL renderer for the whole process. The engine is started by
 * [com.aa30d.fullscreencamera.CameraService], so the camera keeps running while the screen is
 * off or the app is in the background; the activity only lends its surface to it.
 *
 * Threading: public methods are called on the main thread, camera work runs on the camera
 * thread and everything OpenGL related runs on the GL thread.
 */
object CameraEngine {
    private const val TAG = "CameraEngine"

    /** A message for the user; [arg] is a format argument when it is not zero. */
    data class Message(val resId: Int, val arg: Int = 0)

    data class State(
        val running: Boolean = false,
        val cameras: List<CameraInfo> = emptyList(),
        val cameraId: String? = null,
        val quality: Quality = Quality.FHD,
        val qualities: List<Quality> = emptyList(),
        val previewSize: Size? = null,
        val fps: Int = 0,
    )

    interface Listener {
        fun onEngineState(state: State)
        fun onEngineMessage(message: Message)
    }

    private class OutputSpec(val surface: Surface, val width: Int, val height: Int, val rotation: Int)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val outputs = CopyOnWriteArrayList<OutputSpec>()

    private var appContext: Context? = null
    private var cameraManager: CameraManager? = null
    @Volatile private var generation = 0

    private var camThread: HandlerThread? = null
    private var camHandler: Handler? = null
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var renderer: CameraRenderer? = null
    private var segmenter: Segmenter? = null

    // Camera thread only.
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequest: CaptureRequest? = null
    private var previewPaused = false
    private var cameraSurface: Surface? = null
    private var cameraInfo: CameraInfo? = null
    private var cameras: List<CameraInfo> = emptyList()
    private var previewSize: Size? = null
    private var fps = 0

    // Desired settings. They may be changed before the engine is running.
    @Volatile private var running = false
    @Volatile private var desiredCameraId: String? = null
    @Volatile private var desiredQuality: Quality = Quality.FHD
    @Volatile private var aspect: Aspect = Aspect.AUTO
    @Volatile private var mirroredRatio = 0f
    @Volatile private var rotationOffset = 0
    @Volatile private var background: Background = Background.None
    @Volatile private var currentState = State()

    // GL thread only.
    private val frameAvailable = AtomicBoolean(false)
    private val drawScheduled = AtomicBoolean(false)
    private val texMatrix = FloatArray(16)
    private val maskBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(CameraRenderer.MODEL_SIZE * CameraRenderer.MODEL_SIZE)

    private val frameListener = SurfaceTexture.OnFrameAvailableListener {
        frameAvailable.set(true)
        val handler = glHandler ?: return@OnFrameAvailableListener
        if (drawScheduled.compareAndSet(false, true)) {
            if (!handler.post(drawRunnable)) drawScheduled.set(false)
        }
    }

    private val drawRunnable = Runnable { drawFrame() }

    // ---- Public API (main thread) ----

    fun state(): State = currentState

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    @Synchronized
    fun start(context: Context) {
        if (running) return
        running = true
        val gen = ++generation
        val app = context.applicationContext
        appContext = app
        cameraManager = app.getSystemService(Context.CAMERA_SERVICE) as CameraManager

        val newCamThread = HandlerThread("CameraEngine-Camera").apply { start() }
        val newGlThread = HandlerThread("CameraEngine-GL").apply { start() }
        val cam = Handler(newCamThread.looper)
        val gl = Handler(newGlThread.looper)
        camThread = newCamThread
        camHandler = cam
        glThread = newGlThread
        glHandler = gl

        val newRenderer = CameraRenderer(
            gl,
            frameListener,
            { surface -> onCameraSurface(surface, gen) },
            { onContextLost(gen) },
        )
        renderer = newRenderer
        gl.post {
            if (gen != generation) return@post
            if (!newRenderer.init()) {
                sendMessage(Message(R.string.camera_error_generic))
                return@post
            }
            for (output in outputs) {
                newRenderer.addOutput(output.surface, output.width, output.height, output.rotation)
            }
            newRenderer.setAspect(aspect)
            newRenderer.setMirroredRatio(mirroredRatio)
            newRenderer.setRotationOffset(rotationOffset)
            applyBackground()
        }
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        generation++
        val oldCamHandler = camHandler
        val oldGlHandler = glHandler
        val oldCamThread = camThread
        val oldGlThread = glThread
        val oldRenderer = renderer
        val oldSegmenter = segmenter
        camHandler = null
        glHandler = null
        camThread = null
        glThread = null
        renderer = null
        segmenter = null

        val stopped = currentState.copy(running = false, previewSize = null, fps = 0)
        currentState = stopped
        mainHandler.post { for (listener in listeners) listener.onEngineState(stopped) }

        // Close the capture session before the camera surface is released, then free OpenGL.
        val releaseGl = Runnable {
            oldSegmenter?.close()
            oldRenderer?.release()
            oldGlThread?.quitSafely()
        }
        if (oldCamHandler != null) {
            oldCamHandler.post {
                closeCamera()
                cameraSurface = null
                oldGlHandler?.post(releaseGl)
                oldCamThread?.quitSafely()
            }
        } else {
            oldGlHandler?.post(releaseGl)
        }
    }

    /**
     * Adds an output or updates its size. [rotation] is the clockwise turn of the picture on
     * that output, in degrees (0, 90, 180 or 270). The frame comes out of the camera upright
     * in the natural orientation of the phone, so the caller turns it with the display.
     */
    fun addOutput(surface: Surface, width: Int, height: Int, rotation: Int) {
        outputs.removeIf { it.surface === surface }
        outputs.add(OutputSpec(surface, width, height, rotation))
        glHandler?.post { renderer?.addOutput(surface, width, height, rotation) }
        camHandler?.post { updatePreviewRunning() }
    }

    fun removeOutput(surface: Surface) {
        outputs.removeIf { it.surface === surface }
        glHandler?.post { renderer?.removeOutput(surface) }
        camHandler?.post { updatePreviewRunning() }
    }

    fun setCamera(id: String?) {
        desiredCameraId = id
        camHandler?.post { if (running) openCamera(id) }
    }

    fun setQuality(quality: Quality) {
        desiredQuality = quality
        camHandler?.post {
            if (!running) return@post
            if (cameraDevice != null) startPreview() else publishState()
        }
    }

    fun setAspect(aspect: Aspect) {
        this.aspect = aspect
        glHandler?.post { renderer?.setAspect(aspect) }
    }

    /**
     * Ratio (width divided by height) of the display the screen is mirrored to, or zero when
     * nothing is mirrored. It only has an effect while the aspect is "follow the display".
     */
    fun setMirroredRatio(ratio: Float) {
        mirroredRatio = ratio
        glHandler?.post { renderer?.setMirroredRatio(ratio) }
    }

    /**
     * Turns the picture clockwise by [degrees] (0, 90, 180 or 270) on every output. This
     * corrects a camera that is mounted upside down or fixes a device whose camera reports
     * the wrong orientation.
     */
    fun setRotation(degrees: Int) {
        rotationOffset = ((degrees % 360) + 360) % 360
        glHandler?.post { renderer?.setRotationOffset(rotationOffset) }
    }

    fun setBackground(background: Background) {
        this.background = background
        glHandler?.post { applyBackground() }
    }

    // ---- Camera thread ----

    private fun onCameraSurface(surface: Surface, gen: Int) {
        val cam = camHandler ?: return
        cam.post {
            if (gen != generation || !running) return@post
            cameraSurface = surface
            if (cameraDevice != null) startPreview() else openCamera(desiredCameraId)
        }
    }

    private fun openCamera(preferredId: String?) {
        val manager = cameraManager ?: return
        closeCamera()
        cameras = enumerateCameras()
        val info = cameras.firstOrNull { it.id == preferredId }
            ?: cameras.firstOrNull { it.facing == CameraCharacteristics.LENS_FACING_BACK }
            ?: cameras.firstOrNull()
        if (info == null) {
            publishState()
            sendMessage(Message(R.string.camera_error_generic))
            return
        }
        cameraInfo = info
        desiredCameraId = info.id
        previewSize = null
        fps = 0
        publishState()

        val gen = generation
        try {
            manager.openCamera(
                info.id,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (!running || gen != generation) {
                            device.close()
                            return
                        }
                        cameraDevice = device
                        startPreview()
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        if (cameraDevice === device) onCameraGone()
                        sendMessage(Message(R.string.camera_error_generic))
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        if (cameraDevice === device) onCameraGone()
                        val inUse = CameraDevice.StateCallback.ERROR_CAMERA_IN_USE
                        val tooMany = CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE
                        if (error == inUse || error == tooMany) {
                            sendMessage(Message(R.string.camera_in_use))
                        } else {
                            sendMessage(Message(R.string.camera_error, error))
                        }
                    }
                },
                camHandler,
            )
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Unable to open camera ${info.id}", e)
            sendMessage(Message(R.string.camera_error, e.reason))
        } catch (e: SecurityException) {
            Log.w(TAG, "Camera permission missing", e)
            sendMessage(Message(R.string.permission_required))
        }
    }

    private fun onCameraGone() {
        cameraDevice = null
        closeSession()
        cameraInfo = null
        previewSize = null
        fps = 0
        publishState()
    }

    private fun closeCamera() {
        closeSession()
        cameraDevice?.close()
        cameraDevice = null
        cameraInfo = null
    }

    private fun closeSession() {
        try {
            captureSession?.stopRepeating()
        } catch (t: Throwable) {
            Log.w(TAG, "stopRepeating failed", t)
        }
        captureSession?.close()
        captureSession = null
        previewRequest = null
        previewPaused = false
    }

    /**
     * Streams frames only while something is visible. Without an output the repeating request
     * is stopped, which keeps the camera open and ready but costs no processor time.
     */
    private fun updatePreviewRunning() {
        val session = captureSession ?: return
        if (outputs.isEmpty()) {
            if (!previewPaused) {
                try {
                    session.stopRepeating()
                } catch (e: CameraAccessException) {
                    Log.w(TAG, "Unable to pause the preview", e)
                }
                previewPaused = true
            }
        } else if (previewPaused) {
            val request = previewRequest ?: return
            try {
                session.setRepeatingRequest(request, null, camHandler)
                previewPaused = false
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Unable to resume the preview", e)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Unable to resume the preview", e)
            }
        }
    }

    private fun startPreview() {
        val device = cameraDevice ?: return
        val info = cameraInfo ?: return
        val surface = cameraSurface ?: return
        val gl = glHandler ?: return
        closeSession()

        val qualities = Quality.available(info.sizes)
        val quality = Quality.nearest(qualities, desiredQuality)
        val size = Quality.match(info.sizes, quality)
            ?: info.sizes.maxByOrNull { it.width.toLong() * it.height }
            ?: return
        previewSize = size
        fps = bestFpsRange(info.fpsRanges)?.upper ?: 0
        publishState()

        gl.post {
            val current = renderer ?: return@post
            current.setFrame(size.width, size.height, info.swapped, info.isFront)
            camHandler?.post { createSession(device, surface) }
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession(device: CameraDevice, surface: Surface) {
        if (!running || cameraDevice !== device || cameraSurface !== surface) return
        val info = cameraInfo ?: return
        closeSession()
        try {
            device.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (!running || cameraDevice !== device || cameraSurface !== surface) {
                            session.close()
                            return
                        }
                        captureSession = session
                        try {
                            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                            builder.addTarget(surface)
                            if (info.afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)) {
                                builder.set(
                                    CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO,
                                )
                            }
                            // The fastest frame rate the camera offers keeps the delay low.
                            bestFpsRange(info.fpsRanges)?.let {
                                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it)
                            }
                            val request = builder.build()
                            previewRequest = request
                            previewPaused = outputs.isEmpty()
                            if (!previewPaused) {
                                session.setRepeatingRequest(request, null, camHandler)
                            }
                        } catch (e: CameraAccessException) {
                            Log.w(TAG, "Unable to start the preview", e)
                            sendMessage(Message(R.string.camera_error, e.reason))
                        } catch (e: IllegalStateException) {
                            Log.w(TAG, "Unable to start the preview", e)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.w(TAG, "Capture session configuration failed")
                        sendMessage(Message(R.string.camera_error_generic))
                    }
                },
                camHandler,
            )
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Unable to create the capture session", e)
            sendMessage(Message(R.string.camera_error, e.reason))
        }
    }

    private fun enumerateCameras(): List<CameraInfo> {
        val manager = cameraManager ?: return emptyList()
        val result = ArrayList<CameraInfo>()
        try {
            for (id in manager.cameraIdList) {
                try {
                    val characteristics = manager.getCameraCharacteristics(id)
                    val sizes = characteristics
                        .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                        ?.getOutputSizes(SurfaceTexture::class.java)
                        ?.toList()
                        .orEmpty()
                    if (sizes.isEmpty()) continue
                    result.add(
                        CameraInfo(
                            id = id,
                            facing = characteristics.get(CameraCharacteristics.LENS_FACING) ?: -1,
                            sizes = sizes,
                            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0,
                            fpsRanges = characteristics
                                .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                                ?.toList()
                                .orEmpty(),
                            afModes = characteristics
                                .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                                ?.toList()
                                .orEmpty(),
                        ),
                    )
                } catch (e: CameraAccessException) {
                    Log.w(TAG, "Unable to read camera $id", e)
                }
            }
        } catch (e: CameraAccessException) {
            Log.w(TAG, "Unable to list the cameras", e)
        }
        return result.sortedWith(compareBy<CameraInfo>({ facingOrder(it.facing) }, { it.id }))
    }

    private fun facingOrder(facing: Int): Int = when (facing) {
        CameraCharacteristics.LENS_FACING_BACK -> 0
        CameraCharacteristics.LENS_FACING_FRONT -> 1
        CameraCharacteristics.LENS_FACING_EXTERNAL -> 2
        else -> 3
    }

    private fun bestFpsRange(ranges: List<Range<Int>>): Range<Int>? =
        ranges.maxWithOrNull(compareBy<Range<Int>> { it.upper }.thenBy { it.lower })

    private fun publishState() {
        val info = cameraInfo
        val qualities = if (info != null) Quality.available(info.sizes) else emptyList()
        val state = State(
            running = running,
            cameras = cameras,
            cameraId = info?.id,
            quality = if (qualities.isEmpty()) desiredQuality else Quality.nearest(qualities, desiredQuality),
            qualities = qualities,
            previewSize = previewSize,
            fps = fps,
        )
        currentState = state
        mainHandler.post { for (listener in listeners) listener.onEngineState(state) }
    }

    private fun sendMessage(message: Message) {
        mainHandler.post { for (listener in listeners) listener.onEngineMessage(message) }
    }

    // ---- GL thread ----

    private fun drawFrame() {
        drawScheduled.set(false)
        if (!frameAvailable.compareAndSet(true, false)) return
        val current = renderer ?: return
        val texture = current.surfaceTexture ?: return
        try {
            texture.updateTexImage()
            texture.getTransformMatrix(texMatrix)
        } catch (e: RuntimeException) {
            Log.w(TAG, "updateTexImage failed", e)
            return
        }
        current.onFrame(texMatrix)

        val currentSegmenter = segmenter
        if (currentSegmenter != null && current.outputCount > 0) {
            if (currentSegmenter.canSubmit()) {
                val pixels = current.renderModelInput()
                if (pixels != null) currentSegmenter.submit(pixels, SystemClock.uptimeMillis())
            }
            if (currentSegmenter.takeMask(maskBuffer)) current.updateMask(maskBuffer)
        }
        current.drawOutputs()
    }

    private fun applyBackground() {
        val current = renderer ?: return
        val wanted = background
        current.setBackground(wanted)
        if (wanted is Background.None) {
            segmenter?.close()
            segmenter = null
        } else if (segmenter == null) {
            val app = appContext ?: return
            segmenter = Segmenter(app) { onSegmenterFailed() }
        }
    }

    private fun onSegmenterFailed() {
        mainHandler.post {
            if (!running) return@post
            background = Background.None
            glHandler?.post { applyBackground() }
            sendMessage(Message(R.string.bg_failed))
        }
    }

    private fun onContextLost(gen: Int) {
        if (gen != generation) return
        val cam = camHandler ?: return
        cam.post {
            if (gen != generation) return@post
            closeSession()
            glHandler?.post {
                if (gen != generation) return@post
                val current = renderer ?: return@post
                current.recreate()
                current.setAspect(aspect)
                current.setMirroredRatio(mirroredRatio)
                current.setRotationOffset(rotationOffset)
                applyBackground()
            }
        }
    }
}
