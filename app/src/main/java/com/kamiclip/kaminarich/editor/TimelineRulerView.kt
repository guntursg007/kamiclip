package com.kamiclip.kaminarich.editor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.kamiclip.kaminarich.R
import java.util.Locale

/**
 * Time ruler above the lanes. Lives inside the same horizontal scroll as the
 * lanes, so it moves with the timeline; tick spacing follows the zoom level.
 */
class TimelineRulerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var pixelsPerSecond: Float = 60f
        set(value) {
            if (value > 0f && value != field) {
                field = value
                invalidate()
            }
        }

    var contentWidth: Int = 0
        set(value) {
            if (value != field) {
                field = value
                requestLayout()
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ed_text_muted)
        strokeWidth = density
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.ed_text_muted)
        textSize = 10f * resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (contentWidth > 0) contentWidth else MeasureSpec.getSize(widthMeasureSpec)
        val h = resources.getDimensionPixelSize(R.dimen.ed_ruler_height)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        if (w <= 0 || pixelsPerSecond <= 0f) return
        val minLabel = 44f * density
        val steps = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600)
        val labelStep = steps.firstOrNull { it * pixelsPerSecond >= minLabel } ?: 600
        val minorStep = when {
            pixelsPerSecond >= 24f * density -> 1
            pixelsPerSecond >= 8f * density -> 5
            else -> labelStep
        }
        val bottom = height.toFloat()
        var sec = 0
        while (sec * pixelsPerSecond <= w) {
            val x = sec * pixelsPerSecond
            val labelled = sec % labelStep == 0
            val tick = (if (labelled) 8f else 4f) * density
            canvas.drawLine(x, bottom - tick, x, bottom, tickPaint)
            if (labelled) {
                canvas.drawText(
                    formatTime(sec),
                    x + 3f * density,
                    bottom - 10f * density,
                    labelPaint
                )
            }
            sec += minorStep
        }
        canvas.drawLine(0f, bottom - 0.5f, w.toFloat(), bottom - 0.5f, tickPaint)
    }

    private fun formatTime(sec: Int): String {
        val m = sec / 60
        val s = sec % 60
        return String.format(Locale.US, "%d:%02d", m, s)
    }
}
