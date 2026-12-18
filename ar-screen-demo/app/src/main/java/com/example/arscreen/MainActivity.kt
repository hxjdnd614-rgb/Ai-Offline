package com.example.arscreen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Choreographer
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * نسخة 5: نظام بأسلوب Apple Vision Pro فوق الكاميرا.
 *  - صفحة رئيسية (Home View) بتطبيقات جوالك الحقيقية، ونوافذ زجاجية مثبتة في الغرفة
 *  - تتحكم بيدك: قرصة = نقر، قرصة + سحب = تمرير، امسك الشريط تحت النافذة لتحريكها، قرصة باليدين = تكبير
 *  - تطبيقاتك الحقيقية تشتغل على شاشة افتراضية (scrcpy + Shizuku) وتظهر داخل نافذة
 *  - وضع النظارة (VR box) + بيئات افتراضية بدل الكاميرا
 *  - أزرار الصوت = Digital Crown: رفع = الصفحة الرئيسية، خفض = تمركز، ضغطة طويلة على الخفض = خروج من النظارة
 */
class MainActivity : AppCompatActivity(), SensorEventListener, HomeUi.Callbacks {

    companion object {
        // مجال الرؤية الرأسي الافتراضي (درجات) لو ما قدرنا نقرأه من الكاميرا.
        private const val VFOV_DEG = 66f

        // تأخر صورة الكاميرا عن الحساس (ملي ثانية). لو النافذة "تسبق" الغرفة زوّدها، ولو "تتأخر" قلّلها.
        private const val CAMERA_LATENCY_MS = 60L

        // قوة ميلان النافذة (تأثير ثلاثي الأبعاد). 0 = بدون ميلان.
        private const val TILT = 0f

        private const val WEB_HOME = "https://www.google.com"
        private const val MODEL = "hand_landmarker.task"

        // حساسية القرصة: النسبة بين مسافة (الإبهام-السبابة) وحجم الكف
        private const val PINCH_ON = 0.38f
        private const val PINCH_OFF = 0.55f

        // مستويات التقريب في وضع النظارة (1 = الصورة كاملة داخل العين)
        private val VR_ZOOMS = floatArrayOf(1f, 1.4f, 1.9f)

        // الفاصل بين إطارين يتحللون لليد (ملي ثانية): إيقاف / اقتصادي / عادي
        private val HAND_INTERVALS = longArrayOf(0L, 130L, 65L)
        private val HAND_NAMES = arrayOf("تتبع اليد: إيقاف", "تتبع اليد: اقتصادي", "تتبع اليد: عادي")
    }

    private class Hand(val sx: Float, val sy: Float, val pinching: Boolean)
    private class Sample(val t: Long, val m: FloatArray)

    private enum class G { NONE, MOVE, CONTENT, CLOSE, SCALE, WAIT }

    private lateinit var rootView: FrameLayout
    private lateinit var eyeA: FrameLayout
    private lateinit var eyeB: ImageView
    private lateinit var scene: FrameLayout
    private lateinit var controls: View
    private lateinit var envCover: View
    private lateinit var previewView: PreviewView
    private lateinit var hint: TextView
    private lateinit var sensorManager: SensorManager

    // ---- النوافذ ----
    private val windows = ArrayList<GlassWindow>() // من الأسفل للأعلى
    private lateinit var homeUi: HomeUi
    private lateinit var home: GlassWindow
    private var appWin: GlassWindow? = null
    private var appView: VirtualAppView? = null

    // ---- الاتجاه ----
    // مصفوفة الدوران المستعملة (بعد تعويض التأخر): من إحداثيات الجهاز إلى العالم
    private val rot = FloatArray(9)
    private val history = ArrayDeque<Sample>()
    private var latestTs = 0L
    private var running = false
    private var needRecenter = true
    private var flipX = 1f
    private var flipY = 1f

    // البعد البؤري ÷ الضلع الطويل للحساس. الافتراضي من VFOV_DEG، ويُستبدل بقيمة الكاميرا الحقيقية.
    private var focalRatio = (0.5 / tan(Math.toRadians(VFOV_DEG / 2.0))).toFloat()
    private var fovCal = 1f

    // ---- اليد ----
    @Volatile
    private var landmarker: HandLandmarker? = null

    @Volatile
    private var usingGpu = false
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }
    }
    private var handMode = 1

    @Volatile
    private var lastAnalyzeMs = 0L
    private var lastTs = 0L
    private val pinchState = BooleanArray(2)
    private val smX = FloatArray(2)
    private val smY = FloatArray(2)
    private val smValid = BooleanArray(2)
    private lateinit var dots: List<View>
    private var lastPinchMs = 0L

    // ---- حالة الإيماءة ----
    private var g = G.NONE
    private var gWin: GlassWindow? = null
    private var gTarget: View? = null
    private var gOffX = 0f
    private var gOffY = 0f
    private var gStartLX = 0f
    private var gStartLY = 0f
    private var gLastLX = 0f
    private var gLastLY = 0f
    private var gMoved = false
    private var gDownTime = 0L
    private var gGrabDx = 0f
    private var gGrabDy = 0f
    private var scaleWin: GlassWindow? = null
    private var startDist = 1f
    private var startScale = 1f

    // ---- وضع النظارة ----
    private var vrMode = false
    private var vrDir = 1 // +1: تدوير المشهد 90° مع عقارب الساعة، -1: عكسها
    private var vrZoomIdx = 0

    @Volatile
    private var analysisExtraRot = 0 // نفس تدوير المشهد، حتى تبقى اليد معتدلة للكاشف

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mirrorRunning = false
    private var mirrorIdx = 0
    private val mirrorBitmaps = arrayOfNulls<Bitmap>(2)
    private val mirrorRunnable = Runnable { mirrorTick() }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            stepFrame()
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "لازم إذن الكاميرا", Toast.LENGTH_LONG).show()
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        rootView = findViewById(R.id.root)
        eyeA = findViewById(R.id.eyeA)
        eyeB = findViewById(R.id.eyeB)
        scene = findViewById(R.id.scene)
        controls = findViewById(R.id.controls)
        envCover = findViewById(R.id.envCover)
        previewView = findViewById(R.id.previewView)
        hint = findViewById(R.id.hint)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        fovCal = getSharedPreferences("ar", Context.MODE_PRIVATE).getFloat("fovCal", 1f)
        handMode = getSharedPreferences("ar", Context.MODE_PRIVATE).getInt("handMode", 1).coerceIn(0, 2)

        // SurfaceView: أخف بكثير على الجوالات الضعيفة
        previewView.implementationMode = PreviewView.ImplementationMode.PERFORMANCE

        val dm = resources.displayMetrics

        // نقاط تظهر مكان أصابع القرصة
        val dotSize = (28 * dm.density).toInt()
        dots = List(2) {
            View(this).apply {
                layoutParams = FrameLayout.LayoutParams(dotSize, dotSize)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
                visibility = View.GONE
            }.also { scene.addView(it) }
        }

        // الصفحة الرئيسية
        homeUi = HomeUi(this, this)
        home = GlassWindow(this, "الرئيسية", 300, 380, homeUi.content, homeUi.ornament, 56, 180, 0xB0)
        home.userScale = 0.85f
        addWindow(home)

        findViewById<Button>(R.id.btnHome).setOnClickListener { toggleHome() }
        findViewById<Button>(R.id.btnRecenter).setOnClickListener { needRecenter = true }
        findViewById<Button>(R.id.btnVr).setOnClickListener { setVr(true) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (vrMode) {
                    setVr(false)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        analysisExecutor.execute { setupHandLandmarker() }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------------ النوافذ

    private fun addWindow(w: GlassWindow) {
        w.cameraDistance = 6000f * resources.displayMetrics.density
        scene.addView(w, w.sceneLp())
        windows.add(w)
        fixZ()
    }

    /** يخلي الأزرار والنقاط فوق النوافذ. */
    private fun fixZ() {
        hint.bringToFront()
        controls.bringToFront()
        dots.forEach { it.bringToFront() }
    }

    private fun raise(w: GlassWindow) {
        if (windows.lastOrNull() !== w) {
            windows.remove(w)
            windows.add(w)
            w.bringToFront()
            fixZ()
        }
    }

    private fun forwardWorld(): FloatArray? {
        val fx = -rot[2]
        val fy = -rot[5]
        val fz = -rot[8]
        return if (abs(fz) > 0.95f) null else floatArrayOf(fx, fy, fz)
    }

    private fun yawRotate(v: FloatArray, a: Float): FloatArray {
        val c = cos(a)
        val s = sin(a)
        return floatArrayOf(v[0] * c - v[1] * s, v[0] * s + v[1] * c, v[2])
    }

    private fun placeFront(w: GlassWindow) {
        w.setAnchor(forwardWorld() ?: floatArrayOf(0f, 1f, 0f))
        w.dragTarget = null
    }

    /** يوزّع النوافذ الظاهرة أمامك جنب بعض. */
    private fun recenterAll(): Boolean {
        val f = forwardWorld() ?: return false
        val vis = windows.filter { it.visibility == View.VISIBLE }
        vis.forEachIndexed { i, w ->
            val off = (i - (vis.size - 1) / 2f) * 0.5f
            w.setAnchor(yawRotate(f, off))
            w.dragTarget = null
        }
        return true
    }

    private fun toggleHome() {
        if (home.visibility == View.VISIBLE) {
            home.visibility = View.GONE
        } else {
            home.visibility = View.VISIBLE
            placeFront(home)
            raise(home)
        }
    }

    private fun closeWindow(w: GlassWindow) {
        when {
            w === home -> {
                home.visibility = View.GONE
                return
            }
            w === appWin -> {
                appView?.shutdown()
                appWin = null
                appView = null
            }
            w.content is WebView -> (w.content as WebView).destroy()
        }
        scene.removeView(w)
        windows.remove(w)
    }

    private fun item(label: String, action: () -> Unit): Pair<String, () -> Unit> = Pair(label, action)

    private fun makeOrnament(items: List<Pair<String, () -> Unit>>): LinearLayout {
        val d = resources.displayMetrics.density
        val o = LinearLayout(this)
        o.orientation = LinearLayout.VERTICAL
        o.gravity = Gravity.CENTER
        o.setPadding((4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt())
        o.background = GradientDrawable().apply {
            cornerRadius = 24 * d
            setColor(0xCC2A2A2E.toInt())
            setStroke(d.toInt().coerceAtLeast(1), 0x44FFFFFF)
        }
        items.forEach { (label, action) ->
            val t = TextView(this)
            t.text = label
            t.setTextColor(Color.WHITE)
            t.textSize = 22f
            t.gravity = Gravity.CENTER
            t.isClickable = true
            t.setOnClickListener { action() }
            o.addView(t, LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()))
        }
        return o
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebWindow(): GlassWindow {
        val wv = WebView(this)
        wv.setBackgroundColor(Color.WHITE)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        wv.webViewClient = WebViewClient()
        wv.loadUrl(WEB_HOME)
        val orn = makeOrnament(listOf(item("‹") { if (wv.canGoBack()) wv.goBack() }, item("⌂") { toggleHome() }))
        val w = GlassWindow(this, "المتصفح", 300, 420, wv, orn, 48, 104)
        w.userScale = 0.85f
        return w
    }

    // ------------------------------------------------------ HomeUi.Callbacks

    override fun openBrowser() {
        val w = createWebWindow()
        w.setAnchor(home.anchor)
        addWindow(w)
        home.visibility = View.GONE
    }

    override fun openApp(app: HomeUi.AppEntry) {
        if (!ShizukuShell.granted()) {
            Toast.makeText(
                this,
                "لتشغيل تطبيقاتك الحقيقية لازم Shizuku شغال وفيه إذن (من الإعدادات)",
                Toast.LENGTH_LONG
            ).show()
            homeUi.showPage(2)
            return
        }
        val at = home.anchor.copyOf()
        var w = appWin
        if (w == null) {
            val v = VirtualAppView(this)
            val orn = makeOrnament(listOf(item("‹") { appView?.back() }, item("⌂") { toggleHome() }))
            w = GlassWindow(this, "جوالي", 270, 480, v, orn, 48, 104, 0xFF, false)
            w.userScale = 0.8f
            w.setAnchor(at)
            addWindow(w)
            appWin = w
            appView = v
        } else {
            w.visibility = View.VISIBLE
            w.setAnchor(at)
            raise(w)
        }
        appView?.launch(app.pkg)
        home.visibility = View.GONE
    }

    override fun setEnvironment(i: Int) {
        val colors = when (i) {
            1 -> intArrayOf(0xFF05060F.toInt(), 0xFF1B1F3B.toInt())
            2 -> intArrayOf(0xFF1E1B3A.toInt(), 0xFFFF7E5F.toInt())
            3 -> intArrayOf(0xFF001E3C.toInt(), 0xFF2A7B9B.toInt())
            else -> null
        }
        if (colors == null) {
            envCover.visibility = View.GONE
        } else {
            envCover.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
            envCover.visibility = View.VISIBLE
        }
    }

    override fun enterVr() {
        setVr(true)
    }

    override fun adjustFov(factor: Float) {
        fovCal = (fovCal * factor).coerceIn(0.6f, 1.6f)
        getSharedPreferences("ar", Context.MODE_PRIVATE).edit().putFloat("fovCal", fovCal).apply()
        Toast.makeText(this, "معايرة الحركة: ${(fovCal * 100).toInt()}%", Toast.LENGTH_SHORT).show()
    }

    override fun recenter() {
        needRecenter = true
    }

    override fun requestShizuku() {
        if (!ShizukuShell.available()) {
            Toast.makeText(this, "Shizuku مو شغال. افتحه وشغّله أول", Toast.LENGTH_LONG).show()
        } else {
            ShizukuShell.requestPermission()
        }
    }

    override fun openShizukuApp() {
        val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (i != null) startActivity(i)
        else Toast.makeText(this, "Shizuku مو منصّب. نزّله من GitHub أو Play", Toast.LENGTH_LONG).show()
    }

    override fun handModeLabel(): String = HAND_NAMES[handMode]

    override fun cycleHandMode(): String {
        handMode = (handMode + 1) % 3
        getSharedPreferences("ar", Context.MODE_PRIVATE).edit().putInt("handMode", handMode).apply()
        if (handMode == 0) handleHands(emptyList())
        return HAND_NAMES[handMode]
    }

    override fun statusText(): String {
        val shizuku = when {
            ShizukuShell.granted() -> "✓ شغال وفيه إذن"
            ShizukuShell.available() -> "⚠ شغال لكن بدون إذن (اضغط إعطاء إذن)"
            else -> "✗ مو شغال (افتح Shizuku وشغّله)"
        }
        val server = try {
            assets.open("scrcpy-server.jar").close()
            "✓ موجود"
        } catch (e: Exception) {
            "✗ ناقص (أعد البناء من GitHub)"
        }
        val hand = if (landmarker != null) (if (usingGpu) "✓ (GPU)" else "✓ (CPU)") else "✗ النموذج ناقص"
        return "تشغيل التطبيقات الحقيقية:\nShizuku: $shizuku\nسيرفر الشاشة: $server\nتتبع اليد: $hand\nالمعايرة: ${(fovCal * 100).toInt()}%"
    }

    // ------------------------------------------------------------ وضع النظارة

    private fun setVr(on: Boolean) {
        vrMode = on
        applyVr()
        if (on) {
            Toast.makeText(
                this,
                "ركّب الجوال في النظارة. رفع الصوت = الرئيسية، ضغطة طويلة على خفض الصوت = خروج",
                Toast.LENGTH_LONG
            ).show()
            // بعد ما تركّب الجوال، نعيد تمركز النوافذ قدامك
            mainHandler.postDelayed({ needRecenter = true }, 3000)
        }
    }

    private fun cycleVrZoom() {
        vrZoomIdx = (vrZoomIdx + 1) % VR_ZOOMS.size
        if (vrMode) applyVr()
    }

    private fun applyVr() {
        val w = rootView.width
        val h = rootView.height
        if (w == 0 || h == 0) return

        if (vrMode) {
            // العين الأولى: النصف العلوي من الشاشة. المشهد يبقى بحجمه الكامل (w x h)
            // لكن يُدوَّر 90° ويُصغَّر حتى يدخل في العين.
            eyeA.layoutParams = FrameLayout.LayoutParams(w, h / 2, Gravity.TOP)
            scene.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)

            val kFit = min(w.toFloat() / h, (h / 2f) / w)
            val k = kFit * VR_ZOOMS[vrZoomIdx]
            scene.rotation = 90f * vrDir
            scene.scaleX = k
            scene.scaleY = k

            // العين الثانية: النصف السفلي، تعرض نسخة من الأولى
            eyeB.layoutParams = FrameLayout.LayoutParams(w, h / 2, Gravity.BOTTOM)
            eyeB.visibility = View.VISIBLE

            controls.visibility = View.GONE
            hint.visibility = View.GONE
            analysisExtraRot = 90 * vrDir
            startMirror()
        } else {
            stopMirror()
            eyeA.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scene.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            scene.rotation = 0f
            scene.scaleX = 1f
            scene.scaleY = 1f
            eyeB.visibility = View.GONE
            controls.visibility = View.VISIBLE
            hint.visibility = View.VISIBLE
            analysisExtraRot = 0
        }
    }

    private fun startMirror() {
        if (mirrorRunning) return
        mirrorRunning = true
        mirrorTick()
    }

    private fun stopMirror() {
        mirrorRunning = false
        mainHandler.removeCallbacks(mirrorRunnable)
        eyeB.setImageDrawable(null)
    }

    /** ينسخ صورة العين الأولى من النافذة ويعرضها في العين الثانية. */
    private fun mirrorTick() {
        if (!mirrorRunning) return
        val w = eyeA.width
        val h = eyeA.height
        if (w <= 0 || h <= 0) {
            mainHandler.postDelayed(mirrorRunnable, 50)
            return
        }

        val idx = mirrorIdx
        mirrorIdx = 1 - mirrorIdx
        var bmp = mirrorBitmaps[idx]
        if (bmp == null || bmp.width != w || bmp.height != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            mirrorBitmaps[idx] = bmp
        }
        val target: Bitmap = bmp

        val loc = IntArray(2)
        eyeA.getLocationInWindow(loc)
        val src = Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)

        try {
            PixelCopy.request(window, src, target, { result ->
                if (mirrorRunning && result == PixelCopy.SUCCESS) {
                    eyeB.setImageBitmap(target)
                }
                mainHandler.postDelayed(mirrorRunnable, 33)
            }, mainHandler)
        } catch (e: IllegalArgumentException) {
            mainHandler.postDelayed(mirrorRunnable, 100)
        }
    }

    // أزرار الصوت = Digital Crown
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if ((event?.repeatCount ?: 0) == 0) toggleHome()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                event?.startTracking()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (vrMode) setVr(false) else cycleVrZoom()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val canceled = (event?.flags ?: 0) and KeyEvent.FLAG_CANCELED_LONG_PRESS != 0
            if (!canceled) needRecenter = true
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // ------------------------------------------------------------------ اليد

    private fun buildLandmarker(delegate: Delegate): HandLandmarker {
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder()
                    .setModelAssetPath(MODEL)
                    .setDelegate(delegate)
                    .build()
            )
            .setNumHands(2)
            .setMinHandDetectionConfidence(0.45f)
            .setMinHandPresenceConfidence(0.45f)
            .setMinTrackingConfidence(0.45f)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setResultListener { result, image ->
                onHandResult(result, image.width, image.height)
            }
            .setErrorListener { onHandError() }
            .build()
        return HandLandmarker.createFromOptions(this, options)
    }

    /** يشتغل على خيط التحليل. نجرب المعالج الرسومي (أسرع) وإذا فشل نرجع للمعالج العادي. */
    private fun setupHandLandmarker() {
        try {
            // المعالج العادي أول: أثبت على الجوالات الضعيفة
            landmarker = buildLandmarker(Delegate.CPU)
            usingGpu = false
        } catch (e: Exception) {
            try {
                landmarker = buildLandmarker(Delegate.GPU)
                usingGpu = true
            } catch (e2: Exception) {
                landmarker = null
                runOnUiThread {
                    hint.text = "ملف النموذج hand_landmarker.task ناقص، تتبع اليد متوقف"
                }
            }
        }
    }

    private fun onHandError() {
        if (!usingGpu) return
        usingGpu = false
        analysisExecutor.execute {
            try {
                val old = landmarker
                landmarker = buildLandmarker(Delegate.CPU)
                old?.close()
            } catch (e: Exception) {
                // نكمل بدون تحديث
            }
        }
    }

    private fun analyze(proxy: ImageProxy) {
        val lm = landmarker
        val nowMs = SystemClock.uptimeMillis()
        if (lm == null || handMode == 0 || nowMs - lastAnalyzeMs < HAND_INTERVALS[handMode]) {
            proxy.close()
            return
        }
        lastAnalyzeMs = nowMs
        try {
            val bmp = proxy.toBitmap()
            val deg = ((proxy.imageInfo.rotationDegrees + analysisExtraRot) % 360 + 360) % 360
            val m = Matrix().apply { postRotate(deg.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            val ts = max(SystemClock.uptimeMillis(), lastTs + 1)
            lastTs = ts
            lm.detectAsync(BitmapImageBuilder(rotated).build(), ts)
        } catch (e: Exception) {
            // نتجاهل الإطار
        } finally {
            proxy.close()
        }
    }

    /** يحوّل إحداثيات (0..1) من الصورة المدوّرة إلى الصورة العمودية الأصلية. */
    private fun toPortrait(nx: Float, ny: Float, extra: Int): Pair<Float, Float> = when (extra) {
        90 -> Pair(ny, 1f - nx)
        -90 -> Pair(1f - ny, nx)
        else -> Pair(nx, ny)
    }

    /** يُستدعى من خيط MediaPipe. نحوّل الإحداثيات لإحداثيات المشهد ثم ننتقل للخيط الرئيسي. */
    private fun onHandResult(result: HandLandmarkerResult, iw: Int, ih: Int) {
        val pw = previewView.width.toFloat()
        val ph = previewView.height.toFloat()
        if (pw == 0f || ph == 0f) return

        // أبعاد الصورة العمودية الأصلية (قبل تدوير وضع النظارة)
        val extra = analysisExtraRot
        val iwp = if (extra != 0) ih else iw
        val ihp = if (extra != 0) iw else ih

        // PreviewView (FILL_CENTER) يكبّر الصورة ويقص الزوائد
        val scale = max(pw / iwp, ph / ihp)
        val offX = (pw - iwp * scale) / 2f
        val offY = (ph - ihp * scale) / 2f

        val hands = ArrayList<Hand>()
        for ((i, lms) in result.landmarks().withIndex()) {
            if (i > 1) break
            val thumb = lms[4]
            val index = lms[8]
            val wrist = lms[0]
            val midBase = lms[9]

            val pinchDist = hypot((thumb.x() - index.x()) * iw, (thumb.y() - index.y()) * ih)
            val handSize = hypot((wrist.x() - midBase.x()) * iw, (wrist.y() - midBase.y()) * ih)
            val ratio = if (handSize > 1f) pinchDist / handSize else 1f
            val pinching = ratio < (if (pinchState[i]) PINCH_OFF else PINCH_ON)
            pinchState[i] = pinching

            val mid = toPortrait(
                (thumb.x() + index.x()) / 2f,
                (thumb.y() + index.y()) / 2f,
                extra
            )
            val rawX = offX + mid.first * iwp * scale
            val rawY = offY + mid.second * ihp * scale
            if (smValid[i]) {
                // تنعيم ذكي: الحركة البطيئة تُنعَّم (ما ترتجف)، والسريعة تُتبع فوراً
                val dx = rawX - smX[i]
                val dy = rawY - smY[i]
                val a = (0.35f + hypot(dx, dy) / 120f).coerceAtMost(1f)
                smX[i] += dx * a
                smY[i] += dy * a
            } else {
                smX[i] = rawX
                smY[i] = rawY
                smValid[i] = true
            }
            hands.add(Hand(smX[i], smY[i], pinching))
        }
        for (i in hands.size until 2) {
            smValid[i] = false
            pinchState[i] = false
        }

        runOnUiThread { handleHands(hands) }
    }

    // ------------------------------------------------------------ إيماءات اليد

    private fun hitTest(sx: Float, sy: Float): Pair<GlassWindow, GlassWindow.Hit>? {
        val sw = scene.width.toFloat()
        val sh = scene.height.toFloat()
        for (i in windows.indices.reversed()) {
            val w = windows[i]
            if (w.visibility != View.VISIBLE || w.alpha < 0.5f) continue
            val l = w.mapToLocal(sx, sy, sw, sh)
            val h = w.hit(l[0], l[1]) ?: continue
            return Pair(w, h)
        }
        return null
    }

    private fun sendTouch(action: Int, lx: Float, ly: Float) {
        val t = gTarget ?: return
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) gDownTime = now
        val ev = MotionEvent.obtain(gDownTime, now, action, lx - gOffX, ly - gOffY, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        t.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun updateDots(hands: List<Hand>) {
        for (i in 0 until 2) {
            val dot = dots[i]
            if (i < hands.size) {
                val h = hands[i]
                dot.visibility = View.VISIBLE
                dot.x = h.sx - dot.width / 2f
                dot.y = h.sy - dot.height / 2f
                (dot.background as GradientDrawable)
                    .setColor(if (h.pinching) 0xFF00E676.toInt() else 0x99FFFFFF.toInt())
            } else {
                dot.visibility = View.GONE
            }
        }
    }

    private fun handleHands(hands: List<Hand>) {
        updateDots(hands)

        val now = SystemClock.uptimeMillis()
        val pinching = hands.filter { it.pinching }
        if (pinching.isNotEmpty()) lastPinchMs = now

        when {
            pinching.size >= 2 -> {
                val dist = hypot(pinching[0].sx - pinching[1].sx, pinching[0].sy - pinching[1].sy)
                if (g != G.SCALE) {
                    endGesture(true)
                    g = G.SCALE
                    val mx = (pinching[0].sx + pinching[1].sx) / 2f
                    val my = (pinching[0].sy + pinching[1].sy) / 2f
                    scaleWin = hitTest(mx, my)?.first
                        ?: hitTest(pinching[0].sx, pinching[0].sy)?.first
                        ?: hitTest(pinching[1].sx, pinching[1].sy)?.first
                    startDist = max(dist, 1f)
                    startScale = scaleWin?.userScale ?: 1f
                } else {
                    scaleWin?.let { it.userScale = (startScale * dist / startDist).coerceIn(0.4f, 2.5f) }
                }
            }
            pinching.size == 1 -> {
                val p = pinching[0]
                when (g) {
                    G.NONE -> beginGesture(p)
                    G.SCALE -> g = G.WAIT // رجعنا ليد وحدة: ننتظر تفلت قبل أي إيماءة جديدة
                    G.WAIT -> {}
                    else -> continueGesture(p)
                }
            }
            else -> {
                // نمهل 120 ملي ثانية قبل الإفلات، عشان لو ضاعت القرصة لإطار واحد ما تنفلت
                if (now - lastPinchMs > 120) endGesture(false)
            }
        }
    }

    private fun beginGesture(p: Hand) {
        val hit = hitTest(p.sx, p.sy)
        if (hit == null) {
            g = G.WAIT
            return
        }
        val w = hit.first
        val h = hit.second
        raise(w)
        gWin = w
        when (h.zone) {
            GlassWindow.Zone.CLOSE -> g = G.CLOSE
            GlassWindow.Zone.GRAB -> {
                g = G.MOVE
                gGrabDx = scene.width / 2f + w.translationX - p.sx
                gGrabDy = scene.height / 2f + w.translationY - p.sy
            }
            else -> {
                g = G.CONTENT
                gTarget = h.target
                gMoved = false
                val l = w.mapToLocal(p.sx, p.sy, scene.width.toFloat(), scene.height.toFloat())
                gOffX = l[0] - h.vx
                gOffY = l[1] - h.vy
                gStartLX = l[0]
                gStartLY = l[1]
                gLastLX = l[0]
                gLastLY = l[1]
                sendTouch(MotionEvent.ACTION_DOWN, l[0], l[1])
            }
        }
    }

    private fun continueGesture(p: Hand) {
        val w = gWin ?: return
        when (g) {
            G.MOVE -> dragWindowTo(w, p.sx + gGrabDx, p.sy + gGrabDy)
            G.CONTENT -> {
                val l = w.mapToLocal(p.sx, p.sy, scene.width.toFloat(), scene.height.toFloat())
                val slop = 12f * resources.displayMetrics.density
                if (!gMoved && hypot(l[0] - gStartLX, l[1] - gStartLY) > slop) gMoved = true
                if (gMoved) {
                    gLastLX = l[0]
                    gLastLY = l[1]
                    sendTouch(MotionEvent.ACTION_MOVE, l[0], l[1])
                }
            }
            else -> {}
        }
    }

    private fun endGesture(cancel: Boolean) {
        when (g) {
            G.CONTENT -> {
                if (cancel) {
                    sendTouch(MotionEvent.ACTION_CANCEL, gLastLX, gLastLY)
                } else {
                    sendTouch(MotionEvent.ACTION_UP, if (gMoved) gLastLX else gStartLX, if (gMoved) gLastLY else gStartLY)
                }
            }
            G.CLOSE -> if (!cancel) gWin?.let { closeWindow(it) }
            else -> {}
        }
        g = G.NONE
        gWin = null
        gTarget = null
        gMoved = false
    }

    /** يحدد الاتجاه الجديد للنافذة بحيث يصير مركزها عند نقطة المشهد (px, py). الحركة تتنعّم كل إطار. */
    private fun dragWindowTo(w: GlassWindow, px: Float, py: Float) {
        val f = focalPx()
        val x = (px - scene.width / 2f) / f
        val y = -(py - scene.height / 2f) / f
        val z = -1f
        val n = sqrt(x * x + y * y + z * z)
        val dx = x / n
        val dy = y / n
        val dz = z / n
        // من إحداثيات الجهاز إلى العالم: world = R * device
        val wx = rot[0] * dx + rot[1] * dy + rot[2] * dz
        val wy = rot[3] * dx + rot[4] * dy + rot[5] * dz
        val wz = rot[6] * dx + rot[7] * dy + rot[8] * dz
        w.dragTarget = floatArrayOf(wx, wy, wz)
    }

    // ---------------------------------------------------------------- الكاميرا

    /** البعد البؤري بالبكسل على الشاشة (الضلع الطويل للحساس يطابق ارتفاع الصورة المعروضة). */
    private fun focalPx(): Float {
        val pw = previewView.width.toFloat()
        val ph = previewView.height.toFloat()
        val displayedLong = max(ph, pw * 4f / 3f)
        return focalRatio * fovCal * displayedLong
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(1024, 768),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()
                )
                .build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            // دقة صغيرة لتحليل اليد = أسرع
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(320, 240),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                            )
                        )
                        .build()
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }

            provider.unbindAll()
            val camera = provider.bindToLifecycle(
                this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
            )
            readCameraFocal(camera.cameraInfo)
        }, ContextCompat.getMainExecutor(this))
    }

    /** نقرأ البعد البؤري وحجم الحساس من الكاميرا نفسها، عشان تثبيت النوافذ يكون دقيق. */
    @androidx.annotation.OptIn(ExperimentalCamera2Interop::class)
    private fun readCameraFocal(info: CameraInfo) {
        try {
            val c2 = Camera2CameraInfo.from(info)
            val focal = c2.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )?.firstOrNull() ?: return
            val size = c2.getCameraCharacteristic(
                CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE
            ) ?: return
            val longSide = max(size.width, size.height)
            val shortSide = min(size.width, size.height)
            // المعاينة بنسبة 4:3، فلو الحساس أعرض من ذلك نقص الزيادة
            val effectiveLong = min(longSide, shortSide * 4f / 3f)
            if (focal > 0f && effectiveLong > 0f) focalRatio = focal / effectiveLong
        } catch (e: Exception) {
            // نبقى على القيمة الافتراضية
        }
    }

    // ------------------------------------------------------------ دورة الحياة

    override fun onResume() {
        super.onResume()
        windows.forEach { (it.content as? WebView)?.onResume() }
        // نفضّل حساس اللعب (جيروسكوب + تسارع بدون بوصلة): أنعم وأسرع وما يقفز
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (sensor == null) {
            Toast.makeText(this, "جوالك ما فيه حساس دوران", Toast.LENGTH_LONG).show()
        } else {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        needRecenter = true
        running = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
        if (vrMode) startMirror()
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        running = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        mirrorRunning = false
        mainHandler.removeCallbacks(mirrorRunnable)
        windows.forEach { (it.content as? WebView)?.onPause() }
    }

    override fun onDestroy() {
        mirrorRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        appView?.shutdown()
        analysisExecutor.execute {
            landmarker?.close()
            landmarker = null
        }
        analysisExecutor.shutdown()
        windows.forEach { (it.content as? WebView)?.destroy() }
        super.onDestroy()
    }

    // ------------------------------------------------------------- الجيروسكوب

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    /** نخزّن العينات فقط؛ التحديث الفعلي يصير مرة كل إطار في stepFrame. */
    override fun onSensorChanged(event: SensorEvent) {
        val type = event.sensor.type
        if (type != Sensor.TYPE_GAME_ROTATION_VECTOR && type != Sensor.TYPE_ROTATION_VECTOR) return
        val m = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(m, event.values)
        history.addLast(Sample(event.timestamp, m))
        latestTs = event.timestamp
        while (history.size > 1 && history.first().t < event.timestamp - 1_000_000_000L) {
            history.removeFirst()
        }
    }

    private fun stepFrame() {
        if (history.isEmpty()) return

        // نستخدم اتجاه الجوال قبل 60 ملي ثانية تقريباً، لأن صورة الكاميرا متأخرة عن الحساس
        val target = latestTs - CAMERA_LATENCY_MS * 1_000_000L
        var chosen = history.first()
        for (s in history) {
            if (s.t <= target) chosen = s else break
        }
        System.arraycopy(chosen.m, 0, rot, 0, 9)

        // في وضع النظارة: نعرف اتجاه تدوير الجوال تلقائياً.
        if (vrMode) {
            val x = history.last().m[6]
            if (abs(x) > 0.6f) {
                val d = if (x > 0f) 1 else -1
                if (d != vrDir) {
                    vrDir = d
                    applyVr()
                }
            }
        }

        if (needRecenter && recenterAll()) needRecenter = false

        for (w in windows) {
            if (w.visibility != View.VISIBLE) continue

            // تحريك النافذة بنعومة نحو مكان اليد (اليد ~25 إطار بالثانية، والشاشة 60+)
            val t = w.dragTarget
            if (t != null) {
                val a = w.anchor
                val nx = a[0] + (t[0] - a[0]) * 0.4f
                val ny = a[1] + (t[1] - a[1]) * 0.4f
                val nz = a[2] + (t[2] - a[2]) * 0.4f
                val n = sqrt(nx * nx + ny * ny + nz * nz)
                if (n > 1e-4f) w.setAnchor(nx / n, ny / n, nz / n)
                val holding = g == G.MOVE && gWin === w
                if (!holding && abs(t[0] - a[0]) + abs(t[1] - a[1]) + abs(t[2] - a[2]) < 0.002f) {
                    w.dragTarget = null
                }
            }
            updateWindow(w)
        }
    }

    /** يحوّل متجهاً من العالم إلى إحداثيات الجهاز (R transpose). */
    private fun toDevice(v: FloatArray): FloatArray = floatArrayOf(
        rot[0] * v[0] + rot[3] * v[1] + rot[6] * v[2],
        rot[1] * v[0] + rot[4] * v[1] + rot[7] * v[2],
        rot[2] * v[0] + rot[5] * v[1] + rot[8] * v[2]
    )

    private fun updateWindow(w: GlassWindow) {
        val a = toDevice(w.anchor)
        val u = toDevice(w.anchorUp)
        val depth = -a[2] // الكاميرا تنظر باتجاه -Z

        if (depth < 0.1f) {
            if (w.alpha != 0f) w.alpha = 0f
            return
        }
        if (w.alpha != 1f) w.alpha = 1f

        // نحدّث الخصائص فقط لو تغيّرت فعلاً، عشان ما نعيد رسم الشاشة بلا فايدة (يريّح الجوال الضعيف)
        val f = focalPx()
        val tx = f * a[0] / depth
        val ty = -f * a[1] / depth
        val rz = Math.toDegrees(atan2(u[0], u[1]).toDouble()).toFloat()
        if (abs(tx - w.translationX) > 0.3f) w.translationX = tx
        if (abs(ty - w.translationY) > 0.3f) w.translationY = ty
        if (abs(rz - w.rotation) > 0.05f) w.rotation = rz
        if (TILT != 0f) {
            val ry = flipY * TILT * Math.toDegrees(atan2(a[0], depth).toDouble()).toFloat()
            val rx = flipX * TILT * Math.toDegrees(atan2(a[1], depth).toDouble()).toFloat()
            if (abs(ry - w.rotationY) > 0.1f) w.rotationY = ry
            if (abs(rx - w.rotationX) > 0.1f) w.rotationX = rx
        }
        if (w.scaleX != w.userScale) {
            w.scaleX = w.userScale
            w.scaleY = w.userScale
        }
    }
}
