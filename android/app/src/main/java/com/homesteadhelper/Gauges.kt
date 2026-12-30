package com.homesteadhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** The gauge language of the v3.66 face: the web
 *  dashboard's arc dial brought into the app, a band
 *  bar that shows the temperature against the band in
 *  force, and a ten-step level visual. All three draw
 *  from caller-set state on every refresh, the way the
 *  text faces did; color always pairs with the words
 *  beside the gauge, never carries meaning alone. */

class ArcGaugeView(ctx: Context) : View(ctx) {
    /** 0..1 along the dial, or null for no reading. */
    var fraction: Float? = null
    var displayText: String = "—"
    var caption: String = ""
    var arcColor: Int = Color.rgb(224, 168, 60)
    var trackColor: Int = Color.rgb(34, 52, 74)
    var textColor: Int = Color.rgb(242, 245, 247)
    var subColor: Int = Color.rgb(159, 178, 195)

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(
            android.graphics.Typeface.MONOSPACE,
            android.graphics.Typeface.BOLD
        )
    }
    private val captionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    override fun onMeasure(
        widthMeasureSpec: Int, heightMeasureSpec: Int
    ) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                dp(178f).toInt(), MeasureSpec.EXACTLY
            )
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val stroke = dp(13f)
        trackPaint.strokeWidth = stroke
        trackPaint.color = trackColor
        arcPaint.strokeWidth = stroke
        arcPaint.color = arcColor
        val pad = stroke / 2 + dp(6f)
        val size = minOf(width.toFloat(), height.toFloat() * 1.25f)
        val cx = width / 2f
        val cy = height / 2f + dp(6f)
        val r = size / 2 - pad
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        // 240-degree dial, opening at the bottom — the
        // dashboard's gauge family.
        canvas.drawArc(oval, 150f, 240f, false, trackPaint)
        val f = fraction
        if (f != null) {
            canvas.drawArc(
                oval, 150f, 240f * f.coerceIn(0f, 1f),
                false, arcPaint
            )
        }
        valuePaint.color = textColor
        valuePaint.textSize = dp(43f)
        canvas.drawText(
            displayText, cx, cy + dp(4f), valuePaint
        )
        if (caption.isNotEmpty()) {
            captionPaint.color = subColor
            captionPaint.textSize = dp(13.5f)
            canvas.drawText(
                caption, cx, cy + dp(28f), captionPaint
            )
        }
    }
}

/** The band in force against the cabin temperature: a
 *  horizontal bar whose filled segment is the band,
 *  with the current temperature as a marker riding it.
 *  The scale breathes around the band and the reading
 *  (±4° of margin), so the marker's position inside or
 *  outside the band is the whole story at a glance. */
class BandBarView(ctx: Context) : View(ctx) {
    var bandLow: Double = Double.NaN
    var bandHigh: Double = Double.NaN
    var current: Double = Double.NaN
    var segColor: Int = Color.rgb(94, 168, 232)
    var markerColor: Int = Color.rgb(76, 195, 138)
    var trackColor: Int = Color.rgb(34, 52, 74)
    var textColor: Int = Color.rgb(159, 178, 195)

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f
    }

    override fun onMeasure(
        widthMeasureSpec: Int, heightMeasureSpec: Int
    ) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                dp(64f).toInt(), MeasureSpec.EXACTLY
            )
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (bandLow.isNaN() || bandHigh.isNaN()) return
        var lo = minOf(bandLow, if (current.isNaN()) bandLow else current) - 4.0
        var hi = maxOf(bandHigh, if (current.isNaN()) bandHigh else current) + 4.0
        if (hi - lo < 10.0) {
            val mid = (lo + hi) / 2
            lo = mid - 5.0
            hi = mid + 5.0
        }
        val left = dp(8f)
        val right = width - dp(8f)
        val y = dp(26f)
        val h = dp(12f)
        fun x(v: Double): Float =
            (left + (right - left) * (v - lo) / (hi - lo)).toFloat()
        trackPaint.color = trackColor
        canvas.drawRoundRect(
            RectF(left, y, right, y + h), h / 2, h / 2, trackPaint
        )
        segPaint.color = segColor
        canvas.drawRoundRect(
            RectF(x(bandLow), y, x(bandHigh), y + h),
            h / 2, h / 2, segPaint
        )
        labelPaint.color = textColor
        labelPaint.textSize = dp(11.5f)
        labelPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(
            "${bandLow.toInt()}°", x(bandLow), y + h + dp(16f),
            labelPaint
        )
        canvas.drawText(
            "${bandHigh.toInt()}°", x(bandHigh), y + h + dp(16f),
            labelPaint
        )
        if (!current.isNaN()) {
            val mx = x(current)
            markerPaint.color = markerColor
            canvas.drawRect(
                mx - dp(1.5f), y - dp(7f), mx + dp(1.5f),
                y + h + dp(3f), markerPaint
            )
            val tri = android.graphics.Path()
            tri.moveTo(mx - dp(6f), y - dp(15f))
            tri.lineTo(mx + dp(6f), y - dp(15f))
            tri.lineTo(mx, y - dp(7f))
            tri.close()
            canvas.drawPath(tri, markerPaint)
        }
    }
}

/** The tappable level control (v3.67): the banner's
 *  ten-step language made into the control itself.
 *  Each step carries its number; tapping a step asks
 *  for that level through the same command road the
 *  old stepper used. The filled steps show the level
 *  the heater's own read confirms — the control never
 *  shows a level the read has not confirmed. */
class LevelControlView(ctx: Context) : View(ctx) {
    var level: Int = 0
    var fillColor: Int = Color.rgb(224, 168, 60)
    var dimColor: Int = Color.rgb(34, 52, 74)
    var onAccent: Int = Color.rgb(16, 28, 38)
    var dimText: Int = Color.rgb(159, 178, 195)
    var onPick: ((Int) -> Unit)? = null

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(
            "sans-serif-medium", android.graphics.Typeface.BOLD
        )
    }

    override fun onMeasure(
        widthMeasureSpec: Int, heightMeasureSpec: Int
    ) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                dp(44f).toInt(), MeasureSpec.EXACTLY
            )
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = dp(5f)
        val w = (width - gap * 9) / 10f
        t.textSize = dp(14f)
        for (i in 0 until 10) {
            val filled = i < level
            p.color = if (filled) fillColor else dimColor
            val x = i * (w + gap)
            canvas.drawRoundRect(
                RectF(x, 0f, x + w, height.toFloat()),
                dp(8f), dp(8f), p
            )
            t.color = if (filled) onAccent else dimText
            canvas.drawText(
                (i + 1).toString(), x + w / 2,
                height / 2f + dp(5f), t
            )
        }
    }

    override fun onTouchEvent(
        event: android.view.MotionEvent
    ): Boolean {
        if (!isEnabled) return false
        if (event.action == android.view.MotionEvent.ACTION_UP) {
            val gap = dp(5f)
            val w = (width - gap * 9) / 10f
            val idx = (event.x / (w + gap)).toInt()
                .coerceIn(0, 9)
            val pick = idx + 1
            if (pick != level) onPick?.invoke(pick)
            performClick()
            return true
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** The heater's level as ten steps: filled to the
 *  level when the unit runs, all dim when it stands
 *  off. A visual, not a text line (the user's order). */
class LevelStepsView(ctx: Context) : View(ctx) {
    var level: Int = 0
    var fillColor: Int = Color.rgb(224, 168, 60)
    var dimColor: Int = Color.rgb(34, 52, 74)

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(
        widthMeasureSpec: Int, heightMeasureSpec: Int
    ) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                dp(16f).toInt(), MeasureSpec.EXACTLY
            )
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = dp(4f)
        val w = (width - gap * 9) / 10f
        for (i in 0 until 10) {
            p.color = if (i < level) fillColor else dimColor
            val x = i * (w + gap)
            canvas.drawRoundRect(
                RectF(x, 0f, x + w, height.toFloat()),
                dp(4f), dp(4f), p
            )
        }
    }
}
