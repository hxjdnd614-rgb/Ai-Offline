package com.example.arscreen

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView

/**
 * الصفحة الرئيسية بأسلوب visionOS (Home View):
 *  - شريط تبويب جانبي (Ornament): التطبيقات / البيئات / الإعدادات
 *  - شبكة أيقونات دائرية لتطبيقاتك الحقيقية
 */
class HomeUi(private val ctx: Context, private val cb: Callbacks) {

    interface Callbacks {
        fun openApp(app: AppEntry)
        fun openBrowser()
        fun setEnvironment(i: Int)
        fun enterVr()
        fun adjustFov(factor: Float)
        fun recenter()
        fun requestShizuku()
        fun openShizukuApp()
        fun statusText(): String
        fun handModeLabel(): String
        fun cycleHandMode(): String
    }

    class AppEntry(val label: String, val pkg: String, val icon: Bitmap?)

    private val d = ctx.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    val content = FrameLayout(ctx)
    val ornament = LinearLayout(ctx)

    private val pages = ArrayList<View>()
    private val tabs = ArrayList<TextView>()
    private val statusView = TextView(ctx)
    private lateinit var grid: GridLayout
    private var currentPage = 0

    private fun dp(v: Float) = (v * d).toInt()

    init {
        buildOrnament()
        buildAppsPage()
        buildEnvPage()
        buildSettingsPage()
        pages.forEach {
            content.addView(
                it,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        showPage(0)
        loadApps()
        tick()
    }

    private fun tick() {
        if (currentPage == 2) statusView.text = cb.statusText()
        main.postDelayed({ tick() }, 1000)
    }

    fun showPage(i: Int) {
        currentPage = i
        pages.forEachIndexed { idx, v -> v.visibility = if (idx == i) View.VISIBLE else View.GONE }
        tabs.forEachIndexed { idx, t ->
            t.background = if (idx == i) pillBg(0x40FFFFFF, 20f, 0) else null
        }
        if (i == 2) statusView.text = cb.statusText()
    }

    // ------------------------------------------------------------- مساعدات

    private fun pillBg(color: Int, radiusDp: Float, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = radiusDp * d
            setColor(color)
            if (stroke != 0) setStroke(dp(1f).coerceAtLeast(1), stroke)
        }

    private fun glassButton(text: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 13f
        gravity = Gravity.CENTER
        setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        background = pillBg(0x33FFFFFF, 18f, 0x44FFFFFF)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun circleClip(v: View) {
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        v.clipToOutline = true
    }

    // ------------------------------------------------------------- التبويب الجانبي

    private fun buildOrnament() {
        ornament.orientation = LinearLayout.VERTICAL
        ornament.gravity = Gravity.CENTER
        ornament.setPadding(dp(4f), dp(6f), dp(4f), dp(6f))
        ornament.background = pillBg(0xCC2A2A2E.toInt(), 28f, 0x44FFFFFF)

        val items = listOf("▦\nالتطبيقات", "☀\nالبيئات", "⚙\nالإعدادات")
        items.forEachIndexed { i, label ->
            val t = TextView(ctx)
            t.text = label
            t.setTextColor(Color.WHITE)
            t.textSize = 10f
            t.gravity = Gravity.CENTER
            t.isClickable = true
            t.setOnClickListener { showPage(i) }
            tabs.add(t)
            ornament.addView(t, LinearLayout.LayoutParams(dp(48f), dp(56f)))
        }
    }

    // ------------------------------------------------------------- صفحة التطبيقات

    private fun buildAppsPage() {
        val page = LinearLayout(ctx)
        page.orientation = LinearLayout.VERTICAL

        val clock = TextClock(ctx)
        clock.format12Hour = "h:mm a"
        clock.format24Hour = "HH:mm"
        clock.setTextColor(Color.WHITE)
        clock.textSize = 14f
        clock.gravity = Gravity.CENTER
        clock.setPadding(0, dp(12f), 0, dp(4f))
        page.addView(clock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40f)))

        val scroll = ScrollView(ctx)
        scroll.isVerticalScrollBarEnabled = false
        grid = GridLayout(ctx)
        grid.columnCount = 3
        grid.setPadding(dp(6f), dp(4f), dp(6f), dp(16f))
        scroll.addView(grid)
        page.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        )
        pages.add(page)

        // أول أيقونة: المتصفح
        addTile("المتصفح", null, "🌐") { cb.openBrowser() }
    }

    private fun addTile(label: String, icon: Bitmap?, emoji: String?, onClick: () -> Unit) {
        val cell = LinearLayout(ctx)
        cell.orientation = LinearLayout.VERTICAL
        cell.gravity = Gravity.CENTER_HORIZONTAL
        cell.isClickable = true
        cell.setOnClickListener { onClick() }
        cell.setPadding(0, dp(6f), 0, dp(6f))

        val size = dp(62f)
        val frame = FrameLayout(ctx)
        if (icon != null) {
            // الأيقونة جاهزة كصورة دائرية صغيرة: أخف بكثير من الرسم والقص كل مرة
            val iv = ImageView(ctx)
            iv.setImageBitmap(icon)
            frame.addView(iv, FrameLayout.LayoutParams(size, size))
        } else {
            frame.background = pillBg(0x33FFFFFF, 31f, 0x44FFFFFF)
            val tv = TextView(ctx)
            tv.text = emoji ?: ""
            tv.textSize = 28f
            tv.gravity = Gravity.CENTER
            frame.addView(tv, FrameLayout.LayoutParams(size, size))
        }
        cell.addView(frame, LinearLayout.LayoutParams(size, size))

        val tv = TextView(ctx)
        tv.text = label
        tv.setTextColor(Color.WHITE)
        tv.textSize = 11f
        tv.maxLines = 1
        tv.ellipsize = android.text.TextUtils.TruncateAt.END
        tv.gravity = Gravity.CENTER
        cell.addView(tv, LinearLayout.LayoutParams(dp(86f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5f)
        })

        grid.addView(cell, GridLayout.LayoutParams().apply { width = dp(92f) })
    }

    /** يرسم الأيقونة مرة وحدة على صورة دائرية زجاجية 62dp. */
    private fun iconBitmap(dr: Drawable?): Bitmap {
        val s = dp(62f)
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0x33FFFFFF
        c.drawCircle(s / 2f, s / 2f, s / 2f, p)
        if (dr != null) {
            val inner = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            dr.setBounds(0, 0, s, s)
            dr.draw(Canvas(inner))
            val p2 = Paint(Paint.ANTI_ALIAS_FLAG)
            p2.shader = BitmapShader(inner, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            c.drawCircle(s / 2f, s / 2f, s / 2f, p2)
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = d
        p.color = 0x55FFFFFF
        c.drawCircle(s / 2f, s / 2f, s / 2f - d / 2f, p)
        return bmp
    }

    private fun loadApps() {
        Thread {
            val pm = ctx.packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = try {
                pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != ctx.packageName }
                    .map {
                        AppEntry(
                            it.loadLabel(pm).toString(),
                            it.activityInfo.packageName,
                            iconBitmap(it.loadIcon(pm))
                        )
                    }
                    .distinctBy { it.pkg }
                    .sortedBy { it.label.lowercase() }
            } catch (e: Exception) {
                emptyList()
            }
            main.post {
                apps.forEach { app -> addTile(app.label, app.icon, null) { cb.openApp(app) } }
            }
        }.start()
    }

    // ------------------------------------------------------------- صفحة البيئات

    private fun buildEnvPage() {
        val scroll = ScrollView(ctx)
        scroll.isVerticalScrollBarEnabled = false
        val list = LinearLayout(ctx)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(14f), dp(14f), dp(14f), dp(14f))

        val title = TextView(ctx)
        title.text = "البيئات"
        title.setTextColor(Color.WHITE)
        title.textSize = 16f
        title.setPadding(0, 0, 0, dp(10f))
        list.addView(title)

        val names = listOf("الغرفة الحقيقية (كاميرا)", "ليل", "غروب", "محيط")
        val colors = listOf(
            intArrayOf(0xFF3A3A40.toInt(), 0xFF1C1C20.toInt()),
            intArrayOf(0xFF05060F.toInt(), 0xFF1B1F3B.toInt()),
            intArrayOf(0xFF1E1B3A.toInt(), 0xFFFF7E5F.toInt()),
            intArrayOf(0xFF001E3C.toInt(), 0xFF2A7B9B.toInt())
        )
        names.forEachIndexed { i, n ->
            val card = TextView(ctx)
            card.text = n
            card.setTextColor(Color.WHITE)
            card.textSize = 14f
            card.gravity = Gravity.CENTER_VERTICAL
            card.setPadding(dp(16f), 0, dp(16f), 0)
            card.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors[i]).apply {
                cornerRadius = 18 * d
                setStroke(dp(1f).coerceAtLeast(1), 0x55FFFFFF)
            }
            card.isClickable = true
            card.setOnClickListener { cb.setEnvironment(i) }
            list.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64f)).apply {
                    bottomMargin = dp(10f)
                }
            )
        }
        scroll.addView(list)
        pages.add(scroll)
    }

    // ------------------------------------------------------------- صفحة الإعدادات

    private fun buildSettingsPage() {
        val scroll = ScrollView(ctx)
        scroll.isVerticalScrollBarEnabled = false
        val list = LinearLayout(ctx)
        list.orientation = LinearLayout.VERTICAL
        list.setPadding(dp(14f), dp(14f), dp(14f), dp(14f))

        val title = TextView(ctx)
        title.text = "الإعدادات"
        title.setTextColor(Color.WHITE)
        title.textSize = 16f
        title.setPadding(0, 0, 0, dp(8f))
        list.addView(title)

        statusView.setTextColor(0xCCFFFFFF.toInt())
        statusView.textSize = 11f
        statusView.setPadding(0, 0, 0, dp(10f))
        list.addView(statusView)

        fun add(v: View) {
            list.addView(
                v,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = dp(8f) }
            )
        }

        add(glassButton("وضع النظارة (VR)") { cb.enterVr() })
        val handBtn = glassButton(cb.handModeLabel()) {}
        handBtn.setOnClickListener { handBtn.text = cb.cycleHandMode() }
        add(handBtn)
        add(glassButton("تمركز النوافذ قدامك") { cb.recenter() })

        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(
            glassButton("أبطئ التثبيت") { cb.adjustFov(0.97f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(4f) }
        )
        row.addView(
            glassButton("أسرع التثبيت") { cb.adjustFov(1.03f) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(4f) }
        )
        add(row)

        add(glassButton("فتح Shizuku") { cb.openShizukuApp() })
        add(glassButton("إعطاء إذن Shizuku") { cb.requestShizuku() })

        scroll.addView(list)
        pages.add(scroll)
    }
}
