package com.example.linuxbox

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

/**
 * Shows the remote desktop and turns touch into mouse input:
 *  - tap = left click, drag = left-button drag
 *  - long press = right click
 *  - two-finger drag = mouse wheel
 */
class VncView(ctx: Context) : View(ctx) {
    @Volatile
    var client: VncClient? = null

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private val slop = 10 * density

    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var longFired = false
    private var twoFinger = false
    private var lastScrollY = 0f
    private var scrollAccum = 0f

    private val longPress = Runnable {
        if (!moved && !twoFinger) {
            longFired = true
            val (x, y) = toRemote(downX, downY)
            client?.pointer(4, x, y)
            client?.pointer(0, x, y)
        }
    }

    fun toRemote(ex: Float, ey: Float): Pair<Int, Int> {
        val c = client
        val w = c?.width ?: 1
        val h = c?.height ?: 1
        val x = ((ex - offX) / scale).toInt().coerceIn(0, maxOf(0, w - 1))
        val y = ((ey - offY) / scale).toInt().coerceIn(0, maxOf(0, h - 1))
        return Pair(x, y)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val c = client ?: return
        synchronized(c.lock) {
            val bmp = c.bitmap ?: return
            val s = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            scale = s
            offX = (width - bmp.width * s) / 2f
            offY = (height - bmp.height * s) / 2f
            canvas.save()
            canvas.translate(offX, offY)
            canvas.scale(s, s)
            canvas.drawBitmap(bmp, 0f, 0f, paint)
            canvas.restore()
        }
    }

    private fun avgY(e: MotionEvent): Float {
        var sum = 0f
        for (i in 0 until e.pointerCount) sum += e.getY(i)
        return sum / e.pointerCount
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val c = client ?: return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                moved = false
                longFired = false
                twoFinger = false
                scrollAccum = 0f
                main.postDelayed(longPress, 550)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                main.removeCallbacks(longPress)
                twoFinger = true
                lastScrollY = avgY(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (twoFinger) {
                    val avg = avgY(e)
                    scrollAccum += avg - lastScrollY
                    lastScrollY = avg
                    val step = 36 * density
                    val (x, y) = toRemote(e.x, e.y)
                    while (scrollAccum > step) {
                        c.pointer(8, x, y); c.pointer(0, x, y)
                        scrollAccum -= step
                    }
                    while (scrollAccum < -step) {
                        c.pointer(16, x, y); c.pointer(0, x, y)
                        scrollAccum += step
                    }
                } else if (!longFired) {
                    if (!moved && hypot(e.x - downX, e.y - downY) > slop) {
                        moved = true
                        main.removeCallbacks(longPress)
                        val (x, y) = toRemote(downX, downY)
                        c.pointer(1, x, y)
                    }
                    if (moved) {
                        val (x, y) = toRemote(e.x, e.y)
                        c.pointer(1, x, y)
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                main.removeCallbacks(longPress)
                if (!twoFinger && !longFired) {
                    if (moved) {
                        val (x, y) = toRemote(e.x, e.y)
                        c.pointer(0, x, y)
                    } else {
                        val (x, y) = toRemote(downX, downY)
                        c.pointer(0, x, y)
                        c.pointer(1, x, y)
                        c.pointer(0, x, y)
                    }
                }
                twoFinger = false
            }
            MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(longPress)
                twoFinger = false
            }
        }
        return true
    }
}
