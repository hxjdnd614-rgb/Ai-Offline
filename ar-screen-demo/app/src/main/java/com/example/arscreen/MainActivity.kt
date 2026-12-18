package com.example.arscreen

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * نسخة تجريبية: الكاميرا في الخلفية + نافذة ويب عايمة "مثبتة" في الفراغ.
 * النافذة تبقى في مكانها لما تحرك جوالك (بالجيروسكوب).
 */
class MainActivity : AppCompatActivity(), SensorEventListener {

    companion object {
        // الزاوية الرأسية لمجال رؤية الكاميرا (درجات). غيّرها لو النافذة تتحرك أسرع/أبطأ من الغرفة.
        private const val VFOV_DEG = 66f

        // قوة ميلان النافذة (تأثير ثلاثي الأبعاد). 0 = بدون ميلان.
        private const val TILT = 0.8f

        private const val HOME = "https://m.youtube.com"
    }

    private lateinit var previewView: PreviewView
    private lateinit var panel: WebView
    private lateinit var urlInput: EditText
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

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview)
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
        panel.destroy()
        super.onDestroy()
    }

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
        val fx = -rot[2]
        val fy = -rot[5]
        val fz = -rot[8]
        if (abs(fz) > 0.97f) return false // الكاميرا شبه عمودية، ما نثبت

        anchor = floatArrayOf(fx, fy, fz)

        // الأعلى للنافذة = الأعلى في العالم مع جعله عمودياً على اتجاه النافذة
        val dot = fz // (0,0,1) · A
        val ux = -dot * fx
        val uy = -dot * fy
        val uz = 1f - dot * fz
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
