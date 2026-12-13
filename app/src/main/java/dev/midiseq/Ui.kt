package dev.midiseq

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/** Shared colours and drawing helpers for the flat, rounded look. */
class Ui {
    val ink = Color.rgb(28, 28, 30)
    val inkSoft = Color.rgb(120, 120, 128)
    val surface = Color.rgb(238, 238, 241)
    val surfaceAlt = Color.rgb(222, 222, 227)
    val divider = Color.rgb(214, 214, 220)
    val dark = Color.rgb(48, 48, 52)
    val playGreen = Color.rgb(46, 160, 67)
    val recRed = Color.rgb(229, 57, 53)
    val waitAmber = Color.rgb(251, 140, 0)

    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val bold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    private val fill = Paint().apply { style = Paint.Style.FILL; isAntiAlias = true }
    private val stroke = Paint().apply { style = Paint.Style.STROKE; isAntiAlias = true }
    private val text = Paint().apply { isAntiAlias = true; typeface = medium }
    private val tmp = RectF()

    fun tint(c: Int, amount: Float): Int = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * (1 - amount)).toInt(),
        (Color.green(c) + (255 - Color.green(c)) * (1 - amount)).toInt(),
        (Color.blue(c) + (255 - Color.blue(c)) * (1 - amount)).toInt(),
    )

    fun rr(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, radius: Float = 8f) {
        fill.color = color
        tmp.set(l, t, r, b)
        c.drawRoundRect(tmp, radius, radius, fill)
    }

    fun rr(c: Canvas, r: RectF, color: Int, radius: Float = 8f) {
        rr(c, r.left, r.top, r.right, r.bottom, color, radius)
    }

    fun rrOutline(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int, width: Float, radius: Float = 8f) {
        stroke.color = color
        stroke.strokeWidth = width
        tmp.set(l + width / 2, t + width / 2, r - width / 2, b - width / 2)
        c.drawRoundRect(tmp, radius, radius, stroke)
    }

    fun dot(c: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        fill.color = color
        c.drawCircle(x, y, radius, fill)
    }

    fun label(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int = ink, face: Typeface = medium) {
        text.textSize = size
        text.color = color
        text.typeface = face
        c.drawText(s, x, y, text)
    }

    fun centred(c: Canvas, s: String, r: RectF, size: Float, color: Int, face: Typeface = medium) {
        text.textSize = size
        text.color = color
        text.typeface = face
        val tw = text.measureText(s)
        val fm = text.fontMetrics
        c.drawText(s, r.centerX() - tw / 2, r.centerY() - (fm.ascent + fm.descent) / 2, text)
    }

    fun fit(s: String, width: Float, size: Float): String {
        text.textSize = size
        var out = s
        while (out.length > 1 && text.measureText(out) > width) out = out.dropLast(1)
        return out
    }

    /** Flat rounded button: light fills get dark text, colours get white text. */
    fun button(c: Canvas, r: RectF, s: String, color: Int = surface, size: Float = 18f) {
        rr(c, r, color, 12f)
        val light = Color.red(color) + Color.green(color) + Color.blue(color) > 600
        centred(c, s, r, size, if (light) ink else Color.WHITE)
    }
}
