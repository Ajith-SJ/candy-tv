package com.home.candy

import android.content.Context
import android.graphics.Outline
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/**
 * A focusable card. Its content sits in [inner], drawn once into a GPU texture; the focus ring
 * and the grow-on-focus live on this outer frame, outside that texture. So moving focus only
 * redraws a ring, never the poster and text underneath (on this GPU that was most of the cost
 * of every focus move).
 */
class Card(c: Context, radiusDp: Float, ring: Int = R.drawable.tile_ring, private val focusScale: Float = 1.06f) : FrameLayout(c) {
    val inner = FrameLayout(c)

    init {
        isFocusable = true
        isClickable = true
        foreground = c.getDrawable(ring)
        val r = radiusDp * c.resources.displayMetrics.density
        inner.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, r)
        }
        inner.clipToOutline = true
        inner.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        super.addView(inner, -1, LayoutParams(-1, -1))
        setOnFocusChangeListener { v, has -> grow(v, has, focusScale) }
    }

    /** Everything added to the card goes into the cached content. */
    override fun addView(child: View, index: Int, params: ViewGroup.LayoutParams) {
        if (child === inner) super.addView(child, index, params) else inner.addView(child, index, params)
    }

    companion object {
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

        fun grow(v: View, has: Boolean, scale: Float) {
            val s = if (has) scale else 1f
            v.animate().scaleX(s).scaleY(s).setInterpolator(EASE).setDuration(180).start()
        }
    }
}
