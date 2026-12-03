package com.aa30d.fullscreencamera.camera

/** Shape of the preview area. [ratio] is width divided by height; zero means "follow the display". */
enum class Aspect(val key: String, val ratio: Float) {
    AUTO("auto", 0f),
    R16_9("16:9", 16f / 9f),
    R4_3("4:3", 4f / 3f),
    R1_1("1:1", 1f),
    R21_9("21:9", 21f / 9f),
    R9_16("9:16", 9f / 16f);

    companion object {
        fun fromKey(key: String?): Aspect = entries.firstOrNull { it.key == key } ?: AUTO

        /**
         * Width divided by height of the preview box on a display of [viewWidth] x [viewHeight].
         * Landscape ratios follow the orientation of the display, so 16:9 on a phone held in
         * portrait is a tall 9:16 box; portrait ratios stay as they are on every display.
         */
        fun boxAspect(aspect: Aspect, viewWidth: Int, viewHeight: Int): Float {
            if (aspect == AUTO || viewWidth <= 0 || viewHeight <= 0) {
                return if (viewHeight > 0) viewWidth.toFloat() / viewHeight else 1f
            }
            val ratio = aspect.ratio
            return if (ratio > 1f && viewHeight > viewWidth) 1f / ratio else ratio
        }
    }
}
