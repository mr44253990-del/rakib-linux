package com.rakib.linux.vnc

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Android View that draws the VNC framebuffer (scaled to fit, keeping
 * aspect ratio) and translates touch into RFB pointer events.
 *
 * Touch model (simple, phone-friendly):
 * - tap = left click (down + up at the tap point)
 * - drag = move with the left button held (for dragging windows)
 * - two-finger tap = right click
 */
class VncView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var client: RfbClient? = null

    private val paint = Paint().apply { isFilterBitmap = true }
    private val bgPaint = Paint().apply { color = Color.BLACK }
    private val dstRect = Rect()

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    fun refresh() {
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val bitmap = client?.currentBitmap() ?: return
        if (bitmap.isRecycled) return
        val scale = minOf(
            width.toFloat() / bitmap.width,
            height.toFloat() / bitmap.height
        )
        val dw = (bitmap.width * scale).toInt()
        val dh = (bitmap.height * scale).toInt()
        val dx = (width - dw) / 2
        val dy = (height - dh) / 2
        dstRect.set(dx, dy, dx + dw, dy + dh)
        canvas.drawBitmap(bitmap, null, dstRect, paint)
    }

    private fun viewToFb(x: Float, y: Float): Pair<Int, Int>? {
        val c = client ?: return null
        val bw = c.width
        val bh = c.height
        if (bw == 0 || bh == 0) return null
        val scale = minOf(width.toFloat() / bw, height.toFloat() / bh)
        val dw = bw * scale
        val dh = bh * scale
        val dx = (width - dw) / 2f
        val dy = (height - dh) / 2f
        val fx = ((x - dx) / scale).toInt().coerceIn(0, bw - 1)
        val fy = ((y - dy) / scale).toInt().coerceIn(0, bh - 1)
        return fx to fy
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val c = client ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                dragging = false
                val (fx, fy) = viewToFb(event.x, event.y) ?: return true
                c.sendPointer(fx, fy, 1) // button 1 down
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (dx * dx + dy * dy > 64) dragging = true
                if (dragging) {
                    val (fx, fy) = viewToFb(event.x, event.y) ?: return true
                    c.sendPointer(fx, fy, 1) // move with button held
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val (fx, fy) = viewToFb(event.x, event.y) ?: return true
                if (!dragging) {
                    // Plain tap: down was already sent; just release.
                    c.sendPointer(fx, fy, 0)
                } else {
                    c.sendPointer(fx, fy, 0)
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Second finger = right click.
                val (fx, fy) = viewToFb(event.x, event.y) ?: return true
                c.sendPointer(fx, fy, 4)
                c.sendPointer(fx, fy, 0)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
