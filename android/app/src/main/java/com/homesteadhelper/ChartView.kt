package com.homesteadhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** A simple voltage-history polyline drawn from the app's own
 *  readings, with the 25.0 V generator line dashed across. */
class ChartView(context: Context) : View(context) {
    var points: List<Double> = emptyList()

    // Face colors (v3.37): set by the activity from the
    // active palette; the defaults are the old face's.
    /** The dashed threshold line's value, or null for no
     *  line (temperature series, v3.40). Voltage charts keep
     *  the 25.0 V generator line by default. */
    var thresholdV: Double? = 25.0

    var lineColor: Int = Color.rgb(33, 150, 243)
        set(value) {
            field = value
            line.color = value
        }
    var labelColor: Int = Color.DKGRAY
        set(value) {
            field = value
            label.color = value
        }

    private val line = Paint().apply {
        color = Color.rgb(33, 150, 243)
        strokeWidth = 4f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }
    private val dash = Paint().apply {
        color = Color.rgb(211, 47, 47)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val label = Paint().apply {
        color = Color.DKGRAY
        textSize = 30f
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.size < 2) {
            canvas.drawText("Not enough readings yet for a chart.", 16f, 60f, label)
            return
        }
        // Scale: a voltage chart (thresholdV set) keeps the
        // bank's 24-28 V window around the dashed line; any
        // other series (v3.40 detail views: temperatures)
        // scales to its own span with padding.
        val tv = thresholdV
        val lo: Double
        val hi: Double
        if (tv != null) {
            lo = minOf(tv - 1.0, points.min())
            hi = maxOf(tv + 3.0, points.max())
        } else {
            val span = maxOf(points.max() - points.min(), 0.5)
            lo = points.min() - span * 0.15
            hi = points.max() + span * 0.15
        }
        val w = width.toFloat()
        val h = height.toFloat()
        fun y(v: Double): Float = (h - ((v - lo) / (hi - lo)) * h).toFloat()
        if (tv != null) {
            // Dashed threshold line (25.0 V generator line on
            // the voltage charts).
            var x = 0f
            while (x < w) {
                canvas.drawLine(x, y(tv), minOf(x + 18f, w), y(tv), dash)
                x += 30f
            }
            canvas.drawText("%.1f V".format(tv), 8f, y(tv) - 8f, label)
        }
        val step = w / (points.size - 1)
        var px = 0f
        var py = y(points[0])
        for (i in 1 until points.size) {
            val nx = i * step
            val ny = y(points[i])
            canvas.drawLine(px, py, nx, ny, line)
            px = nx
            py = ny
        }
        canvas.drawText(
            "low " + "%.2f".format(points.min()) + "  high " + "%.2f".format(points.max()),
            8f, h - 10f, label
        )
    }
}
