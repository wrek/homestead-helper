package com.homesteadhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/** The thermometer band control (the user's design,
 *  v3.64; instrument restyle v3.67): one horizontal
 *  track per mode, the band drawn as a glowing segment
 *  between two grip thumbs. the user touches and drags —
 *  a thumb sets its end of the band, a drag on the
 *  segment moves the whole band — in whole degrees,
 *  no typing. The degree value rides each thumb, large,
 *  so the number is where the finger is. Scale is 50
 *  to 80 °F (the user's word, v3.65: the wider 40–100 scale
 *  crowded a four-degree band's thumbs together). The
 *  policy's own validation stands behind it. */
class BandControlView(ctx: Context) : View(ctx) {

    var segmentColor: Int = 0xFFFFB300.toInt()
    var onChanged: ((Int, Int) -> Unit)? = null

    private var lo: Int = 65
    private var hi: Int = 69

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(
            "sans-serif-medium", android.graphics.Typeface.BOLD
        )
    }
    private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f
    }

    companion object {
        const val SCALE_MIN = 50
        const val SCALE_MAX = 80
        const val MIN_GAP = 2
    }

    fun setBand(newLo: Int, newHi: Int) {
        lo = newLo.coerceIn(SCALE_MIN, SCALE_MAX - MIN_GAP)
        hi = newHi.coerceIn(lo + MIN_GAP, SCALE_MAX)
        invalidate()
    }

    val lowI: Int get() = lo
    val highI: Int get() = hi

    override fun onMeasure(
        widthMeasureSpec: Int, heightMeasureSpec: Int
    ) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(
                dp(118f).toInt(), MeasureSpec.EXACTLY
            )
        )
    }

    private fun trackLeft() = dp(20f)
    private fun trackRight() = width - dp(20f)
    private fun trackY() = dp(66f)
    private fun xFor(v: Int): Float =
        trackLeft() + (trackRight() - trackLeft()) *
            (v - SCALE_MIN).toFloat() / (SCALE_MAX - SCALE_MIN)

    private fun valueFor(x: Float): Int {
        val f = (x - trackLeft()) / (trackRight() - trackLeft())
        return (SCALE_MIN + f * (SCALE_MAX - SCALE_MIN))
            .toInt().coerceIn(SCALE_MIN, SCALE_MAX)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val y = trackY()
        val trackH = dp(22f)
        // The track: a deep rounded well.
        trackPaint.color = 0xFF22344A.toInt()
        canvas.drawRoundRect(
            RectF(
                trackLeft(), y - trackH / 2,
                trackRight(), y + trackH / 2
            ),
            trackH / 2, trackH / 2, trackPaint
        )
        // The band: a glow pass, then the segment itself
        // in the band's color.
        val xLo = xFor(lo)
        val xHi = xFor(hi)
        glowPaint.color = segmentColor
        glowPaint.alpha = 70
        canvas.drawRoundRect(
            RectF(
                xLo - dp(3f), y - trackH / 2 - dp(4f),
                xHi + dp(3f), y + trackH / 2 + dp(4f)
            ),
            trackH / 2 + dp(4f), trackH / 2 + dp(4f), glowPaint
        )
        segPaint.color = segmentColor
        canvas.drawRoundRect(
            RectF(xLo, y - trackH / 2, xHi, y + trackH / 2),
            trackH / 2, trackH / 2, segPaint
        )
        // Scale ends, quiet, under the track.
        scalePaint.color = 0xFF9FB2C3.toInt()
        scalePaint.textSize = dp(11.5f)
        scalePaint.textAlign = Paint.Align.LEFT
        canvas.drawText(
            SCALE_MIN.toString(), trackLeft(), y + dp(38f),
            scalePaint
        )
        scalePaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(
            SCALE_MAX.toString(), trackRight(), y + dp(38f),
            scalePaint
        )
        // The thumbs last, over the segment, with their
        // values riding above them.
        drawThumb(canvas, xLo, y, lo)
        drawThumb(canvas, xHi, y, hi)
    }

    private fun drawThumb(
        canvas: Canvas, x: Float, y: Float, value: Int
    ) {
        val r = dp(17f)
        // The value, large, where the finger works.
        valuePaint.color = Color.WHITE
        valuePaint.textSize = dp(19f)
        canvas.drawText(value.toString(), x, y - dp(30f), valuePaint)
        // The grip: a light disc with the band's ring and
        // its dot.
        thumbPaint.color = 0xFFF2F5F7.toInt()
        canvas.drawCircle(x, y, r, thumbPaint)
        ringPaint.color = segmentColor
        ringPaint.strokeWidth = dp(3f)
        canvas.drawCircle(x, y, r - dp(1.5f), ringPaint)
        thumbPaint.color = segmentColor
        canvas.drawCircle(x, y, dp(4.5f), thumbPaint)
    }

    private var dragThumb = 0 // 1 = low, 2 = high, 3 = segment
    private var dragOffset = 0

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val x = event.x
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                val xLo = xFor(lo)
                val xHi = xFor(hi)
                val slop = dp(30f)
                dragThumb = when {
                    kotlin.math.abs(x - xLo) <= slop &&
                        kotlin.math.abs(x - xLo) <=
                        kotlin.math.abs(x - xHi) -> 1
                    kotlin.math.abs(x - xHi) <= slop -> 2
                    x > xLo && x < xHi -> {
                        dragOffset = valueFor(x) - lo
                        3
                    }
                    else -> 0
                }
                if (dragThumb != 0) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    applyDrag(x)
                    return true
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragThumb != 0) {
                    applyDrag(x)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragThumb = 0
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun applyDrag(x: Float) {
        val v = valueFor(x)
        when (dragThumb) {
            1 -> lo = v.coerceIn(SCALE_MIN, hi - MIN_GAP)
            2 -> hi = v.coerceIn(lo + MIN_GAP, SCALE_MAX)
            3 -> {
                val widthDeg = hi - lo
                lo = (v - dragOffset)
                    .coerceIn(SCALE_MIN, SCALE_MAX - widthDeg)
                hi = lo + widthDeg
            }
        }
        invalidate()
        onChanged?.invoke(lo, hi)
    }
}
