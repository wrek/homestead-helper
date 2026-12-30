package com.homesteadhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The drill-down graph (v3.66): one metric over time,
 *  drawn on a true time axis from the server's served
 *  series. Honesty rules, drawn not promised: where the
 *  record has no readings longer than the metric's gap
 *  threshold, the line BREAKS and the silent span is
 *  shaded — nothing is interpolated into a smooth lie.
 *  Points are (epochMs, value) bucket means from
 *  series.json; the stats line beside the graph says
 *  what the window holds. */
class GraphView(ctx: Context) : View(ctx) {
    var points: List<Pair<Long, Double>> = emptyList()
    var windowStartMs: Long = 0
    var windowEndMs: Long = 0
    /** Silence longer than this breaks the line. */
    var gapMs: Long = 20 * 60_000L
    /** Step rendering for level-like metrics. */
    var stepMode: Boolean = false
    var lineColor: Int = Color.rgb(224, 168, 60)
    var gridColor: Int = Color.rgb(46, 67, 92)
    var textColor: Int = Color.rgb(159, 178, 195)
    var gapColor: Int = 0x14FFB300
    var formatValue: (Double) -> String = { "%.1f".format(it) }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val leftPad = dp(44f)
        val rightPad = dp(10f)
        val topPad = dp(10f)
        val botPad = dp(22f)
        val plotW = width - leftPad - rightPad
        val plotH = height - topPad - botPad
        if (plotW <= 0 || plotH <= 0) return
        labelPaint.textSize = dp(11f)
        if (points.size < 2 || windowEndMs <= windowStartMs) {
            labelPaint.color = textColor
            labelPaint.textAlign = Paint.Align.LEFT
            canvas.drawText(
                "No readings in this window yet.",
                leftPad, topPad + dp(16f), labelPaint
            )
            return
        }
        var lo = points.minOf { it.second }
        var hi = points.maxOf { it.second }
        val span = maxOf(hi - lo, 0.5)
        lo -= span * 0.12
        hi += span * 0.12
        fun x(t: Long): Float =
            leftPad + plotW * (t - windowStartMs).toFloat() /
                (windowEndMs - windowStartMs).toFloat()
        fun y(v: Double): Float =
            (topPad + plotH - plotH * (v - lo) / (hi - lo)).toFloat()
        // Grid: three rows with their values.
        gridPaint.color = gridColor
        labelPaint.color = textColor
        labelPaint.textAlign = Paint.Align.RIGHT
        for (i in 0..2) {
            val gv = lo + (hi - lo) * i / 2.0
            val gy = y(gv)
            canvas.drawLine(leftPad, gy, width - rightPad, gy, gridPaint)
            canvas.drawText(
                formatValue(gv), leftPad - dp(5f), gy + dp(4f),
                labelPaint
            )
        }
        // Silent spans shaded first, under the line.
        fillPaint.color = gapColor
        for (i in 1 until points.size) {
            val gap = points[i].first - points[i - 1].first
            if (gap > gapMs) {
                canvas.drawRect(
                    RectF(
                        x(points[i - 1].first), topPad,
                        x(points[i].first), topPad + plotH
                    ),
                    fillPaint
                )
            }
        }
        // The line, broken at every gap.
        linePaint.color = lineColor
        val path = android.graphics.Path()
        var pen = false
        for (i in points.indices) {
            val (t, v) = points[i]
            val px = x(t)
            val py = y(v)
            if (!pen) {
                path.moveTo(px, py)
                pen = true
            } else {
                val prev = points[i - 1]
                if (t - prev.first > gapMs) {
                    path.moveTo(px, py)
                } else if (stepMode) {
                    path.lineTo(px, y(prev.second))
                    path.lineTo(px, py)
                } else {
                    path.lineTo(px, py)
                }
            }
        }
        canvas.drawPath(path, linePaint)
        // The last reading's dot.
        val last = points.last()
        dotPaint.color = lineColor
        canvas.drawCircle(x(last.first), y(last.second), dp(3.5f), dotPaint)
        // Time labels: window ends.
        val fmt = if (windowEndMs - windowStartMs <= 50L * 3600_000L) {
            SimpleDateFormat("HH:mm", Locale.US)
        } else {
            SimpleDateFormat("MMM d", Locale.US)
        }
        labelPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(
            fmt.format(Date(windowStartMs)), leftPad,
            height - dp(6f), labelPaint
        )
        labelPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(
            fmt.format(Date(windowEndMs)), width - rightPad,
            height - dp(6f), labelPaint
        )
    }
}
