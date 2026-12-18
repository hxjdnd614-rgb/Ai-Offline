package com.example.arscreen

import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * عميل بسيط لسيرفر scrcpy (نسخة 3.x):
 *  - يشغّل السيرفر بصلاحيات shell (عن طريق Shizuku) مع new_display=720x1280/320،
 *    وهذا ينشئ شاشة افتراضية مستقلة نفتح عليها تطبيقاتك.
 *  - يستقبل الفيديو (H.264) ويفكّه على Surface حقّ النافذة.
 *  - يرسل اللمس والأزرار عبر قناة التحكم.
 */
class ScrcpyClient(private val ctx: Context) {

    companion object {
        const val W = 720
        const val H = 1280
        const val DPI = 320
        private var jarCopied = false
    }

    @Volatile
    private var running = false

    @Volatile
    private var control: OutputStream? = null
    private var videoSock: LocalSocket? = null
    private var ctrlSock: LocalSocket? = null
    private val ctlExec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var videoW = W

    @Volatile
    var videoH = H

    @Volatile
    var ready = false

    /** تُستدعى على الخيط الرئيسي لما يجهز الفيديو والتحكم. */
    var onReady: (() -> Unit)? = null

    /** تُستدعى على الخيط الرئيسي لو صار خطأ. */
    var onError: ((String) -> Unit)? = null

    val isRunning get() = running

    fun start(surface: Surface) {
        if (running) return
        running = true
        ready = false
        Thread { session(surface) }.also { it.isDaemon = true }.start()
    }

    fun stop() {
        running = false
        ready = false
        control = null
        try {
            videoSock?.close()
        } catch (_: Exception) {
        }
        try {
            ctrlSock?.close()
        } catch (_: Exception) {
        }
        ShizukuShell.run("pkill -f com.genymobile.scrcpy.Server")
    }

    private fun serverVersion(): String =
        ctx.assets.open("scrcpy-version.txt").bufferedReader().use { it.readText().trim() }

    private fun extractJar(): File {
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val f = File(dir, "scrcpy-server.jar")
        if (!jarCopied || !f.exists() || f.length() == 0L) {
            ctx.assets.open("scrcpy-server.jar").use { input ->
                f.outputStream().use { out -> input.copyTo(out) }
            }
            jarCopied = true
        }
        return f
    }

    private fun connectRetry(name: String, timeoutMs: Long): LocalSocket {
        val end = System.currentTimeMillis() + timeoutMs
        while (running) {
            val s = LocalSocket()
            try {
                s.connect(LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT))
                return s
            } catch (e: IOException) {
                try {
                    s.close()
                } catch (_: Exception) {
                }
                if (System.currentTimeMillis() > end) throw IOException("السيرفر ما رد")
                Thread.sleep(150)
            }
        }
        throw IOException("أُلغي")
    }

    private fun session(surface: Surface) {
        var codec: MediaCodec? = null
        try {
            val version = serverVersion()
            val jar = extractJar()
            val scid = Random.nextInt(0x10000000, 0x7fffffff).toString(16).padStart(8, '0')

            val cmd = "pkill -f com.genymobile.scrcpy.Server; " +
                "cp -f \"${jar.absolutePath}\" /data/local/tmp/arscreen-server.jar; " +
                "CLASSPATH=/data/local/tmp/arscreen-server.jar nohup app_process / " +
                "com.genymobile.scrcpy.Server $version scid=$scid log_level=info audio=false " +
                "video_codec=h264 max_fps=30 video_bit_rate=6000000 tunnel_forward=true " +
                "control=true clipboard_autosync=false new_display=${W}x$H/$DPI " +
                "> /data/local/tmp/arscreen.log 2>&1 &"
            ShizukuShell.run(cmd)

            val name = "scrcpy_$scid"
            val v = connectRetry(name, 20000)
            videoSock = v
            val c = connectRetry(name, 8000)
            ctrlSock = c

            val vin = DataInputStream(BufferedInputStream(v.inputStream, 1 shl 16))
            vin.readByte() // dummy byte
            vin.readFully(ByteArray(64)) // اسم الجهاز
            vin.readInt() // codec id (h264)
            val w = vin.readInt()
            val h = vin.readInt()
            videoW = w
            videoH = h

            control = c.outputStream
            // السيرفر يرسل رسائل (مثل الحافظة)، فنقرأها ونرميها حتى ما تنسد القناة
            Thread {
                try {
                    val buf = ByteArray(4096)
                    val input = c.inputStream
                    while (running && input.read(buf) >= 0) {
                        // نتجاهل
                    }
                } catch (_: Exception) {
                }
            }.also { it.isDaemon = true }.start()

            val fmt = MediaFormat.createVideoFormat("video/avc", w, h)
            if (Build.VERSION.SDK_INT >= 30) fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            codec = MediaCodec.createDecoderByType("video/avc")
            codec.configure(fmt, surface, null, 0)
            codec.start()

            ready = true
            main.post { onReady?.invoke() }

            val info = MediaCodec.BufferInfo()
            val header = ByteArray(12)
            while (running) {
                vin.readFully(header)
                val bb = ByteBuffer.wrap(header)
                val ptsFlags = bb.long
                val size = bb.int
                val data = ByteArray(size)
                vin.readFully(data)

                val config = (ptsFlags ushr 63) != 0L
                val pts = ptsFlags and 0x3FFFFFFFFFFFFFFFL

                var idx = codec.dequeueInputBuffer(20_000)
                while (idx < 0 && config && running) idx = codec.dequeueInputBuffer(20_000)
                if (idx >= 0) {
                    val ib = codec.getInputBuffer(idx)!!
                    ib.clear()
                    ib.put(data)
                    codec.queueInputBuffer(
                        idx, 0, size, pts,
                        if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                    )
                }
                var o = codec.dequeueOutputBuffer(info, 0)
                while (o >= 0) {
                    codec.releaseOutputBuffer(o, true)
                    o = codec.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (e: Throwable) {
            if (running) {
                val msg = when (e) {
                    is java.io.FileNotFoundException -> "ملف scrcpy-server ناقص (أعد البناء من GitHub)"
                    else -> e.message ?: e.toString()
                }
                main.post { onError?.invoke(msg) }
            }
        } finally {
            running = false
            ready = false
            control = null
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                videoSock?.close()
            } catch (_: Exception) {
            }
            try {
                ctrlSock?.close()
            } catch (_: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------- التحكم

    private fun send(bytes: ByteArray) {
        val out = control ?: return
        ctlExec.execute {
            try {
                out.write(bytes)
                out.flush()
            } catch (_: Exception) {
            }
        }
    }

    /** action: 0 = نزول، 1 = رفع، 2 = حركة. (fx, fy) بين 0 و 1 داخل الشاشة. */
    fun touch(action: Int, fx: Float, fy: Float) {
        val x = (fx.coerceIn(0f, 1f) * (videoW - 1)).toInt()
        val y = (fy.coerceIn(0f, 1f) * (videoH - 1)).toInt()
        val b = ByteBuffer.allocate(32)
        b.put(2) // INJECT_TOUCH_EVENT
        b.put(action.toByte())
        b.putLong(-2L) // pointer id: إصبع عام
        b.putInt(x)
        b.putInt(y)
        b.putShort(videoW.toShort())
        b.putShort(videoH.toShort())
        b.putShort(if (action == 1) 0.toShort() else 0xFFFF.toShort()) // الضغط
        b.putInt(0) // action button
        b.putInt(if (action == 1) 0 else 1) // buttons
        send(b.array())
    }

    fun key(keycode: Int) {
        for (action in 0..1) {
            val b = ByteBuffer.allocate(14)
            b.put(0) // INJECT_KEYCODE
            b.put(action.toByte())
            b.putInt(keycode)
            b.putInt(0)
            b.putInt(0)
            send(b.array())
        }
    }

    fun startApp(pkg: String) {
        val nb = pkg.toByteArray(Charsets.UTF_8)
        if (nb.size > 255) return
        val b = ByteBuffer.allocate(2 + nb.size)
        b.put(16) // START_APP
        b.put(nb.size.toByte())
        b.put(nb)
        send(b.array())
    }
}
