package com.example.arscreen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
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
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * نسخة تجريبية 2:
 * - الكاميرا في الخلفية + نافذة ويب عايمة مثبتة في الفراغ (جيروسكوب)
 * - تتبع اليد (MediaPipe):
 *     قرصة بيد واحدة على النافذة (الإبهام + السبابة) = إمساك النافذة وتحريكها
 *     قرصة باليدين = تكبير وتصغير
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        // الزاوية الرأسية لمجال رؤية الكاميرا (درجات). غيّرها لو النافذة تتحرك أسرع/أبطأ من الغرفة.
        private const val VFOV_DEG = 66f

        // قوة ميلان النافذة (تأثير ثلاثي الأبعاد). 0 = بدون ميلان.
        private const val TILT = 0.8f

        private const val HOME = "https://m.youtube.com"
        private const val MODEL = "hand_landmarker.task"

        // حساسية القرصة: النسبة بين مسافة (الإبهام-السبابة) وحجم الكف
        private const val PINCH_ON = 0.33f
        private const val PINCH_OFF = 0.50f
    }

    private class Hand(val sx: Float, val sy: Float, val pinching: Boolean)

    private lateinit var previewView: PreviewView
    private lateinit var panel: WebView
    private lateinit var urlInput: EditText
    private lateinit var hint: TextView
    private lateinit var sensorManager: SensorManager

    // مصفوفة الدوران: من إحداثيات الجهاز إلى إحداثيات العالم (شرق، شمال، أعلى)
    private val rot = FloatArray(9)

    // اتجاه النافذة في العالم، واتجاه "الأعلى" الخاص بها
    private var anchor = floatArrayOf(0f, 1f, 0f)
    private var anchorUp = floatArrayOf(0f, 0f, 1f)

    private var needRecenter = true
    private var userScale = 1f
    private var flipX = 1f
    private var flipY = 1f
    private var focalPx = 1000f

    // ---- اليد ----
    private var landmarker: HandLandmarker? = null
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

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) startCamera()
            else Toast.makeText(this, "لازم إذن الكاميرا", Toast.LENGTH_LONG).show()
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        panel = findViewById(R.id.panel)
        urlInput = findViewById(R.id.urlInput)
        hint = findViewById(R.id.hint)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager

        val dm = resources.displayMetrics
        focalPx = (dm.heightPixels / 2f) / tan(Math.toRadians(VFOV_DEG / 2.0)).toFloat()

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

        // نقاط تظهر مكان أصابع القرصة
        val root = previewView.parent as FrameLayout
        val dotSize = (28 * dm.density).toInt()
        dots = List(2) {
            View(this).apply {
                layoutParams = FrameLayout.LayoutParams(dotSize, dotSize)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.WHITE)
                }
                visibility = View.GONE
            }.also { root.addView(it) }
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

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (panel.canGoBack()) {
                    panel.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        setupHandLandmarker()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ------------------------------------------------------------------ اليد

    private fun setupHandLandmarker() {
        try {
            val options = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                .setNumHands(2)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setResultListener { result, image ->
                    onHandResult(result, image.width, image.height)
                }
                .setErrorListener { }
                .build()
            landmarker = HandLandmarker.createFromOptions(this, options)
        } catch (e: Exception) {
            landmarker = null
            hint.text = "ملف النموذج hand_landmarker.task ناقص، تتبع اليد متوقف"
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
            val m = Matrix().apply { postRotate(proxy.imageInfo.rotationDegrees.toFloat()) }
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

    /** يُستدعى من خيط MediaPipe. نحوّل الإحداثيات لإحداثيات الشاشة ثم ننتقل للخيط الرئيسي. */
    private fun onHandResult(result: HandLandmarkerResult, iw: Int, ih: Int) {
        val pw = previewView.width.toFloat()
        val ph = previewView.height.toFloat()
        if (pw == 0f || ph == 0f) return

        // PreviewView (FILL_CENTER) يكبّر الصورة ويقص الزوائد
        val scale = max(pw / iw, ph / ih)
        val offX = (pw - iw * scale) / 2f
        val offY = (ph - ih * scale) / 2f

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

            val rawX = offX + (thumb.x() + index.x()) / 2f * iw * scale
            val rawY = offY + (thumb.y() + index.y()) / 2f * ih * scale
            if (smValid[i]) {
                smX[i] += (rawX - smX[i]) * 0.6f
                smY[i] += (rawY - smY[i]) * 0.6f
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

        val pinching = hands.filter { it.pinching }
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
                    // نبدأ الإمساك فقط لو القرصة قريبة من النافذة
                    val halfW = panel.width * userScale / 2f * 1.3f
                    val halfH = panel.height * userScale / 2f * 1.3f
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
                dragging = false
                scaling = false
            }
        }
    }

    /** يحرّك اتجاه النافذة في العالم بحيث يصير مركزها عند نقطة الشاشة (px, py). */
    private fun dragPanelTo(px: Float, py: Float) {
        val cx = previewView.width / 2f
        val cy = previewView.height / 2f
        val x = (px - cx) / focalPx
        val y = -(py - cy) / focalPx
        val z = -1f
        val n = sqrt(x * x + y * y + z * z)
        val dx = x / n
        val dy = y / n
        val dz = z / n
        // من إحداثيات الجهاز إلى العالم: world = R * device
        val wx = rot[0] * dx + rot[1] * dy + rot[2] * dz
        val wy = rot[3] * dx + rot[4] * dy + rot[5] * dz
        val wz = rot[6] * dx + rot[7] * dy + rot[8] * dz
        setAnchor(wx, wy, wz)
    }

    // ---------------------------------------------------------------- الكاميرا

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
            analysis.setAnalyzer(analysisExecutor) { proxy -> analyze(proxy) }

            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }, ContextCompat.getMainExecutor(this))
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
        val sensor = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (sensor == null) {
            Toast.makeText(this, "جوالك ما فيه حساس دوران", Toast.LENGTH_LONG).show()
        } else {
            sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
        needRecenter = true
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        panel.onPause()
    }

    override fun onDestroy() {
        landmarker?.close()
        landmarker = null
        analysisExecutor.shutdown()
        panel.destroy()
        super.onDestroy()
    }

    // ------------------------------------------------------------- الجيروسكوب

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rot, event.values)
        if (needRecenter && recenter()) needRecenter = false
        updatePanel()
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

        panel.translationX = focalPx * a[0] / depth
        panel.translationY = -focalPx * a[1] / depth
        panel.rotation = Math.toDegrees(atan2(u[0], u[1]).toDouble()).toFloat()
        panel.rotationY = flipY * TILT * Math.toDegrees(atan2(a[0], depth).toDouble()).toFloat()
        panel.rotationX = flipX * TILT * Math.toDegrees(atan2(a[1], depth).toDouble()).toFloat()
        panel.scaleX = userScale
        panel.scaleY = userScale
    }
}
