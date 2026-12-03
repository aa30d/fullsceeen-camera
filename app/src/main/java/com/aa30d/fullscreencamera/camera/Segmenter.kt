package com.aa30d.fullscreencamera.camera

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.framework.image.ByteBufferImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenterResult
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs the MediaPipe selfie segmenter on its own thread and returns the person
 * confidence mask as one luminance byte per pixel, first row at the top.
 */
class Segmenter(context: Context, private val onFailed: () -> Unit) {
    companion object {
        private const val TAG = "Segmenter"
        private const val MODEL_ASSET = "selfie_segmenter.tflite"
        private const val MODEL_SIZE = CameraRenderer.MODEL_SIZE
        private const val MASK_BYTES = MODEL_SIZE * MODEL_SIZE

        /** Share of the newest mask in the temporal smoothing (the rest is the previous mask). */
        private const val TEMPORAL_BLEND = 0.6f
    }

    private val appContext = context.applicationContext
    private val thread = HandlerThread("Segmenter").apply { start() }
    private val handler = Handler(thread.looper)

    /** True from the moment a frame is submitted until its result has arrived. */
    private val busy = AtomicBoolean(false)
    private val lock = Any()
    private val smoothed = FloatArray(MASK_BYTES)
    private var hasHistory = false
    private var filling = ByteBuffer.allocateDirect(MASK_BYTES)
    private var ready = ByteBuffer.allocateDirect(MASK_BYTES)
    private var maskReady = false
    private var lastTimestamp = 0L

    @Volatile private var segmenter: ImageSegmenter? = null
    @Volatile private var failed = false
    @Volatile private var closed = false

    init {
        handler.post { create() }
    }

    /** Whether a new frame can be handed over right now. */
    fun canSubmit(): Boolean = !failed && !closed && segmenter != null && !busy.get()

    /**
     * Hands an RGBA frame (see [CameraRenderer.renderModelInput]) to the segmenter.
     * Returns false when the frame was not accepted.
     */
    fun submit(rgba: ByteBuffer, timestampMs: Long): Boolean {
        if (!canSubmit()) return false
        if (!busy.compareAndSet(false, true)) return false
        val timestamp = maxOf(timestampMs, lastTimestamp + 1)
        lastTimestamp = timestamp
        val posted = handler.post {
            val segmenter = segmenter
            if (segmenter == null) {
                busy.set(false)
                return@post
            }
            try {
                val image = ByteBufferImageBuilder(rgba, MODEL_SIZE, MODEL_SIZE, MPImage.IMAGE_FORMAT_RGBA).build()
                segmenter.segmentAsync(image, timestamp)
            } catch (t: Throwable) {
                Log.w(TAG, "segmentAsync failed", t)
                busy.set(false)
            }
        }
        if (!posted) busy.set(false)
        return posted
    }

    /** Copies the newest mask into [dest] and returns true, or returns false when there is none. */
    fun takeMask(dest: ByteBuffer): Boolean {
        synchronized(lock) {
            if (!maskReady) return false
            dest.clear()
            dest.put(ready)
            dest.clear()
            maskReady = false
            return true
        }
    }

    fun close() {
        if (closed) return
        closed = true
        handler.post {
            try {
                segmenter?.close()
            } catch (t: Throwable) {
                Log.w(TAG, "Closing the segmenter failed", t)
            }
            segmenter = null
            thread.quitSafely()
        }
    }

    private fun create() {
        if (closed) return
        try {
            val options = ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL_ASSET).build())
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setOutputConfidenceMasks(true)
                .setOutputCategoryMask(false)
                .setResultListener { result: ImageSegmenterResult, _: MPImage -> onResult(result) }
                .setErrorListener { error: RuntimeException -> onSegmenterError(error) }
                .build()
            segmenter = ImageSegmenter.createFromOptions(appContext, options)
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to create the image segmenter", t)
            fail()
        }
    }

    private fun onResult(result: ImageSegmenterResult) {
        busy.set(false)
        if (closed) return
        try {
            val masks = result.confidenceMasks().orElse(null) ?: return
            if (masks.isEmpty()) return
            // The selfie segmenter has a single mask: 1.0 is the person, 0.0 the background.
            val confidence = ByteBufferExtractor.extract(masks[0]).asFloatBuffer()
            if (confidence.capacity() != MASK_BYTES) {
                Log.w(TAG, "Unexpected mask size: ${confidence.capacity()}")
                return
            }
            synchronized(lock) {
                for (i in 0 until MASK_BYTES) {
                    val value = confidence.get(i).coerceIn(0f, 1f)
                    val blended = if (hasHistory) smoothed[i] + (value - smoothed[i]) * TEMPORAL_BLEND else value
                    smoothed[i] = blended
                    filling.put(i, (blended * 255f + 0.5f).toInt().toByte())
                }
                hasHistory = true
                val swap = filling
                filling = ready
                ready = swap
                maskReady = true
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to read the segmentation mask", t)
        }
    }

    private fun onSegmenterError(error: RuntimeException) {
        Log.w(TAG, "Segmentation failed", error)
        busy.set(false)
    }

    private fun fail() {
        if (failed) return
        failed = true
        onFailed()
    }
}
