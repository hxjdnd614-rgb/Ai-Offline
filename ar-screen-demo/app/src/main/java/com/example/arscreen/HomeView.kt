package com.example.arscreen

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * واجهة الشاشة الرئيسية (Home View) على طريقة Apple Vision Pro / visionOS:
 * - لوح زجاجي شبه شفاف عايم
 * - شريط تبويبات عمودي على اليسار (التطبيقات / الأشخاص / البيئات)، يتمدد ويظهر الأسماء لما تشوفه أو تلمسه
 * - أيقونات دائرية بلمعة زجاجية، تكبر وتتوهج لما تشوفها (اليد) أو تلمسها
 * - صفحات تتقلب بالسحب، ونقاط الصفحات تحت
 * - البيئات تغطي الكاميرا بمشهد كامل
 */

const val MP = ViewGroup.LayoutParams.MATCH_PARENT
const val WC = ViewGroup.LayoutParams.WRAP_CONTENT

class AppEntry(val label: String, val pkg: String, val icon: Bitmap)

class HandPoint(val x: Float, val y: Float, val pinching: Boolean)

interface Hoverable {
    fun setHover(on: Boolean)
}

/** يرسم أيقونة التطبيق في مربع (الطبقات المتكيفة تتوسع لتملأ الدائرة). */
fun renderIcon(d: Drawable, size: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bmp)
    if (Build.VERSION.SDK_INT >= 26 && d is AdaptiveIconDrawable) {
        val pad = (size * 0.25f).toInt()
        d.background?.let {
            it.setBounds(-pad, -pad, size + pad, size + pad)
            it.draw(c)
        }
        d.foreground?.let {
            it.setBounds(-pad, -pad, size + pad, size + pad)
            it.draw(c)
        }
    } else {
        c.drawColor(0xFF3A3A3C.toInt())
        val inset = (size * 0.16f).toInt()
        d.setBounds(inset, inset, size - inset, size - inset)
        d.draw(c)
    }
    return bmp
}

fun glassBg(d: Float, radius: Float, base: Int): Drawable {
    val b = GradientDrawable().apply {
        cornerRadius = radius
        setColor(base)
        setStroke(max(1, (d * 1.2f).toInt()), 0x38FFFFFF)
    }
    val s = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0x30FFFFFF, 0x08FFFFFF, 0x14FFFFFF)
    ).apply { cornerRadius = radius }
    return LayerDrawable(arrayOf<Drawable>(b, s))
}

// ------------------------------------------------------------------ البيئات

class EnvDef(
    val name: String,
    val sky: IntArray,
    val ground: IntArray,
    val horizon: Float,
    val orb: Int,
    val orbX: Float,
    val orbY: Float,
    val orbR: Float,
    val ridgeBack: Int,
    val ridgeFront: Int,
    val stars: Boolean,
    val none: Boolean
)

val ENVS = listOf(
    EnvDef(
        "الواقع الحقيقي",
        intArrayOf(0xFF2B2B2E.toInt(), 0xFF4A4A50.toInt()), intArrayOf(0xFF4A4A50.toInt(), 0xFF4A4A50.toInt()),
        1f, 0, 0f, 0f, 0f, 0, 0, false, true
    ),
    EnvDef(
        "هاليكالا",
        intArrayOf(0xFF1B2A5C.toInt(), 0xFFB8587A.toInt(), 0xFFF4A261.toInt()),
        intArrayOf(0xFF3A2540.toInt(), 0xFF140E1E.toInt()),
        0.64f, 0xFFFFE3A8.toInt(), 0.72f, 0.58f, 0.06f, 0xFF5A3358.toInt(), 0xFF2A1A33.toInt(), false, false
    ),
    EnvDef(
        "الرمال البيضاء",
        intArrayOf(0xFF4F98DA.toInt(), 0xFFCFE6F5.toInt()),
        intArrayOf(0xFFF2EBDD.toInt(), 0xFFD8CDB5.toInt()),
        0.66f, 0xFFFFFFFF.toInt(), 0.25f, 0.2f, 0.05f, 0xFFE4D9C1.toInt(), 0xFFF7F1E4.toInt(), false, false
    ),
    EnvDef(
        "جبل هود",
        intArrayOf(0xFF0A1F38.toInt(), 0xFF3B5F86.toInt(), 0xFF8FAAC4.toInt()),
        intArrayOf(0xFF2F4A3A.toInt(), 0xFF16261D.toInt()),
        0.68f, 0xFFF6F1D8.toInt(), 0.78f, 0.22f, 0.04f, 0xFF9DB2C8.toInt(), 0xFF3E566B.toInt(), true, false
    ),
    EnvDef(
        "يوسمايت",
        intArrayOf(0xFF2E6F9E.toInt(), 0xFFB6DCEB.toInt()),
        intArrayOf(0xFF3F6B3A.toInt(), 0xFF1F3B1F.toInt()),
        0.66f, 0xFFFFF6D6.toInt(), 0.2f, 0.18f, 0.045f, 0xFF7F8F85.toInt(), 0xFF4A5E4C.toInt(), false, false
    ),
    EnvDef(
        "القمر",
        intArrayOf(0xFF000000.toInt(), 0xFF0A0A14.toInt()),
        intArrayOf(0xFF8E8E93.toInt(), 0xFF38383D.toInt()),
        0.7f, 0xFF7FB2E5.toInt(), 0.7f, 0.3f, 0.07f, 0xFF6B6B70.toInt(), 0xFF55555A.toInt(), true, false
    )
)

class EnvView(ctx: Context) : View(ctx) {
    private val dens = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    var def: EnvDef = ENVS[0]
        set(v) {
            field = v
            invalidate()
        }

    private fun ridge(c: Canvas, w: Float, hy: Float, amp: Float, freq: Float, phase: Float, color: Int) {
        path.reset()
        path.moveTo(0f, hy + 2f)
        val n = 28
        for (i in 0..n) {
            val t = i.toFloat() / n
            val y = hy - amp * (0.55f + 0.3f * sin(t * freq * 6.28f + phase) + 0.15f * sin(t * freq * 17f + phase * 2f))
            path.lineTo(w * t, y)
        }
        path.lineTo(w, hy + 2f)
        path.close()
        paint.shader = null
        paint.color = color
        c.drawPath(path, paint)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val e = def
        val hy = h * e.horizon
        paint.style = Paint.Style.FILL

        paint.shader = LinearGradient(0f, 0f, 0f, hy, e.sky, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, hy + 1f, paint)
        paint.shader = null
        if (e.none) return

        if (e.stars) {
            val rnd = java.util.Random(7)
            for (i in 0 until 46) {
                paint.color = Color.WHITE
                paint.alpha = 90 + rnd.nextInt(150)
                c.drawCircle(rnd.nextFloat() * w, rnd.nextFloat() * hy * 0.85f, (0.6f + rnd.nextFloat() * 1.2f) * dens, paint)
            }
        }
        if (e.orb != 0) {
            val ox = w * e.orbX
            val oy = h * e.orbY
            val r = w * e.orbR
            val rgb = e.orb and 0x00FFFFFF
            paint.shader = RadialGradient(
                ox, oy, r * 3.2f, intArrayOf(rgb or 0x66000000, rgb), null, Shader.TileMode.CLAMP
            )
            c.drawCircle(ox, oy, r * 3.2f, paint)
            paint.shader = null
            paint.color = e.orb
            c.drawCircle(ox, oy, r, paint)
        }
        ridge(c, w, hy, h * 0.12f, 1.3f, 0.6f, e.ridgeBack)
        ridge(c, w, hy, h * 0.06f, 2.1f, 2.4f, e.ridgeFront)
        paint.shader = LinearGradient(0f, hy, 0f, h, e.ground, null, Shader.TileMode.CLAMP)
        c.drawRect(0f, hy, w, h, paint)
        paint.shader = null
    }
}

// ------------------------------------------------------------------ أيقونات

/** أيقونة التطبيق: دائرة، لمعة زجاجية، حافة، وتوهج عند النظر. */
class IconView(ctx: Context, private val bmp: Bitmap) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shaderM = Matrix()
    private val shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)

    var glow = 0f
        set(v) {
            field = v
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f * 0.86f

        paint.shader = null
        paint.style = Paint.Style.FILL
        paint.color = 0x22000000
        c.drawCircle(cx, cy + r * 0.14f, r * 1.08f, paint)
        paint.color = 0x33000000
        c.drawCircle(cx, cy + r * 0.08f, r * 1.02f, paint)

        shaderM.reset()
        val s = 2f * r / bmp.width
        shaderM.postScale(s, s)
        shaderM.postTranslate(cx - r, cy - r)
        shader.setLocalMatrix(shaderM)
        paint.shader = shader
        paint.color = Color.WHITE
        c.drawCircle(cx, cy, r, paint)

        // طبقة الزجاج: لمعة من فوق وظل خفيف من تحت
        paint.shader = LinearGradient(
            cx, cy - r, cx, cy + r,
            intArrayOf(0x44FFFFFF, 0x00FFFFFF, 0x26000000),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, r, paint)
        paint.shader = null

        if (glow > 0f) {
            paint.color = ((glow * 0x30).toInt() shl 24) or 0x00FFFFFF
            c.drawCircle(cx, cy, r, paint)
        }

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d * 1.2f
        paint.color = if (glow > 0f) 0x99FFFFFF.toInt() else 0x55FFFFFF
        c.drawCircle(cx, cy, r - paint.strokeWidth / 2f, paint)
        paint.style = Paint.Style.FILL
    }
}

class AppCell(ctx: Context, val app: AppEntry, iconPx: Int) : LinearLayout(ctx), Hoverable {
    private val d = ctx.resources.displayMetrics.density
    private val icon = IconView(ctx, app.icon)
    private val label = TextView(ctx)
    private var on = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
        layoutDirection = LAYOUT_DIRECTION_LTR
        isClickable = true
        addView(icon, LayoutParams(iconPx, iconPx))
        label.apply {
            text = app.label
            setTextColor(Color.WHITE)
            textSize = 10.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            alpha = 0.9f
            setShadowLayer(4f * d, 0f, 1f * d, 0x99000000.toInt())
        }
        addView(label, LayoutParams(MP, WC).apply { topMargin = (3 * d).toInt() })
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> setHover(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setHover(false)
            }
            false
        }
    }

    override fun setHover(on: Boolean) {
        if (this.on == on) return
        this.on = on
        val s = if (on) 1.17f else 1f
        icon.animate().scaleX(s).scaleY(s).translationY(if (on) -2f * d else 0f).setDuration(160).start()
        icon.glow = if (on) 1f else 0f
        label.animate().alpha(if (on) 1f else 0.9f).setDuration(160).start()
    }
}

class TabIconView(ctx: Context, private val kind: Int) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val s = min(width, height) * 0.26f
        paint.style = Paint.Style.FILL
        paint.color = 0xF2FFFFFF.toInt()
        when (kind) {
            0 -> {
                // شبكة 3×3
                val g = s * 0.62f
                val cell = s * 0.78f
                for (i in -1..1) for (j in -1..1) {
                    c.drawRoundRect(
                        cx + i * s * 0.82f - cell / 2f, cy + j * s * 0.82f - cell / 2f,
                        cx + i * s * 0.82f + cell / 2f, cy + j * s * 0.82f + cell / 2f, g * 0.4f, g * 0.4f, paint
                    )
                }
            }
            1 -> {
                // شخص
                c.drawCircle(cx, cy - s * 0.55f, s * 0.55f, paint)
                val r = RectF(cx - s * 1.05f, cy + s * 0.2f, cx + s * 1.05f, cy + s * 2.0f)
                c.drawArc(r, 180f, 180f, true, paint)
            }
            else -> {
                // جبل وشمس
                path.reset()
                path.moveTo(cx - s * 1.3f, cy + s * 0.95f)
                path.lineTo(cx - s * 0.35f, cy - s * 0.55f)
                path.lineTo(cx + s * 0.25f, cy + s * 0.3f)
                path.lineTo(cx + s * 0.65f, cy - s * 0.2f)
                path.lineTo(cx + s * 1.3f, cy + s * 0.95f)
                path.close()
                c.drawPath(path, paint)
                c.drawCircle(cx + s * 0.75f, cy - s * 0.85f, s * 0.26f, paint)
            }
        }
    }
}

class TabItem(ctx: Context, kind: Int, title: String) : LinearLayout(ctx), Hoverable {
    private val d = ctx.resources.displayMetrics.density
    val label = TextView(ctx)
    private var hovering = false

    var chosen = false
        set(v) {
            field = v
            refreshBg()
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        layoutDirection = LAYOUT_DIRECTION_LTR
        addView(TabIconView(ctx, kind), LayoutParams((44 * d).toInt(), (44 * d).toInt()))
        label.apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            alpha = 0f
            visibility = View.GONE
        }
        addView(label, LayoutParams(WC, WC).apply {
            leftMargin = (2 * d).toInt()
            rightMargin = (12 * d).toInt()
        })
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> setHover(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setHover(false)
            }
            false
        }
    }

    private fun refreshBg() {
        background = when {
            chosen -> GradientDrawable().apply { cornerRadius = 22 * d; setColor(0x40FFFFFF) }
            hovering -> GradientDrawable().apply { cornerRadius = 22 * d; setColor(0x1CFFFFFF) }
            else -> null
        }
    }

    override fun setHover(on: Boolean) {
        hovering = on
        refreshBg()
    }
}

class EnvCard(ctx: Context, index: Int) : FrameLayout(ctx), Hoverable {
    private val d = ctx.resources.displayMetrics.density
    private val ring = GradientDrawable().apply {
        cornerRadius = 18 * d
        setColor(Color.TRANSPARENT)
        setStroke((2.2f * d).toInt(), Color.WHITE)
    }

    init {
        isClickable = true
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 18 * d)
            }
        }
        addView(EnvView(ctx).apply { def = ENVS[index] }, LayoutParams(MP, MP))
        addView(TextView(ctx).apply {
            text = ENVS[index].name
            setTextColor(Color.WHITE)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(0, (14 * d).toInt(), 0, (6 * d).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x00000000, 0xB0000000.toInt())
            )
        }, LayoutParams(MP, WC, Gravity.BOTTOM))
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> setHover(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> setHover(false)
            }
            false
        }
    }

    fun setChosen(on: Boolean) {
        foreground = if (on) ring else null
    }

    override fun setHover(on: Boolean) {
        val s = if (on) 1.06f else 1f
        animate().scaleX(s).scaleY(s).setDuration(150).start()
    }
}

class DotsView(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var count = 0
    private var pos = 0f

    fun set(count: Int, pos: Float) {
        this.count = count
        this.pos = pos
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (count <= 1) return
        val gap = 12f * d
        val x0 = width / 2f - (count - 1) * gap / 2f
        for (i in 0 until count) {
            val near = max(0f, 1f - abs(i - pos))
            paint.color = ((90 + (165 * near).toInt()) shl 24) or 0x00FFFFFF
            c.drawCircle(x0 + i * gap, height / 2f, 3.2f * d, paint)
        }
    }
}

/** صفحات تتقلب بالسحب. pos = رقم الصفحة الحالية (كسري أثناء السحب). */
class PagerHost(ctx: Context) : FrameLayout(ctx) {
    var page = 0
    var count = 0
    var onPos: ((Float, Int) -> Unit)? = null
    private var pos = 0f
    private var downX = 0f
    private var dragging = false
    private var anim: ValueAnimator? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    fun setCount(n: Int) {
        count = n
        page = page.coerceIn(0, max(0, n - 1))
        pos = page.toFloat()
        applyPos()
    }

    fun go(p: Int) {
        val t = p.coerceIn(0, max(0, count - 1))
        page = t
        anim?.cancel()
        anim = ValueAnimator.ofFloat(pos, t.toFloat()).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                pos = it.animatedValue as Float
                applyPos()
            }
            start()
        }
    }

    private fun applyPos() {
        for (i in 0 until childCount) getChildAt(i).translationX = (i - pos) * width
        onPos?.invoke(pos, count)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        applyPos()
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> if (!dragging && abs(e.x - downX) > slop && count > 1) {
                dragging = true
                anim?.cancel()
                return true
            }
        }
        return dragging
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(e.x - downX) > slop && count > 1) {
                    dragging = true
                    anim?.cancel()
                }
                if (dragging && width > 0) {
                    pos = (page - (e.x - downX) / width).coerceIn(-0.25f, max(0, count - 1) + 0.25f)
                    applyPos()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    val delta = pos - page
                    go(if (delta > 0.2f) page + 1 else if (delta < -0.2f) page - 1 else page)
                }
                dragging = false
            }
        }
        return true
    }
}

class CrownButton(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - d
        val p = if (isPressed) 0.9f else 1f

        paint.style = Paint.Style.FILL
        paint.color = if (isPressed) 0xCC3A3A40.toInt() else 0xB31E1E22.toInt()
        c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d * 1.2f
        paint.color = 0x55FFFFFF
        c.drawCircle(cx, cy, r, paint)

        // التاج: حلقة وخطوط التجزيع حولها
        paint.strokeWidth = d * 1.6f
        paint.color = 0xE6FFFFFF.toInt()
        c.drawCircle(cx, cy, r * 0.46f * p, paint)
        paint.strokeWidth = d * 1.1f
        paint.color = 0x99FFFFFF.toInt()
        for (i in 0 until 28) {
            val a = i * (Math.PI * 2 / 28).toFloat()
            c.drawLine(
                cx + cos(a) * r * 0.58f * p, cy + sin(a) * r * 0.58f * p,
                cx + cos(a) * r * 0.72f * p, cy + sin(a) * r * 0.72f * p, paint
            )
        }
        paint.style = Paint.Style.FILL
        paint.color = 0x40FFFFFF
        c.drawCircle(cx, cy, r * 0.22f * p, paint)
    }
}

// ------------------------------------------------------------- الشاشة الرئيسية

class HomeView(
    ctx: Context,
    private val onLaunch: (AppEntry) -> Unit,
    private val onEnv: (Int) -> Unit
) : FrameLayout(ctx) {

    private val d = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val handler = Handler(Looper.getMainLooper())
    private var apps: List<AppEntry> = emptyList()
    private var tab = 0

    private val bar = FrameLayout(ctx)
    private val col = LinearLayout(ctx)
    private val tabItems = ArrayList<TabItem>()
    private val barCollapsed = 56f * d
    private val barExpanded = 158f * d
    private var barP = 0f
    private var barOpen = false
    private var barAnim: ValueAnimator? = null
    private val collapseRunnable = Runnable { setBarOpen(false) }

    private val content = FrameLayout(ctx)
    private val appsPane = FrameLayout(ctx)
    private val pager = PagerHost(ctx)
    private val dotsV = DotsView(ctx)
    private val emptyTv = TextView(ctx)
    private val peoplePane = LinearLayout(ctx)
    private val envPane = LinearLayout(ctx)
    private val panes: List<View> = listOf(appsPane, peoplePane, envPane)
    private val envCards = ArrayList<EnvCard>()
    private var pageCells: List<List<AppCell>> = emptyList()

    private var hoverView: View? = null
    private var hPinch = false
    private var pinchX = 0f
    private var pinchTarget: View? = null
    private var swiped = false

    init {
        layoutDirection = LAYOUT_DIRECTION_LTR
        clipChildren = false
        background = glassBg(d, dp(36f), 0xB31E1E22.toInt())

        // ---- المحتوى
        addView(content, LayoutParams(MP, MP).apply {
            leftMargin = dp(80f).toInt()
            topMargin = dp(16f).toInt()
            rightMargin = dp(14f).toInt()
            bottomMargin = dp(12f).toInt()
        })
        content.clipChildren = false

        appsPane.clipChildren = false
        appsPane.addView(pager, LayoutParams(MP, MP).apply { bottomMargin = dp(22f).toInt() })
        appsPane.addView(dotsV, LayoutParams(MP, dp(18f).toInt(), Gravity.BOTTOM))
        emptyTv.apply {
            text = "جاري تحميل التطبيقات..."
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
        }
        appsPane.addView(emptyTv, LayoutParams(MP, MP))
        pager.onPos = { pos, n -> dotsV.set(n, pos) }
        content.addView(appsPane, LayoutParams(MP, MP))

        // ---- الأشخاص
        peoplePane.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val avatar = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x26FFFFFF) }
            addView(TabIconView(ctx, 1), LayoutParams(MP, MP))
        }
        peoplePane.addView(avatar, LinearLayout.LayoutParams(dp(84f).toInt(), dp(84f).toInt()))
        peoplePane.addView(TextView(ctx).apply {
            text = "الأشخاص"
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(12f).toInt() })
        peoplePane.addView(TextView(ctx).apply {
            text = "ما فيه جهات اتصال هنا بعد"
            setTextColor(0x99FFFFFF.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(WC, WC).apply { topMargin = dp(4f).toInt() })
        content.addView(peoplePane, LayoutParams(MP, MP))

        // ---- البيئات (٣ × ٢)
        envPane.apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        for (r in 0 until 2) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 3) {
                val idx = r * 3 + c
                val card = EnvCard(ctx, idx)
                card.setOnClickListener { chooseEnv(idx) }
                envCards.add(card)
                row.addView(card, LinearLayout.LayoutParams(0, MP, 1f).apply {
                    val m = dp(5f).toInt()
                    setMargins(m, m, m, m)
                })
            }
            envPane.addView(row, LinearLayout.LayoutParams(MP, 0, 1f))
        }
        envCards[0].setChosen(true)
        content.addView(envPane, LayoutParams(MP, MP))

        // ---- شريط التبويبات
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt(), dp(6f).toInt())
        val titles = listOf("التطبيقات", "الأشخاص", "البيئات")
        for (i in 0 until 3) {
            val item = TabItem(ctx, i, titles[i])
            item.chosen = i == 0
            item.setOnClickListener {
                select(i)
                setBarOpen(true)
                handler.removeCallbacks(collapseRunnable)
                handler.postDelayed(collapseRunnable, 1800)
            }
            tabItems.add(item)
            col.addView(item, LinearLayout.LayoutParams(MP, dp(44f).toInt()).apply {
                if (i > 0) topMargin = dp(4f).toInt()
            })
        }
        bar.background = glassBg(d, dp(30f), 0x99121216.toInt())
        bar.addView(col, LayoutParams(MP, WC))
        addView(bar, LayoutParams(barCollapsed.toInt(), WC, Gravity.LEFT or Gravity.CENTER_VERTICAL).apply {
            leftMargin = dp(12f).toInt()
        })
    }

    // ------------------------------------------------------------ بناء الصفحات

    fun setApps(list: List<AppEntry>) {
        apps = list
        rebuild()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && w != ow) rebuild()
    }

    private fun rebuild() {
        if (width == 0) return
        val cellW = (width - dp(94f)) / 4f
        val iconPx = min(dp(54f), cellW * 0.8f).toInt()
        pager.removeAllViews()
        val chunks = apps.chunked(12)
        val all = ArrayList<List<AppCell>>()
        for (chunk in chunks) {
            val page = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                layoutDirection = LAYOUT_DIRECTION_LTR
            }
            val cells = ArrayList<AppCell>()
            for (r in 0 until 3) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    clipChildren = false
                    layoutDirection = LAYOUT_DIRECTION_LTR
                }
                for (c in 0 until 4) {
                    val idx = r * 4 + c
                    val v: View = if (idx < chunk.size) {
                        val cell = AppCell(context, chunk[idx], iconPx)
                        cell.setOnClickListener { onLaunch(cell.app) }
                        cells.add(cell)
                        cell
                    } else Space(context)
                    row.addView(v, LinearLayout.LayoutParams(0, MP, 1f))
                }
                page.addView(row, LinearLayout.LayoutParams(MP, 0, 1f))
            }
            pager.addView(page, LayoutParams(MP, MP))
            all.add(cells)
        }
        pageCells = all
        pager.setCount(chunks.size)
        emptyTv.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
        if (apps.isEmpty() && width > 0) emptyTv.text = "ما لقينا تطبيقات"
    }

    // ------------------------------------------------------------------ التنقل

    private fun select(i: Int) {
        if (i == tab) return
        tab = i
        tabItems.forEachIndexed { k, t -> t.chosen = k == i }
        panes.forEachIndexed { k, p ->
            p.animate().cancel()
            if (k == i) {
                p.visibility = View.VISIBLE
                p.alpha = 0f
                p.animate().alpha(1f).setDuration(220).start()
            } else {
                p.visibility = View.GONE
            }
        }
        if (i != 0) hoverView = null
    }

    private fun chooseEnv(i: Int) {
        envCards.forEachIndexed { k, c -> c.setChosen(k == i) }
        onEnv(i)
    }

    private fun setBarOpen(open: Boolean) {
        if (barOpen == open) return
        barOpen = open
        barAnim?.cancel()
        barAnim = ValueAnimator.ofFloat(barP, if (open) 1f else 0f).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                barP = it.animatedValue as Float
                val lp = bar.layoutParams
                lp.width = (barCollapsed + (barExpanded - barCollapsed) * barP).toInt()
                bar.layoutParams = lp
                for (t in tabItems) {
                    t.label.alpha = barP
                    t.label.visibility = if (barP > 0.02f) View.VISIBLE else View.GONE
                }
            }
            start()
        }
    }

    /** يُستدعى عند فتح الشاشة الرئيسية: يرجع للتبويب الأول والصفحة الأولى. */
    fun onOpened() {
        select(0)
        pager.go(0)
        setHover(null)
        hPinch = false
    }

    fun clearHover() {
        setHover(null)
        hPinch = false
    }

    // ------------------------------------------------------------- اليد (نظر + قرصة)

    private fun rectOf(v: View): RectF {
        var x = 0f
        var y = 0f
        var cur: View = v
        while (cur !== this) {
            x += cur.left + cur.translationX
            y += cur.top + cur.translationY
            cur = cur.parent as? View ?: break
        }
        val pad = dp(3f)
        return RectF(x - pad, y - pad, x + v.width + pad, y + v.height + pad)
    }

    private fun hit(x: Float, y: Float): View? {
        for (t in tabItems) if (rectOf(t).contains(x, y)) return t
        val list: List<View> = when (tab) {
            0 -> pageCells.getOrNull(pager.page) ?: emptyList()
            2 -> envCards
            else -> emptyList()
        }
        for (v in list) if (rectOf(v).contains(x, y)) return v
        return null
    }

    private fun setHover(v: View?) {
        if (v === hoverView) return
        (hoverView as? Hoverable)?.setHover(false)
        hoverView = v
        (v as? Hoverable)?.setHover(true)
        if (v is TabItem) {
            handler.removeCallbacks(collapseRunnable)
            setBarOpen(true)
        } else if (barOpen) {
            handler.removeCallbacks(collapseRunnable)
            handler.postDelayed(collapseRunnable, 700)
        }
    }

    /** نقاط اليد بإحداثيات هذا العنصر. النظر = تمرير اليد فوق العنصر، والنقر = قرصة، والتقليب = قرصة وسحب أفقي. */
    fun onHands(points: List<HandPoint>) {
        val p = points.firstOrNull { it.pinching } ?: points.firstOrNull()
        if (p == null) {
            setHover(null)
            hPinch = false
            return
        }
        val inside = p.x in 0f..width.toFloat() && p.y in 0f..height.toFloat()
        val target = if (inside) hit(p.x, p.y) else null
        setHover(target)

        if (p.pinching && !hPinch) {
            hPinch = true
            pinchX = p.x
            pinchTarget = target
            swiped = false
        } else if (p.pinching && hPinch) {
            if (tab == 0 && abs(p.x - pinchX) > dp(48f)) {
                pager.go(pager.page + if (p.x < pinchX) 1 else -1)
                pinchX = p.x
                swiped = true
            }
        } else if (!p.pinching && hPinch) {
            hPinch = false
            val t = pinchTarget
            if (!swiped && t != null && t === target) t.performClick()
        }
    }
}
