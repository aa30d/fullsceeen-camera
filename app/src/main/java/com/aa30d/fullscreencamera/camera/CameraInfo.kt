package com.aa30d.fullscreencamera.camera

import android.hardware.camera2.CameraCharacteristics
import android.util.Range
import android.util.Size

/** A camera of the device together with the output sizes and frame rates it supports. */
data class CameraInfo(
    val id: String,
    val facing: Int,
    val sizes: List<Size>,
    val sensorOrientation: Int,
    val fpsRanges: List<Range<Int>>,
    val afModes: List<Int>,
) {
    val isFront: Boolean
        get() = facing == CameraCharacteristics.LENS_FACING_FRONT

    /** True when the sensor is mounted rotated, so an upright frame is height x width. */
    val swapped: Boolean
        get() = sensorOrientation == 90 || sensorOrientation == 270
}
