package com.example.devicelink.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min

class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var samples: List<Int> = emptyList()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2196F3")
        strokeWidth = dp(2f)
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#33888888")
        strokeWidth = dp(1f)
        style = Paint.Style.STROKE
    }

    private val path = Path()

    fun setSamples(values: List<Int>) {
        samples = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft.toFloat()
        val top = paddingTop.toFloat()
        val right = (width - paddingRight).toFloat()
        val bottom = (height - paddingBottom).toFloat()
        if (right <= left || bottom <= top) return

        drawGrid(canvas, left, top, right, bottom)
        if (samples.size < 2) return

        var minValue = Int.MAX_VALUE
        var maxValue = Int.MIN_VALUE
        for (sample in samples) {
            minValue = min(minValue, sample)
            maxValue = max(maxValue, sample)
        }
        if (minValue == maxValue) {
            minValue -= 1
            maxValue += 1
        }

        val inset = dp(10f)
        val chartLeft = left + inset
        val chartRight = right - inset
        val chartTop = top + inset
        val chartBottom = bottom - inset
        val chartHeight = chartBottom - chartTop
        val chartWidth = chartRight - chartLeft
        val range = (maxValue - minValue).toFloat()

        path.reset()
        for (index in samples.indices) {
            val x = chartLeft + chartWidth * index / (samples.size - 1)
            val normalized = (samples[index] - minValue) / range
            val y = chartBottom - normalized * chartHeight
            if (index == 0) {
                path.moveTo(x, y)
            } else {
                path.lineTo(x, y)
            }
        }
        canvas.drawPath(path, linePaint)
    }

    private fun drawGrid(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        for (index in 1..3) {
            val y = top + (bottom - top) * index / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        for (index in 1..3) {
            val x = left + (right - left) * index / 4f
            canvas.drawLine(x, top, x, bottom, gridPaint)
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
