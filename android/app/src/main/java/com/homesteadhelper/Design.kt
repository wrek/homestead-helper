package com.homesteadhelper

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/** The Homestead Helper face tokens (v3.37): Brand and
 *  Logo's identity layer as adopted into the design spec
 *  of 2026-12-22, and the approved mockup of 2026-12-23.
 *  Two faces, one layout: CABIN (deep navy, house gold)
 *  is the default; DAYLIGHT is the same layout on warm
 *  paper for sunlight. Colors are tokens in one place so
 *  the face switch is a swap, never a hunt. Status is
 *  never carried by color alone — every status color
 *  pairs with its word on the faces themselves. */
data class Palette(
    val bg: Int,
    val surface: Int,
    val raised: Int,
    val border: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val primaryAction: Int,
    val onPrimaryAction: Int,
    val ok: Int,
    val warn: Int,
    val alert: Int,
    val info: Int,
    val staleBadgeBg: Int,
    val staleBadgeText: Int,
    val bannerOnBg: Int
)

object Design {
    fun palette(face: String): Palette =
        if (face == "daylight") DAYLIGHT else CABIN

    private fun hex(s: String): Int = Color.parseColor(s)

    val CABIN = Palette(
        bg = hex("#0E1620"),
        surface = hex("#182635"),
        raised = hex("#22344A"),
        border = hex("#2E435C"),
        textPrimary = hex("#F2F5F7"),
        textSecondary = hex("#9FB2C3"),
        accent = hex("#E0A83C"),
        onAccent = hex("#101C26"),
        primaryAction = hex("#E0A83C"),
        onPrimaryAction = hex("#101C26"),
        ok = hex("#4CC38A"),
        warn = hex("#E8A33D"),
        alert = hex("#E5534B"),
        info = hex("#5EA8E8"),
        staleBadgeBg = hex("#E8A33D"),
        staleBadgeText = hex("#101C26"),
        bannerOnBg = hex("#3C3D36")
    )

    val DAYLIGHT = Palette(
        bg = hex("#F6F4EE"),
        surface = hex("#FFFFFF"),
        raised = hex("#EAE7DB"),
        border = hex("#C4CBD2"),
        textPrimary = hex("#101C26"),
        textSecondary = hex("#43566A"),
        accent = hex("#A8741A"),
        onAccent = hex("#FFFFFF"),
        primaryAction = hex("#17456E"),
        onPrimaryAction = hex("#FFFFFF"),
        ok = hex("#177245"),
        warn = hex("#9A6206"),
        alert = hex("#B3261E"),
        info = hex("#175C9E"),
        staleBadgeBg = hex("#E8A33D"),
        staleBadgeText = hex("#101C26"),
        bannerOnBg = hex("#FFF4DF")
    )
}

/** A small history sparkline (Wattline pattern): a plain
 *  polyline of the values given, in one accent stroke,
 *  no axes — the tile around it carries the numbers. */
class SparkView(context: Context) : View(context) {
    var points: List<Double> = emptyList()
    var stroke: Int = Color.rgb(224, 168, 60)

    private val line = Paint().apply {
        strokeWidth = 3.5f
        style = Paint.Style.STROKE
        isAntiAlias = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.size < 2) return
        line.color = stroke
        val lo = points.min()
        val hi = points.max()
        val span = if (hi - lo < 0.05) 0.05 else hi - lo
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = 4f
        val path = android.graphics.Path()
        points.forEachIndexed { i, v ->
            val x = pad + (w - 2 * pad) * i / (points.size - 1)
            val y = (h - pad - ((v - lo) / span) * (h - 2 * pad)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, line)
    }
}
