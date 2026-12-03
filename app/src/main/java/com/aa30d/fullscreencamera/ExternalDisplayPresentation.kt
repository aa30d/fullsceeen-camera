package com.aa30d.fullscreencamera

import android.app.Presentation
import android.content.Context
import android.os.Bundle
import android.view.Display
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.requestFeature(Window.FEATURE_NO_TITLE)
        val preview = SurfaceView(context)
        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                val frame = holder.surfaceFrame
                CameraEngine.addOutput(holder.surface, frame.width(), frame.height())
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                CameraEngine.addOutput(holder.surface, width, height)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                CameraEngine.removeOutput(holder.surface)
            }
        })
        setContentView(preview)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}
