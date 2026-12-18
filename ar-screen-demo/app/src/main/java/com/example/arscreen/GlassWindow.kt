package com.example.arscreen

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * نافذة زجاجية بأسلوب visionOS:
 *  - لوح زجاجي بزوايا دائرية
 *  - شريط الإمساك (pill) تحت النافذة مع زر إغلاق
 *  - Ornament جانبي اختياري (شريط تبويب/أزرار) خارج حافة النافذة
 * وكل نافذة لها اتجاه ثابت في العالم (anchor) تتحرك فيه بالقرصة.
 */
class GlassWindow(
    context: Context,
    val title: String,
    contentWdp: Int,
    contentHdp: Int,
    val content: View,
    private val ornament: View? = null,
    ornamentWdp: Int = 0,
    ornamentHdp: Int = 0,
    glassAlpha: Int = 0xE6,
    clip: Boolean = true
) : FrameLayout(context) {

    enum class Zone { CONTENT, ORNAMENT, GRAB, CLOSE }

    class Hit(val zone: Zone, val target: View?, val vx: Float, val vy: Float)

    private val d = context.resources.displayMetrics.density
    private val cw = (contentWdp * d).toInt()
    private val ch = (contentHdp * d).toInt()
    private val barH = (46 * d).toInt()
    private val orW = (ornamentWdp * d).toInt()
    private val orH = (ornamentHdp * d).toInt()
    private val orGap = (10 * d).toInt()
    private val orTop = ((ch - orH) / 2).coerceAtLeast(0)

    val contentFrame = FrameLayout(context)

    // ---- الوضع في العالم ----
    var anchor = floatArrayOf(0f, 1f, 0f)
    var anchorUp = floatArrayOf(0f, 0f, 1f)
    var dragTarget: FloatArray? = null
    var userScale = 1f

    init {
        clipChildren = false
        clipToPadding = false

        val r = 28 * d
        contentFrame.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.argb(glassAlpha, 56, 56, 62), Color.argb(glassAlpha, 30, 30, 34))
        ).apply {
            cornerRadius = r
            setStroke((1.2f * d).toInt().coerceAtLeast(1), 0x55FFFFFF)
        }
        contentFrame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }
        contentFrame.clipToOutline = clip
        addView(contentFrame, LayoutParams(cw, ch, Gravity.TOP or Gravity.START))
        contentFrame.addView(
            content,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // شريط الإمساك + الإغلاق + الاسم
        val bar = FrameLayout(context)
        bar.clipChildren = false
        addView(bar, LayoutParams(cw, barH, Gravity.BOTTOM or Gravity.START))

        val pill = View(context)
        pill.background = GradientDrawable().apply {
            cornerRadius = 10 * d
            setColor(0xB3FFFFFF.toInt())
        }
        bar.addView(
            pill,
            LayoutParams((110 * d).toInt(), (7 * d).toInt(), Gravity.CENTER_HORIZONTAL or Gravity.TOP)
                .apply { topMargin = (20 * d).toInt() }
        )

        val close = TextView(context)
        close.text = "✕"
        close.setTextColor(Color.WHITE)
        close.textSize = 12f
        close.gravity = Gravity.CENTER
        close.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x66FFFFFF)
        }
        bar.addView(
            close,
            LayoutParams((30 * d).toInt(), (30 * d).toInt(), Gravity.START or Gravity.CENTER_VERTICAL)
                .apply { leftMargin = (8 * d).toInt() }
        )

        val titleView = TextView(context)
        titleView.text = title
        titleView.setTextColor(0xCCFFFFFF.toInt())
        titleView.textSize = 11f
        titleView.maxLines = 1
        titleView.ellipsize = android.text.TextUtils.TruncateAt.END
        titleView.maxWidth = (80 * d).toInt()
        bar.addView(
            titleView,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            ).apply { rightMargin = (14 * d).toInt() }
        )

        if (ornament != null) {
            addView(
                ornament,
                LayoutParams(orW, orH, Gravity.TOP or Gravity.START).apply {
                    leftMargin = -(orW + orGap)
                    topMargin = orTop
                }
            )
        }
    }

    fun sceneLp() = LayoutParams(cw, ch + barH, Gravity.CENTER)

    // ---------------------------------------------------------------- الاتجاه

    fun setAnchor(v: FloatArray): Boolean = setAnchor(v[0], v[1], v[2])

    /** يضبط اتجاه النافذة في العالم (متجه وحدة) و"أعلاها". */
    fun setAnchor(fx: Float, fy: Float, fz: Float): Boolean {
        if (abs(fz) > 0.97f) return false
        anchor = floatArrayOf(fx, fy, fz)
        val ux = -fz * fx
        val uy = -fz * fy
        val uz = 1f - fz * fz
        val len = sqrt(ux * ux + uy * uy + uz * uz)
        anchorUp = floatArrayOf(ux / len, uy / len, uz / len)
        return true
    }

    // ------------------------------------------------------------ اللمس واليد

    /** يحوّل نقطة من إحداثيات المشهد إلى إحداثيات النافذة (مع الدوران والتكبير). */
    fun mapToLocal(sx: Float, sy: Float, sceneW: Float, sceneH: Float): FloatArray {
        val cx = sceneW / 2f + translationX
        val cy = sceneH / 2f + translationY
        val dx = sx - cx
        val dy = sy - cy
        val th = Math.toRadians(rotation.toDouble())
        val c = cos(th).toFloat()
        val s = sin(th).toFloat()
        var x = dx * c + dy * s
        var y = -dx * s + dy * c
        val cry = cos(Math.toRadians(rotationY.toDouble())).toFloat().coerceAtLeast(0.4f)
        val crx = cos(Math.toRadians(rotationX.toDouble())).toFloat().coerceAtLeast(0.4f)
        x /= (scaleX * cry)
        y /= (scaleY * crx)
        return floatArrayOf(x + cw / 2f, y + (ch + barH) / 2f)
    }

    /** أي جزء من النافذة تحت هذه النقطة؟ (lx, ly) بإحداثيات النافذة. */
    fun hit(lx: Float, ly: Float): Hit? {
        if (lx >= 0 && lx <= cw && ly >= 0 && ly <= ch) {
            return Hit(Zone.CONTENT, contentFrame, lx, ly)
        }
        if (lx >= 0 && lx <= cw && ly > ch && ly <= ch + barH) {
            return if (lx < 52 * d) Hit(Zone.CLOSE, null, 0f, 0f) else Hit(Zone.GRAB, null, 0f, 0f)
        }
        if (ornament != null) {
            val left = -(orW + orGap).toFloat()
            val m = 8 * d
            if (lx >= left - m && lx <= left + orW + m && ly >= orTop - m && ly <= orTop + orH + m) {
                return Hit(Zone.ORNAMENT, ornament, lx - left, ly - orTop)
            }
        }
        return null
    }
}
