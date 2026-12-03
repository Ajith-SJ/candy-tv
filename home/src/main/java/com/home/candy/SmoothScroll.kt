package com.home.candy

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.HorizontalScrollView
import android.widget.ScrollView

/*
 * Scroll views that don't jump when focus moves: HomeActivity glides them to the focused card
 * with [glide], the same easing every time, which is what makes the home screen feel smooth.
 */

class Shelf(context: Context, attrs: AttributeSet?) : ScrollView(context, attrs) {
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?) = 0
}

class Row(context: Context, attrs: AttributeSet?) : HorizontalScrollView(context, attrs) {
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?) = 0
}

private val EASE = DecelerateInterpolator(1.8f)

/** Animates [view]'s scroll to (x, y); a new call takes over smoothly from wherever it is. */
fun glide(view: View, x: Int, y: Int) {
    (view.getTag(R.id.glide) as? ValueAnimator)?.cancel()
    val fromX = view.scrollX
    val fromY = view.scrollY
    if (fromX == x && fromY == y) return
    view.setTag(R.id.glide, ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 260
        interpolator = EASE
        addUpdateListener {
            val f = it.animatedFraction
            view.scrollTo(fromX + ((x - fromX) * f).toInt(), fromY + ((y - fromY) * f).toInt())
        }
        start()
    })
}
