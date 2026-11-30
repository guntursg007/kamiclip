package com.kamiclip.kaminarich.editor

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * Fits the preview stage inside the available area while keeping the
 * media aspect ratio, like a video canvas: width / height.
 */
class AspectFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var aspectRatio: Float = 9f / 16f
        set(value) {
            if (value > 0f && value != field) {
                field = value
                requestLayout()
            }
        }

    /** Upper bound relative to the screen height, e.g. 0.4 in portrait. */
    var maxHeightFraction: Float = 1f
        set(value) {
            if (value > 0f && value != field) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val screenH = resources.displayMetrics.heightPixels
        var maxW = MeasureSpec.getSize(widthMeasureSpec)
        if (maxW <= 0) maxW = (screenH * aspectRatio).toInt()
        var maxH = MeasureSpec.getSize(heightMeasureSpec)
        if (maxH <= 0 || MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            maxH = screenH
        }
        maxH = minOf(maxH, (screenH * maxHeightFraction).toInt())
        var w = maxW
        var h = (w / aspectRatio).toInt()
        if (h > maxH) {
            h = maxH
            w = (h * aspectRatio).toInt()
        }
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
        )
    }
}
