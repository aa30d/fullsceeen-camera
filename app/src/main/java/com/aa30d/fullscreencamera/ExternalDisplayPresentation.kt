package com.aa30d.fullscreencamera

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window
import android.view.WindowManager
import com.aa30d.fullscreencamera.camera.CameraEngine

/**
 * Shows the camera on a connected display (HDMI, USB-C or a wireless display) at the native
 * resolution of that display, without any controls.
 */
class ExternalDisplayPresentation : Presentation {

    /** For Android 7 and 8.0, where the themed constructor is not available yet. */
    constructor(context: Context, display: Display) : super(context, display)

    constructor(context: Context, display: Display, theme: Int) : super(context, display, theme)

    private var holder: SurfaceHolder? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.requestFeature(Window.FEATURE_NO_TITLE)
        val preview = SurfaceView(context)
        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val frame = holder.surfaceFrame
                this@ExternalDisplayPresentation.holder = holder
                surfaceWidth = frame.width()
                surfaceHeight = frame.height()
                CameraEngine.addOutput(holder.surface, surfaceWidth, surfaceHeight, rotation())
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                this@ExternalDisplayPresentation.holder = holder
                surfaceWidth = width
                surfaceHeight = height
                CameraEngine.addOutput(holder.surface, width, height, rotation())
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                this@ExternalDisplayPresentation.holder = null
                CameraEngine.removeOutput(holder.surface)
            }
        })
        setContentView(preview)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * Follows the rotation of the phone: the picture is turned with the device, so it goes
     * landscape on the display as soon as the phone is held in landscape.
     */
    fun updateOutput() {
        val holder = holder ?: return
        CameraEngine.addOutput(holder.surface, surfaceWidth, surfaceHeight, rotation())
    }

    /**
     * Clockwise turn of the picture on this display, in degrees. The frame comes out of the
     * camera in the natural orientation of the phone, so it is turned against the rotation
     * of the phone to stay upright for the viewer.
     */
    private fun rotation(): Int {
        val manager = context.getSystemService(DisplayManager::class.java)
        val phone = manager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        return (360 - phone * 90) % 360
    }
}
