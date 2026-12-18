package com.example.arscreen

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

/**
 * يعرض شاشة افتراضية فيها تطبيقات جوالك الحقيقية (عن طريق ScrcpyClient)،
 * ويحوّل اللمس (اللي يجي من قرصة اليد) إلى لمس على الشاشة الافتراضية.
 */
class VirtualAppView(context: Context) : FrameLayout(context), TextureView.SurfaceTextureListener {

    private val tv = TextureView(context)
    private val status = TextView(context)
    private var surface: Surface? = null
    private var client: ScrcpyClient? = null
    private var pendingPkg: String? = null

    init {
        setBackgroundColor(Color.BLACK)
        addView(tv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        tv.surfaceTextureListener = this
        status.setTextColor(Color.WHITE)
        status.textSize = 13f
        status.gravity = android.view.Gravity.CENTER
        status.text = "جاري تشغيل الشاشة الافتراضية..."
        addView(status, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    /** يفتح التطبيق على الشاشة الافتراضية (ينتظر لو الاتصال لسا ما جهز). */
    fun launch(pkg: String) {
        val c = client
        if (c != null && c.ready) {
            c.startApp(pkg)
        } else {
            pendingPkg = pkg
        }
    }

    fun back() {
        client?.takeIf { it.ready }?.key(4)
    }

    fun shutdown() {
        client?.stop()
        client = null
        surface?.release()
        surface = null
    }

    private fun begin() {
        val s = surface ?: return
        val c = ScrcpyClient(context)
        client = c
        c.onReady = {
            status.visibility = GONE
            pendingPkg?.let {
                c.startApp(it)
                pendingPkg = null
            }
        }
        c.onError = { msg ->
            status.visibility = VISIBLE
            status.text = "تعذر التشغيل:\n$msg"
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
        c.start(s)
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        st.setDefaultBufferSize(ScrcpyClient.W, ScrcpyClient.H)
        surface = Surface(st)
        begin()
    }

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        client?.stop()
        client = null
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val c = client
        if (c != null && c.ready && width > 0 && height > 0) {
            val action = when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> 0
                MotionEvent.ACTION_UP -> 1
                MotionEvent.ACTION_MOVE -> 2
                MotionEvent.ACTION_CANCEL -> 1
                else -> -1
            }
            if (action >= 0) c.touch(action, ev.x / width, ev.y / height)
        }
        return true
    }
}
