package com.home.tvbrowser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import kotlin.math.min

/**
 * On-screen pointer driven by the remote's D-pad. Movement accelerates while a
 * direction is held; pushing against an edge reports it so the page can scroll.
 *
 * Drawn inside the browser window and fully removed (INVISIBLE) when idle. A separate popup
 * window was tried: on the Chromecast any second window makes the compositor fall back to
 * GPU composition of the whole 4K frame, which is far worse for video.
 */
class CursorView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    interface Listener {
        fun onCursorClick(x: Float, y: Float)
        fun onCursorHover(x: Float, y: Float)
        /** Called every frame while pushing into a scroll zone; heldMs grows while held there. */
        fun onCursorEdge(dx: Int, dy: Int, heldMs: Long)

        /** Pointer faded out after being idle: the page should see the mouse leave. */
        fun onCursorIdle(x: Float, y: Float)
    }

    var listener: Listener? = null

    /** Area the cursor may move in, in this view's coordinates. */
    var bounds = RectF()
        set(value) {
            field = value
            if (!placed && !value.isEmpty) {
                cx = value.centerX(); cy = value.centerY(); placed = true
            }
            cx = cx.coerceIn(value.left, value.right - 1)
            cy = cy.coerceIn(value.top, value.bottom - 1)
            if (shown) invalidate()
        }

    var cx = 0f
        private set
    var cy = 0f
        private set

    private var placed = false
    private var shown = false
    private var left = false
    private var right = false
    private var up = false
    private var down = false
    private var holdStart = 0L
    private var edgeStart = 0L
    private var lastHover = 0L
    private var pressed = false
    private var running = false

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC8C96A.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF062B2A.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * dp
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }

    private val hideRunnable = Runnable {
        hideNow()
        listener?.onCursorIdle(cx, cy)
    }

    init {
        isFocusable = false
        isClickable = false
        visibility = INVISIBLE
    }

    val isShowing get() = shown

    fun show() {
        removeCallbacks(hideRunnable)
        shown = true
        visibility = VISIBLE
        postDelayed(hideRunnable, HIDE_MS)
    }

    fun hideNow() {
        releaseAll()
        removeCallbacks(hideRunnable)
        shown = false
        visibility = INVISIBLE
    }

    fun releaseAll() {
        left = false; right = false; up = false; down = false; pressed = false
    }

    override fun onDraw(canvas: Canvas) {
        val r = (if (pressed) 7f else 10f) * dp
        canvas.drawCircle(cx + 1.5f * dp, cy + 1.5f * dp, r, shadow)
        canvas.drawCircle(cx, cy, r, fill)
        canvas.drawCircle(cx, cy, r, ring)
    }

    /** Returns true if the key was a cursor key and has been handled. */
    fun onKey(e: KeyEvent): Boolean {
        val isDown = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> left = isDown
            KeyEvent.KEYCODE_DPAD_RIGHT -> right = isDown
            KeyEvent.KEYCODE_DPAD_UP -> up = isDown
            KeyEvent.KEYCODE_DPAD_DOWN -> down = isDown
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                if (isDown && e.repeatCount == 0) {
                    pressed = true; show(); invalidate()
                } else if (!isDown && pressed) {
                    pressed = false; invalidate()
                    listener?.onCursorClick(cx, cy)
                }
                return true
            }
            else -> return false
        }
        if (isDown && !running) {
            holdStart = SystemClock.uptimeMillis()
            running = true
            postOnAnimation(tick)
        }
        show()
        return true
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!(left || right || up || down)) {
                running = false
                edgeStart = 0L
                listener?.onCursorHover(cx, cy) // settle hover on the final position
                return
            }
            val now = SystemClock.uptimeMillis()
            val step = min(MAX_STEP, BASE_STEP + (now - holdStart) * ACCEL) * dp
            val dx = (if (right) 1 else 0) - (if (left) 1 else 0)
            val dy = (if (down) 1 else 0) - (if (up) 1 else 0)
            val nx = cx + dx * step
            val ny = cy + dy * step
            cx = nx.coerceIn(bounds.left, bounds.right - 1)
            cy = ny.coerceIn(bounds.top, bounds.bottom - 1)

            // Vertical scrolling starts inside a band near the top/bottom so the pointer doesn't
            // have to travel all the way; horizontal scrolling (rows of posters) at the side edge.
            val zone = bounds.height() * EDGE_ZONE
            val ex = if (dx < 0 && nx <= bounds.left) -1 else if (dx > 0 && nx >= bounds.right - 1) 1 else 0
            val ey = if (dy < 0 && cy <= bounds.top + zone) -1 else if (dy > 0 && cy >= bounds.bottom - 1 - zone) 1 else 0
            if (ex != 0 || ey != 0) {
                if (edgeStart == 0L) edgeStart = now
                listener?.onCursorEdge(ex, ey, now - edgeStart)
            } else {
                edgeStart = 0L
            }
            // No hover while scrolling: rows passing under a resting pointer would expand cards
            // and start trailer loads. The settle-hover on release covers the final position.
            if (ex == 0 && ey == 0 && now - lastHover >= HOVER_INTERVAL_MS) {
                lastHover = now
                listener?.onCursorHover(cx, cy)
            }
            show()
            invalidate()
            postOnAnimation(this)
        }
    }

    companion object {
        private const val HIDE_MS = 8000L
        private const val EDGE_ZONE = 0.08f
        private const val HOVER_INTERVAL_MS = 100L
        // Movement per frame, in dp.
        private const val BASE_STEP = 3f
        private const val MAX_STEP = 18f
        private const val ACCEL = 0.014f
    }
}
