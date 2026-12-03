package com.aa30d.fullscreencamera.camera

import android.graphics.Bitmap

/** What is drawn behind the person when background replacement is on. */
sealed class Background {
    object None : Background()

    data class Solid(val color: Int) : Background()

    data class Gradient(val startColor: Int, val endColor: Int) : Background()

    data class Image(val bitmap: Bitmap) : Background()
}
