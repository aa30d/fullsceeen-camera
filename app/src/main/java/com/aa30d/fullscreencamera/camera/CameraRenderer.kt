package com.aa30d.fullscreencamera.camera

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Draws the camera frames with OpenGL ES 2.0: the camera writes into a [SurfaceTexture],
 * which is drawn to every output surface, optionally replacing the background of the
 * frame with a colour, a gradient or an image using the person mask of the segmenter.
 *
 * Every method must be called on the GL thread.
 */
class CameraRenderer(
    private val handler: Handler,
    private val frameListener: SurfaceTexture.OnFrameAvailableListener,
    private val onCameraSurface: (Surface) -> Unit,
    private val onContextLost: () -> Unit,
) {
    companion object {
        private const val TAG = "CameraRenderer"

        /** Input and output size of the segmentation model. */
        const val MODEL_SIZE = 256

        private const val VERTEX_SHADER = """
            uniform mat4 uTexMatrix;
            uniform mat4 uFrameToNdc;
            attribute vec2 aPosition;
            varying vec2 vFrame;
            varying vec2 vTex;
            void main() {
                vFrame = aPosition;
                vTex = (uTexMatrix * vec4(aPosition, 0.0, 1.0)).xy;
                gl_Position = uFrameToNdc * vec4(aPosition, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform samplerExternalOES uCamera;
            uniform sampler2D uMask;
            uniform sampler2D uImage;
            uniform int uBgMode;
            uniform vec3 uColorA;
            uniform vec3 uColorB;
            uniform float uMaskTexel;
            uniform vec2 uImageScale;
            varying vec2 vFrame;
            varying vec2 vTex;

            float personMask(vec2 uv) {
                float m = texture2D(uMask, uv).r * 0.4;
                m += texture2D(uMask, uv + vec2(uMaskTexel, 0.0)).r * 0.15;
                m += texture2D(uMask, uv - vec2(uMaskTexel, 0.0)).r * 0.15;
                m += texture2D(uMask, uv + vec2(0.0, uMaskTexel)).r * 0.15;
                m += texture2D(uMask, uv - vec2(0.0, uMaskTexel)).r * 0.15;
                return m;
            }

            void main() {
                vec3 fg = texture2D(uCamera, vTex).rgb;
                if (uBgMode == 0) {
                    gl_FragColor = vec4(fg, 1.0);
                    return;
                }
                // The quad counts upwards from the bottom of the frame, while the mask and
                // the background image start at its top.
                vec2 uv = vec2(vFrame.x, 1.0 - vFrame.y);
                vec3 bg;
                if (uBgMode == 1) {
                    bg = uColorA;
                } else if (uBgMode == 2) {
                    float t = clamp((uv.x + uv.y) * 0.5, 0.0, 1.0);
                    bg = mix(uColorA, uColorB, t);
                } else {
                    bg = texture2D(uImage, (uv - 0.5) * uImageScale + 0.5).rgb;
                }
                float person = smoothstep(0.35, 0.65, personMask(uv));
                gl_FragColor = vec4(mix(bg, fg, person), 1.0);
            }
        """
    }

    private class Output(val surface: Surface, var width: Int, var height: Int, var rotation: Int) {
        var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    }

    /** The camera writes its frames here. */
    var surfaceTexture: SurfaceTexture? = null
        private set

    val outputCount: Int
        get() = outputs.size

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: EGLConfig? = null
    private var eglPbuffer: EGLSurface = EGL14.EGL_NO_SURFACE
    private var initialized = false

    private var program = 0
    private var aPosition = 0
    private var uTexMatrix = 0
    private var uFrameToNdc = 0
    private var uBgMode = 0
    private var uColorA = 0
    private var uColorB = 0
    private var uMaskTexel = 0
    private var uImageScale = 0
    private var uCamera = 0
    private var uMask = 0
    private var uImage = 0

    private var cameraTexture = 0
    private var maskTexture = 0
    private var imageTexture = 0
    private var fboTexture = 0
    private var fbo = 0

    private var cameraSurface: Surface? = null
    private val outputs = ArrayList<Output>()

    /**
     * Unit quad in the OpenGL convention: (0,0) is the bottom left corner of the frame and
     * (1,1) its top right corner. The transform matrix of the camera texture turns it into
     * the right pixels, so the frame is upright in the natural orientation of the device.
     */
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 2 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
            position(0)
        }
    private val modelBuffer: ByteBuffer = ByteBuffer.allocateDirect(MODEL_SIZE * MODEL_SIZE * 4)
    private val texMatrix = FloatArray(16)
    private val ndc = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /**
     * Frame to model input. The frame is not mirrored and not flipped: the first row read back
     * with glReadPixels is the top row of the frame, which is what the segmenter expects.
     */
    private val fboNdc = floatArrayOf(2f, 0f, 0f, 0f, 0f, -2f, 0f, 0f, 0f, 0f, 1f, 0f, -1f, 1f, 0f, 1f)

    private var frameValid = false
    private var frameWidth = 0
    private var frameHeight = 0
    private var uprightWidth = 0
    private var uprightHeight = 0
    private var mirror = false
    private var aspect: Aspect = Aspect.AUTO

    /** Ratio of the connected display while the screen is mirrored to it; zero otherwise. */
    private var mirroredRatio = 0f

    /** Extra clockwise rotation of the picture chosen by the user, in degrees. */
    private var rotationOffset = 0
    private var bgMode = 0
    private val colorA = floatArrayOf(0f, 0f, 0f)
    private val colorB = floatArrayOf(0f, 0f, 0f)
    private var imageAspect = 1f
    private var imageScaleX = 1f
    private var imageScaleY = 1f
    private var pendingImage: Bitmap? = null

    /** Creates the EGL context, the shader program and the camera surface. */
    fun init(): Boolean {
        if (initialized) return true
        return try {
            initEgl()
            initGl()
            initialized = true
            pendingImage?.let { uploadImage(it) }
            for (output in outputs) createEglSurface(output)
            onCameraSurface(cameraSurface!!)
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Unable to initialise OpenGL", t)
            false
        }
    }

    /** Releases everything and builds it again, for example after losing the EGL context. */
    fun recreate() {
        release()
        init()
    }

    fun release() {
        if (!initialized) return
        initialized = false
        try {
            for (output in outputs) {
                if (output.eglSurface !== EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, output.eglSurface)
                    output.eglSurface = EGL14.EGL_NO_SURFACE
                }
            }
            surfaceTexture?.setOnFrameAvailableListener(null)
            surfaceTexture?.release()
            surfaceTexture = null
            cameraSurface?.release()
            cameraSurface = null
            GLES20.glDeleteProgram(program)
            GLES20.glDeleteTextures(4, intArrayOf(cameraTexture, maskTexture, imageTexture, fboTexture), 0)
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglPbuffer)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        } catch (t: Throwable) {
            Log.w(TAG, "Release failed", t)
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglConfig = null
        eglPbuffer = EGL14.EGL_NO_SURFACE
        frameValid = false
    }

    /**
     * Adds an output or updates its size. [rotation] is the clockwise turn of the picture on
     * that output, in degrees (0, 90, 180 or 270).
     */
    fun addOutput(surface: Surface, width: Int, height: Int, rotation: Int) {
        val existing = outputs.firstOrNull { it.surface === surface }
        if (existing != null) {
            existing.width = width
            existing.height = height
            existing.rotation = rotation
            return
        }
        val output = Output(surface, width, height, rotation)
        outputs.add(output)
        if (initialized) createEglSurface(output)
    }

    fun removeOutput(surface: Surface) {
        val output = outputs.firstOrNull { it.surface === surface } ?: return
        outputs.remove(output)
        if (!initialized) return
        EGL14.eglMakeCurrent(eglDisplay, eglPbuffer, eglPbuffer, eglContext)
        if (output.eglSurface !== EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, output.eglSurface)
            output.eglSurface = EGL14.EGL_NO_SURFACE
        }
    }

    /** Sets the camera output size (in sensor orientation) before a capture session is created. */
    fun setFrame(width: Int, height: Int, swapped: Boolean, mirror: Boolean) {
        frameWidth = width
        frameHeight = height
        uprightWidth = if (swapped) height else width
        uprightHeight = if (swapped) width else height
        this.mirror = mirror
        surfaceTexture?.setDefaultBufferSize(width, height)
        frameValid = false
        updateImageScale()
    }

    fun setAspect(aspect: Aspect) {
        this.aspect = aspect
    }

    /**
     * Ratio (width divided by height) of the display the screen is mirrored to. While it is
     * larger than zero it replaces "follow the display" as the shape of the preview box, so
     * that the mirrored picture fills the connected display.
     */
    fun setMirroredRatio(ratio: Float) {
        mirroredRatio = ratio
    }

    /** Turns the picture clockwise by [degrees] (0, 90, 180 or 270) on top of the display rotation. */
    fun setRotationOffset(degrees: Int) {
        rotationOffset = ((degrees % 360) + 360) % 360
    }

    fun setBackground(background: Background) {
        when (background) {
            is Background.None -> bgMode = 0
            is Background.Solid -> {
                bgMode = 1
                setColor(colorA, background.color)
            }
            is Background.Gradient -> {
                bgMode = 2
                setColor(colorA, background.startColor)
                setColor(colorB, background.endColor)
            }
            is Background.Image -> {
                bgMode = 3
                pendingImage = background.bitmap
                if (initialized) uploadImage(background.bitmap)
            }
        }
        updateImageScale()
    }

    /** Call after [SurfaceTexture.updateTexImage] to latch the newest frame. */
    fun onFrame(matrix: FloatArray) {
        System.arraycopy(matrix, 0, texMatrix, 0, 16)
        frameValid = true
    }

    /**
     * Renders the current frame into the model input and reads it back as RGBA pixels.
     * The returned buffer is only valid until the next call.
     */
    fun renderModelInput(): ByteBuffer? {
        if (!initialized || !frameValid) return null
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, MODEL_SIZE, MODEL_SIZE)
        drawQuad(fboNdc, 0)
        modelBuffer.clear()
        GLES20.glReadPixels(0, 0, MODEL_SIZE, MODEL_SIZE, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, modelBuffer)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        modelBuffer.clear()
        return modelBuffer
    }

    /** Uploads a new person mask (one luminance byte per pixel, first row at the top). */
    fun updateMask(mask: ByteBuffer) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexture)
        GLES20.glTexSubImage2D(
            GLES20.GL_TEXTURE_2D, 0, 0, 0, MODEL_SIZE, MODEL_SIZE,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, mask,
        )
    }

    fun drawOutputs() {
        if (!initialized || outputs.isEmpty()) return
        var lost = false
        for (output in outputs) {
            val eglSurface = output.eglSurface
            if (eglSurface === EGL14.EGL_NO_SURFACE) continue
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                if (EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) {
                    lost = true
                    break
                }
                continue
            }
            val size = IntArray(2)
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, size, 0)
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, size, 1)
            val width = if (size[0] > 0) size[0] else output.width
            val height = if (size[1] > 0) size[1] else output.height
            if (width <= 0 || height <= 0) continue
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            if (frameValid) drawQuad(frameToNdc(output), bgMode)
            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                val error = EGL14.eglGetError()
                if (error == EGL14.EGL_CONTEXT_LOST) {
                    lost = true
                    break
                }
                Log.w(TAG, "eglSwapBuffers failed: 0x${Integer.toHexString(error)}")
            }
        }
        if (lost) {
            onContextLost()
        } else {
            EGL14.eglMakeCurrent(eglDisplay, eglPbuffer, eglPbuffer, eglContext)
        }
    }

    // ---- EGL and GL setup ----

    private fun initEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay === EGL14.EGL_NO_DISPLAY) throw RuntimeException("eglGetDisplay failed")
        val version = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) {
            throw RuntimeException("eglInitialize failed")
        }
        val attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, attribs, 0, configs, 0, 1, count, 0) || count[0] <= 0) {
            throw RuntimeException("eglChooseConfig failed")
        }
        val config = configs[0] ?: throw RuntimeException("No EGL config")
        eglConfig = config
        eglContext = EGL14.eglCreateContext(
            eglDisplay,
            config,
            EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
            0,
        )
        if (eglContext === EGL14.EGL_NO_CONTEXT) throw RuntimeException("eglCreateContext failed")
        eglPbuffer = EGL14.eglCreatePbufferSurface(
            eglDisplay,
            config,
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE),
            0,
        )
        if (eglPbuffer === EGL14.EGL_NO_SURFACE) throw RuntimeException("eglCreatePbufferSurface failed")
        if (!EGL14.eglMakeCurrent(eglDisplay, eglPbuffer, eglPbuffer, eglContext)) {
            throw RuntimeException("eglMakeCurrent failed")
        }
    }

    private fun initGl() {
        program = createProgram()
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uFrameToNdc = GLES20.glGetUniformLocation(program, "uFrameToNdc")
        uBgMode = GLES20.glGetUniformLocation(program, "uBgMode")
        uColorA = GLES20.glGetUniformLocation(program, "uColorA")
        uColorB = GLES20.glGetUniformLocation(program, "uColorB")
        uMaskTexel = GLES20.glGetUniformLocation(program, "uMaskTexel")
        uImageScale = GLES20.glGetUniformLocation(program, "uImageScale")
        uCamera = GLES20.glGetUniformLocation(program, "uCamera")
        uMask = GLES20.glGetUniformLocation(program, "uMask")
        uImage = GLES20.glGetUniformLocation(program, "uImage")

        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)

        cameraTexture = newTexture()
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        // Until the first mask arrives the whole frame counts as "person".
        maskTexture = newTexture()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexture)
        textureParams()
        val full = ByteBuffer.allocateDirect(MODEL_SIZE * MODEL_SIZE)
        for (i in 0 until MODEL_SIZE * MODEL_SIZE) full.put(0xFF.toByte())
        full.clear()
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_LUMINANCE, MODEL_SIZE, MODEL_SIZE, 0,
            GLES20.GL_LUMINANCE, GLES20.GL_UNSIGNED_BYTE, full,
        )

        imageTexture = newTexture()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        textureParams()
        val black = ByteBuffer.allocateDirect(4).put(byteArrayOf(0, 0, 0, 0xFF.toByte()))
        black.clear()
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, black,
        )

        fboTexture = newTexture()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTexture)
        textureParams()
        val noPixels: ByteBuffer? = null
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, MODEL_SIZE, MODEL_SIZE, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, noPixels,
        )
        val framebuffers = IntArray(1)
        GLES20.glGenFramebuffers(1, framebuffers, 0)
        fbo = framebuffers[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(
            GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, fboTexture, 0,
        )
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw RuntimeException("Framebuffer incomplete: $status")

        val texture = SurfaceTexture(cameraTexture)
        texture.setOnFrameAvailableListener(frameListener, handler)
        if (frameWidth > 0 && frameHeight > 0) texture.setDefaultBufferSize(frameWidth, frameHeight)
        surfaceTexture = texture
        cameraSurface = Surface(texture)
    }

    private fun createProgram(): Int {
        val vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragment = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw RuntimeException("Program link failed: $log")
        }
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw RuntimeException("Shader compile failed: $log")
        }
        return shader
    }

    private fun newTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        return ids[0]
    }

    private fun textureParams() {
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    private fun createEglSurface(output: Output) {
        val config = eglConfig ?: return
        val surface = EGL14.eglCreateWindowSurface(eglDisplay, config, output.surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (surface === EGL14.EGL_NO_SURFACE) {
            Log.w(TAG, "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            return
        }
        output.eglSurface = surface
    }

    private fun uploadImage(bitmap: Bitmap) {
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
        textureParams()
        imageAspect = bitmap.width.toFloat() / bitmap.height
        pendingImage = null
        updateImageScale()
    }

    private fun setColor(target: FloatArray, color: Int) {
        target[0] = Color.red(color) / 255f
        target[1] = Color.green(color) / 255f
        target[2] = Color.blue(color) / 255f
    }

    /** The background image covers the frame, so it is scaled around the centre like the frame. */
    private fun updateImageScale() {
        val frameAspect = if (uprightHeight > 0) uprightWidth.toFloat() / uprightHeight else 1f
        if (imageAspect > frameAspect) {
            imageScaleX = frameAspect / imageAspect
            imageScaleY = 1f
        } else {
            imageScaleX = 1f
            imageScaleY = imageAspect / frameAspect
        }
    }

    // ---- Drawing ----

    /**
     * Maps the frame to normalised device coordinates of [output]: the frame is turned by
     * the rotation of the output, centred in a box with the chosen aspect ratio and scaled
     * to cover that box.
     */
    private fun frameToNdc(output: Output): FloatArray {
        val viewWidth = output.width
        val viewHeight = output.height
        val viewAspect = if (viewHeight > 0) viewWidth.toFloat() / viewHeight else 1f
        val boxAspect = when {
            aspect != Aspect.AUTO -> Aspect.boxAspect(aspect, viewWidth, viewHeight)
            mirroredRatio > 0f && viewWidth > 0 && viewHeight > 0 ->
                // A landscape ratio turns with the display, exactly like the fixed ratios do.
                if (mirroredRatio > 1f && viewHeight > viewWidth) 1f / mirroredRatio else mirroredRatio
            else -> viewAspect
        }
        var boxX = 1f
        var boxY = 1f
        if (viewAspect > boxAspect) boxX = boxAspect / viewAspect else boxY = viewAspect / boxAspect

        val rotation = (output.rotation + rotationOffset) % 360
        val quarterTurn = rotation == 90 || rotation == 270
        val frameWidth = if (quarterTurn) uprightHeight else uprightWidth
        val frameHeight = if (quarterTurn) uprightWidth else uprightHeight
        val frameAspect = if (frameHeight > 0) frameWidth.toFloat() / frameHeight else boxAspect
        var fillX = 1f
        var fillY = 1f
        if (frameAspect > boxAspect) fillY = boxAspect / frameAspect else fillX = frameAspect / boxAspect

        // Half extents of the turned frame in the output, in normalised device coordinates.
        val extentX = boxX * fillX
        val extentY = boxY * fillY
        // A front camera is mirrored across the vertical centre line of the frame itself.
        val side = if (mirror) -1f else 1f
        // Each case maps the right and the top of the frame onto the output. A clockwise
        // turn moves the top of the frame to the right side of the output.
        when (rotation) {
            90 -> {
                ndc[0] = 0f
                ndc[1] = -2f * extentY * side
                ndc[4] = 2f * extentX
                ndc[5] = 0f
                ndc[12] = -extentX
                ndc[13] = extentY * side
            }
            180 -> {
                ndc[0] = -2f * extentX * side
                ndc[1] = 0f
                ndc[4] = 0f
                ndc[5] = -2f * extentY
                ndc[12] = extentX * side
                ndc[13] = extentY
            }
            270 -> {
                ndc[0] = 0f
                ndc[1] = 2f * extentY * side
                ndc[4] = -2f * extentX
                ndc[5] = 0f
                ndc[12] = extentX
                ndc[13] = -extentY * side
            }
            else -> {
                ndc[0] = 2f * extentX * side
                ndc[1] = 0f
                ndc[4] = 0f
                ndc[5] = 2f * extentY
                ndc[12] = -extentX * side
                ndc[13] = -extentY
            }
        }
        return ndc
    }

    private fun drawQuad(matrix: FloatArray, mode: Int) {
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, texMatrix, 0)
        GLES20.glUniformMatrix4fv(uFrameToNdc, 1, false, matrix, 0)
        GLES20.glUniform1i(uBgMode, mode)
        GLES20.glUniform3fv(uColorA, 1, colorA, 0)
        GLES20.glUniform3fv(uColorB, 1, colorB, 0)
        GLES20.glUniform1f(uMaskTexel, 1f / MODEL_SIZE)
        GLES20.glUniform2f(uImageScale, imageScaleX, imageScaleY)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTexture)
        GLES20.glUniform1i(uCamera, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, maskTexture)
        GLES20.glUniform1i(uMask, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLES20.glUniform1i(uImage, 2)

        quad.position(0)
        GLES20.glEnableVertexAttribArray(aPosition)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(aPosition)
    }
}
