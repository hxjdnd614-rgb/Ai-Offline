package com.example.arscreen

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import android.view.Choreographer
import android.view.Gravity
import android.view.KeyEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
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
import kotlin.math.sign
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * نسخة تجريبية 4:
 * - النافذة مثبتة في الفراغ (حساس الدوران + تعويض تأخر الكاميرا + مجال رؤية الكاميرا الحقيقي)
 * - تتبع اليد أسرع (GPU + دقة أقل + تنعيم ذكي)، وتقدر تمسك النافذة وتنقلها بالقرصة
 * - وضع النظارة (VR box)
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        // مجال الرؤية الرأسي الافتراضي (درجات) لو ما قدرنا نقرأه من الكاميرا.
        private const val VFOV_DEG = 66f

        // تأخر صورة الكاميرا عن الحساس (ملي ثانية). لو النافذة "تسبق" الغرفة زوّدها، ولو "تتأخر" قلّلها.
        private const val CAMERA_LATENCY_MS = 60L

        // قوة ميلان النافذة (تأثير ثلاثي الأبعاد). 0 = بدون ميلان.
        private const val TILT = 0.8f

        private const val HOME = "https://m.youtube.com"
        private const val MODEL = "hand_landmarker.task"

        // حساسية القرصة: النسبة بين مسافة (الإبهام-السبابة) وحجم الكف
        private const val PINCH_ON = 0.38f
        private const val PINCH_OFF = 0.55f

        // مستويات التقريب في وضع النظارة (1 = الصورة كاملة داخل العين)
        private val VR_ZOOMS = floatArrayOf(1f, 1.4f, 1.9f)
    }

    private class Hand(val sx: Float, val sy: Float, val pinching: Boolean)
    private class Sample(val t: Long, val m: FloatArray)

    private lateinit var rootView: FrameLayout
    private lateinit var eyeA: FrameLayout
    private lateinit var eyeB: ImageView
    private lateinit var scene: FrameLayout
    private lateinit var controls: View
    private lateinit var previewView: PreviewView
    private lateinit var panel: WebView
    private lateinit var urlInput: EditText
    private lateinit var hint: TextView
    private lateinit var sensorManager: SensorManager

    // ---- الشاشة الرئيسية (Home View) ----
    private lateinit var home: HomeView
    private lateinit var crown: View
    private lateinit var envOverlay: EnvView
    private var homeOpen = false
    private var homeP = 0f // 0 = مقفولة، 1 = مفتوحة كاملة (للحركة)
    private var homeAnim: ValueAnimator? = null
    private var homeAnchor = floatArrayOf(0f, 1f, 0f)
    private var homeUp = floatArrayOf(0f, 0f, 1f)

    // ---- الاتجاه ----
    // مصفوفة الدوران المستعملة (بعد تعويض التأخر): من إحداثيات الجهاز إلى العالم
    private val rot = FloatArray(9)
    private val history = ArrayDeque<Sample>()
    private var latestTs = 0L
    private var running = false

    // اتجاه النافذة في العالم، واتجاه "الأعلى" الخاص بها
    private var anchor = floatArrayOf(0f, 1f, 0f)
    private var anchorUp = floatArrayOf(0f, 0f, 1f)
    private var dragTarget: FloatArray? = null

    private var needRecenter = true
    private var userScale = 1f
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
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var lastTs = 0L
    private val pinchState = BooleanArray(2)
    private val smX = FloatArray(2)
    private val smY = FloatArray(2)
    private val smValid = BooleanArray(2)
    private lateinit var dots: List<View>

    private var dragging = false
    private var grabDx = 0f
    private var grabDy = 0f
    private var scaling = false
    private var startDist = 1f
    private var startScale = 1f
    private var lastPinchMs = 0L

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
        previewView = findViewById(R.id.previewView)
        panel = findViewById(R.id.panel)
        urlInput = findViewById(R.id.urlInput)
        hint = findViewById(R.id.hint)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        fovCal = getSharedPreferences("ar", Context.MODE_PRIVATE).getFloat("fovCal", 1f)

        // TextureView بدل SurfaceView، عشان نقدر ننسخ الصورة للعين الثانية (PixelCopy)
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE

        val dm = resources.displayMetrics
        panel.cameraDistance = 6000f * dm.density
        panel.setBackgroundColor(Color.WHITE)
        panel.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        panel.webViewClient = WebViewClient()
        panel.loadUrl(HOME)

        // البيئة (تغطي الكاميرا) ثم الشاشة الرئيسية فوق النافذة
        envOverlay = EnvView(this).apply {
            visibility = View.GONE
            alpha = 0f
        }
        scene.addView(
            envOverlay, scene.indexOfChild(panel),
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        home = HomeView(this, { app -> launchApp(app) }, { i -> setEnvironment(i) }).apply {
            visibility = View.GONE
        }
        scene.addView(home, scene.indexOfChild(panel) + 1, FrameLayout.LayoutParams(1, 1, Gravity.CENTER))

        // زر "التاج الرقمي": ضغطة = فتح/إغلاق الشاشة الرئيسية، ضغطة طويلة = إعادة تمركز
        val crownSize = (48 * dm.density).toInt()
        crown = CrownButton(this).apply {
            setOnClickListener { toggleHome() }
            setOnLongClickListener {
                recenterAll()
                true
            }
        }
        scene.addView(
            crown,
            FrameLayout.LayoutParams(crownSize, crownSize, Gravity.TOP or Gravity.RIGHT).apply {
                topMargin = (34 * dm.density).toInt()
                rightMargin = (12 * dm.density).toInt()
            }
        )
        Thread { loadApps() }.start()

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

        findViewById<Button>(R.id.btnGo).setOnClickListener { go() }
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                go()
                true
            } else false
        }
        findViewById<Button>(R.id.btnRecenter).setOnClickListener { needRecenter = true }
        findViewById<Button>(R.id.btnMinus).setOnClickListener { userScale = max(0.4f, userScale * 0.9f) }
        findViewById<Button>(R.id.btnPlus).setOnClickListener { userScale = min(2.5f, userScale * 1.1f) }
        findViewById<Button>(R.id.btnFlipY).setOnClickListener { flipY = -flipY }
        findViewById<Button>(R.id.btnFlipX).setOnClickListener { flipX = -flipX }
        findViewById<Button>(R.id.btnVr).setOnClickListener { setVr(true) }
        findViewById<Button>(R.id.btnVrZoom).setOnClickListener { cycleVrZoom() }
        findViewById<Button>(R.id.btnFovMinus).setOnClickListener { adjustFov(0.97f) }
        findViewById<Button>(R.id.btnFovPlus).setOnClickListener { adjustFov(1.03f) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    homeOpen -> closeHome()
                    vrMode -> setVr(false)
                    panel.canGoBack() -> panel.goBack()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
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

    /** البعد البؤري بالبكسل على الشاشة (الضلع الطويل للحساس يطابق ارتفاع الصورة المعروضة). */
    private fun focalPx(): Float {
        val pw = previewView.width.toFloat()
        val ph = previewView.height.toFloat()
        val displayedLong = max(ph, pw * 4f / 3f)
        return focalRatio * fovCal * displayedLong
    }

    private fun adjustFov(factor: Float) {
        fovCal = (fovCal * factor).coerceIn(0.6f, 1.6f)
        getSharedPreferences("ar", Context.MODE_PRIVATE).edit().putFloat("fovCal", fovCal).apply()
        Toast.makeText(this, "معايرة الحركة: ${(fovCal * 100).toInt()}%", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------ وضع النظارة

    private fun setVr(on: Boolean) {
        vrMode = on
        applyVr()
        if (on) {
            Toast.makeText(
                this,
                "ركّب الجوال في النظارة. رفع الصوت = خروج، خفض الصوت = تقريب",
                Toast.LENGTH_LONG
            ).show()
            // بعد ما تركّب الجوال، نعيد تمركز النافذة قدامك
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
            crown.visibility = View.GONE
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
            crown.visibility = View.VISIBLE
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
                mainHandler.postDelayed(mirrorRunnable, 8)
            }, mainHandler)
        } catch (e: IllegalArgumentException) {
            mainHandler.postDelayed(mirrorRunnable, 100)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                setVr(!vrMode)
                return true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                // في وضع النظارة: خفض الصوت = زر التاج (فتح/إغلاق الشاشة الرئيسية)
                if (vrMode) toggleHome() else needRecenter = true
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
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
            landmarker = buildLandmarker(Delegate.GPU)
            usingGpu = true
        } catch (e: Exception) {
            try {
                landmarker = buildLandmarker(Delegate.CPU)
                usingGpu = false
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
        if (lm == null) {
            proxy.close()
            return
        }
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

    private fun handleHands(hands: List<Hand>) {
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

        // الشاشة الرئيسية مفتوحة: اليد تتحكم فيها (نظر = تمرير، قرصة = نقر، قرصة وسحب = تقليب)
        if (homeOpen) {
            dragging = false
            scaling = false
            val cx = previewView.width / 2f + home.translationX
            val cy = previewView.height / 2f + home.translationY
            val th = Math.toRadians(home.rotation.toDouble())
            val cs = Math.cos(th).toFloat()
            val sn = Math.sin(th).toFloat()
            val s = max(home.scaleX, 0.01f)
            home.onHands(hands.map { h ->
                val dx = h.sx - cx
                val dy = h.sy - cy
                HandPoint(
                    (dx * cs + dy * sn) / s + home.width / 2f,
                    (-dx * sn + dy * cs) / s + home.height / 2f,
                    h.pinching
                )
            })
            return
        }

        val now = SystemClock.uptimeMillis()
        val pinching = hands.filter { it.pinching }
        if (pinching.isNotEmpty()) lastPinchMs = now

        when {
            pinching.size >= 2 -> {
                dragging = false
                val d = hypot(pinching[0].sx - pinching[1].sx, pinching[0].sy - pinching[1].sy)
                if (!scaling) {
                    scaling = true
                    startDist = max(d, 1f)
                    startScale = userScale
                } else {
                    userScale = (startScale * d / startDist).coerceIn(0.4f, 2.5f)
                }
            }
            pinching.size == 1 -> {
                scaling = false
                val p = pinching[0]
                val cx = previewView.width / 2f + panel.translationX
                val cy = previewView.height / 2f + panel.translationY
                if (!dragging) {
                    // نبدأ الإمساك لو القرصة قريبة من النافذة (هامش واسع عشان يكون الإمساك سهل)
                    val halfW = panel.width * userScale / 2f * 1.8f
                    val halfH = panel.height * userScale / 2f * 1.8f
                    if (abs(p.sx - cx) < halfW && abs(p.sy - cy) < halfH) {
                        dragging = true
                        grabDx = cx - p.sx
                        grabDy = cy - p.sy
                    }
                } else {
                    dragPanelTo(p.sx + grabDx, p.sy + grabDy)
                }
            }
            else -> {
                // نمهل 200 ملي ثانية قبل ما نفلت النافذة، عشان لو ضاعت القرصة لإطار واحد ما تنفلت
                if (now - lastPinchMs > 200) {
                    dragging = false
                    scaling = false
                }
            }
        }
    }

    /** يحدد الاتجاه الجديد للنافذة بحيث يصير مركزها عند نقطة المشهد (px, py). الحركة تتنعّم كل إطار. */
    private fun dragPanelTo(px: Float, py: Float) {
        val f = focalPx()
        val cx = previewView.width / 2f
        val cy = previewView.height / 2f
        val x = (px - cx) / f
        val y = -(py - cy) / f
        val z = -1f
        val n = sqrt(x * x + y * y + z * z)
        val dx = x / n
        val dy = y / n
        val dz = z / n
        // من إحداثيات الجهاز إلى العالم: world = R * device
        val wx = rot[0] * dx + rot[1] * dy + rot[2] * dz
        val wy = rot[3] * dx + rot[4] * dy + rot[5] * dz
        val wz = rot[6] * dx + rot[7] * dy + rot[8] * dz
        dragTarget = floatArrayOf(wx, wy, wz)
    }

    // ---------------------------------------------------------------- الكاميرا

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            // دقة صغيرة لتحليل اليد = أسرع
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                Size(480, 360),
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

    /** نقرأ البعد البؤري وحجم الحساس من الكاميرا نفسها، عشان تثبيت النافذة يكون دقيق. */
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

    private fun go() {
        var t = urlInput.text.toString().trim()
        if (t.isEmpty()) return
        t = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            t.contains(" ") || !t.contains(".") -> "https://www.google.com/search?q=" + Uri.encode(t)
            else -> "https://$t"
        }
        panel.loadUrl(t)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlInput.windowToken, 0)
        urlInput.clearFocus()
    }

    // ------------------------------------------------------------ دورة الحياة

    override fun onResume() {
        super.onResume()
        panel.onResume()
        // نفضّل حساس اللعب (جيروسكوب + تسارع بدون بوصلة): أنعم وأسرع وما يقفز
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (sensor == null) {
            Toast.makeText(this, "جوالك ما فيه حساس دوران", Toast.LENGTH_LONG).show()
        } else {
            sensorManager.registerListener(this, sensor, 5000) // 200 مرة بالثانية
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
        panel.onPause()
    }

    override fun onDestroy() {
        mirrorRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        analysisExecutor.execute {
            landmarker?.close()
            landmarker = null
        }
        analysisExecutor.shutdown()
        panel.destroy()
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
        // لو محور X للجهاز يشير للأعلى فالجوال مقلوب لليسار (القمة يسار) والمشهد يدور مع عقارب الساعة.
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

        if (needRecenter && recenter()) {
            needRecenter = false
            dragTarget = null
        }

        // تحريك النافذة بنعومة نحو مكان اليد (اليد ~25 إطار بالثانية، والشاشة 60+)
        val t = dragTarget
        if (t != null) {
            val nx = anchor[0] + (t[0] - anchor[0]) * 0.4f
            val ny = anchor[1] + (t[1] - anchor[1]) * 0.4f
            val nz = anchor[2] + (t[2] - anchor[2]) * 0.4f
            val n = sqrt(nx * nx + ny * ny + nz * nz)
            if (n > 1e-4f) setAnchor(nx / n, ny / n, nz / n)
            if (!dragging && abs(t[0] - anchor[0]) + abs(t[1] - anchor[1]) + abs(t[2] - anchor[2]) < 0.002f) {
                dragTarget = null
            }
        }

        updatePanel()
        updateHome()
    }

    // ------------------------------------------------------ الشاشة الرئيسية (Home View)

    private fun toggleHome() {
        if (homeOpen) closeHome() else openHome()
    }

    private fun openHome() {
        if (homeOpen) return
        homeOpen = true
        placeHome()
        val w = (previewView.width * 0.94f).toInt()
        home.layoutParams = FrameLayout.LayoutParams(w, (w * 0.8f).toInt(), Gravity.CENTER)
        home.visibility = View.VISIBLE
        home.onOpened()
        animateHome(1f, 380)
    }

    private fun closeHome() {
        if (!homeOpen) return
        homeOpen = false
        home.clearHover()
        animateHome(0f, 260)
    }

    private fun animateHome(target: Float, ms: Long) {
        homeAnim?.cancel()
        val a = ValueAnimator.ofFloat(homeP, target)
        var cancelled = false
        a.duration = ms
        a.interpolator = DecelerateInterpolator()
        a.addUpdateListener {
            homeP = it.animatedValue as Float
            home.alpha = homeP
        }
        a.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled && target == 0f) home.visibility = View.GONE
            }
        })
        homeAnim = a
        a.start()
    }

    /** الشاشة الرئيسية تظهر قدامك وتثبت في مكانها بالغرفة (زي visionOS). */
    private fun placeHome() {
        var fx = -rot[2]
        var fy = -rot[5]
        var fz = -rot[8]
        if (sqrt(fx * fx + fy * fy + fz * fz) < 0.5f) {
            fx = 0f
            fy = 1f
            fz = 0f
        }
        if (abs(fz) > 0.96f) {
            val s = sqrt(1f - 0.96f * 0.96f)
            val h = hypot(fx, fy)
            if (h > 1e-4f) {
                fx = fx / h * s
                fy = fy / h * s
            } else {
                fx = s
                fy = 0f
            }
            fz = 0.96f * sign(fz)
        }
        homeAnchor = floatArrayOf(fx, fy, fz)
        val ux = -fz * fx
        val uy = -fz * fy
        val uz = 1f - fz * fz
        val len = sqrt(ux * ux + uy * uy + uz * uz)
        homeUp = floatArrayOf(ux / len, uy / len, uz / len)
    }

    private fun updateHome() {
        if (home.visibility != View.VISIBLE) {
            if (panel.alpha != 1f) panel.alpha = 1f
            return
        }
        val a = toDevice(homeAnchor)
        val u = toDevice(homeUp)
        val depth = -a[2]
        if (depth < 0.1f) {
            home.alpha = 0f
            return
        }
        val f = focalPx()
        home.translationX = f * a[0] / depth
        home.translationY = -f * a[1] / depth
        home.rotation = Math.toDegrees(atan2(u[0], u[1]).toDouble()).toFloat()
        val s = 0.86f + 0.14f * homeP
        home.scaleX = s
        home.scaleY = s
        home.alpha = homeP
        // النافذة اللي ورا تبهت وتصغر شوي (مثل visionOS)
        panel.alpha = 1f - 0.6f * homeP
    }

    private fun recenterAll() {
        needRecenter = true
        if (homeOpen) placeHome()
        Toast.makeText(this, "تمركز", Toast.LENGTH_SHORT).show()
    }

    private fun setEnvironment(i: Int) {
        envOverlay.animate().cancel()
        if (i == 0) {
            envOverlay.animate().alpha(0f).setDuration(500).withEndAction {
                envOverlay.visibility = View.GONE
            }.start()
        } else {
            envOverlay.def = ENVS[i]
            envOverlay.visibility = View.VISIBLE
            envOverlay.animate().alpha(1f).setDuration(600).start()
        }
    }

    private fun launchApp(app: AppEntry) {
        val intent = packageManager.getLaunchIntentForPackage(app.pkg)
        if (intent == null) {
            Toast.makeText(this, "ما نقدر نفتح ${app.label}", Toast.LENGTH_SHORT).show()
            return
        }
        closeHome()
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "ما نقدر نفتح ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }

    /** يجيب التطبيقات اللي تتفتح من الشاشة الرئيسية للجوال، مرتبة بالاسم. */
    private fun loadApps() {
        try {
            val pm = packageManager
            val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(query, 0)
            val apps = list
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .mapNotNull { ri ->
                    try {
                        AppEntry(
                            ri.loadLabel(pm).toString(),
                            ri.activityInfo.packageName,
                            renderIcon(ri.loadIcon(pm), 192)
                        )
                    } catch (e: Exception) {
                        null
                    }
                }
                .sortedBy { it.label.lowercase() }
            runOnUiThread { home.setApps(apps) }
        } catch (e: Exception) {
            runOnUiThread { home.setApps(emptyList()) }
        }
    }

    /** يثبت النافذة في الاتجاه اللي تشوفه الكاميرا الحين. */
    private fun recenter(): Boolean {
        // اتجاه الكاميرا الخلفية = -Z للجهاز، محوّل إلى إحداثيات العالم
        return setAnchor(-rot[2], -rot[5], -rot[8])
    }

    /** يضبط اتجاه النافذة في العالم (متجه وحدة) و"أعلاها". */
    private fun setAnchor(fx: Float, fy: Float, fz: Float): Boolean {
        if (abs(fz) > 0.97f) return false // شبه عمودي، ما نثبت

        anchor = floatArrayOf(fx, fy, fz)

        // الأعلى للنافذة = الأعلى في العالم مع جعله عمودياً على اتجاه النافذة
        val ux = -fz * fx
        val uy = -fz * fy
        val uz = 1f - fz * fz
        val len = sqrt(ux * ux + uy * uy + uz * uz)
        anchorUp = floatArrayOf(ux / len, uy / len, uz / len)
        return true
    }

    /** يحوّل متجهاً من العالم إلى إحداثيات الجهاز (R transpose). */
    private fun toDevice(v: FloatArray): FloatArray = floatArrayOf(
        rot[0] * v[0] + rot[3] * v[1] + rot[6] * v[2],
        rot[1] * v[0] + rot[4] * v[1] + rot[7] * v[2],
        rot[2] * v[0] + rot[5] * v[1] + rot[8] * v[2]
    )

    private fun updatePanel() {
        val a = toDevice(anchor)
        val u = toDevice(anchorUp)
        val depth = -a[2] // الكاميرا تنظر باتجاه -Z

        if (depth < 0.1f) {
            if (panel.visibility != View.INVISIBLE) panel.visibility = View.INVISIBLE
            return
        }
        if (panel.visibility != View.VISIBLE) panel.visibility = View.VISIBLE

        val f = focalPx()
        panel.translationX = f * a[0] / depth
        panel.translationY = -f * a[1] / depth
        panel.rotation = Math.toDegrees(atan2(u[0], u[1]).toDouble()).toFloat()
        panel.rotationY = flipY * TILT * Math.toDegrees(atan2(a[0], depth).toDouble()).toFloat()
        panel.rotationX = flipX * TILT * Math.toDegrees(atan2(a[1], depth).toDouble()).toFloat()
        panel.scaleX = userScale
        panel.scaleY = userScale
    }
}
