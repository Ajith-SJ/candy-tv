package com.home.candy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A faint dotted line, drawn dot by dot (Android's dashed shapes don't show on a line this thin). */
class Dots(c: Context, color: Int = 0x55FFFFFF) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val density = c.resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val r = 0.8f * density
        val step = 5f * density
        var x = r
        while (x < width) { canvas.drawCircle(x, height / 2f, r, paint); x += step }
    }
}
