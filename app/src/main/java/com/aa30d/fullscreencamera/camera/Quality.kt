package com.aa30d.fullscreencamera.camera

import android.util.Size
import com.aa30d.fullscreencamera.R
import kotlin.math.abs

/**
 * Standard output resolutions. A lower resolution means less data per frame and
 * therefore less delay between the sensor and the screen.
 */
enum class Quality(
    val key: String,
    val titleRes: Int,
    val shortLabel: String,
    val targetShortSide: Int,
) {
    SD("sd", R.string.quality_sd, "SD", 480),
    HD("hd", R.string.quality_hd, "HD", 720),
    FHD("fhd", R.string.quality_fhd, "FHD", 1080),
    QHD("qhd", R.string.quality_qhd, "QHD", 1440),
    UHD("uhd", R.string.quality_uhd, "4K", 2160);

    companion object {
        private const val TOLERANCE = 0.15f
        private const val PREFERRED_ASPECT = 16f / 9f

        fun fromKey(key: String?): Quality = entries.firstOrNull { it.key == key } ?: FHD

        /** The size supported by the camera that fits [quality] best, or null when there is none. */
        fun match(sizes: List<Size>, quality: Quality): Size? {
            val target = quality.targetShortSide
            val tolerance = (target * TOLERANCE).toInt().coerceAtLeast(16)
            return sizes
                .filter { abs(minOf(it.width, it.height) - target) <= tolerance }
                .minWithOrNull(
                    compareBy<Size> { abs(minOf(it.width, it.height) - target) }
                        .thenBy { abs(it.width.toFloat() / it.height - PREFERRED_ASPECT) }
                        .thenByDescending { it.width.toLong() * it.height },
                )
        }

        fun available(sizes: List<Size>): List<Quality> = entries.filter { match(sizes, it) != null }

        /** The available quality closest to [wanted]; the lower one wins when two are equally close. */
        fun nearest(available: List<Quality>, wanted: Quality): Quality {
            if (wanted in available) return wanted
            return available.minWithOrNull(
                compareBy<Quality> { abs(it.targetShortSide - wanted.targetShortSide) }
                    .thenBy { it.targetShortSide },
            ) ?: wanted
        }
    }
}
