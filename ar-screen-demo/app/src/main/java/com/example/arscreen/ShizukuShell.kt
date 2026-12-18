package com.example.arscreen

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

/**
 * شِل بصلاحيات (shell) عن طريق Shizuku. نستعمله لتشغيل سيرفر scrcpy اللي ينشئ شاشة افتراضية
 * ونفتح عليها تطبيقاتك الحقيقية.
 */
object ShizukuShell {
    const val REQ = 4242

    private val exec = Executors.newSingleThreadExecutor()
    private var proc: Process? = null
    private var writer: BufferedWriter? = null

    fun available(): Boolean = try {
        Shizuku.pingBinder()
    } catch (e: Throwable) {
        false
    }

    fun granted(): Boolean = try {
        available() && !Shizuku.isPreV11() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    fun requestPermission() {
        try {
            if (available() && !Shizuku.isPreV11()) Shizuku.requestPermission(REQ)
        } catch (e: Throwable) {
            // نتجاهل
        }
    }

    @Synchronized
    private fun shell(): BufferedWriter? {
        writer?.let { return it }
        return try {
            // newProcess صارت private في نسخ Shizuku الجديدة، فنستدعيها بالانعكاس (reflection)
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            m.isAccessible = true
            val p = m.invoke(null, arrayOf("sh"), null, null) as Process
            proc = p
            BufferedWriter(OutputStreamWriter(p.outputStream)).also { writer = it }
        } catch (e: Throwable) {
            null
        }
    }

    /** يرسل أمر للشِل (بدون انتظار النتيجة). الأوامر تتنفذ بالترتيب. */
    fun run(cmd: String) {
        exec.execute {
            for (attempt in 0..1) {
                val w = shell() ?: return@execute
                try {
                    w.write(cmd)
                    w.newLine()
                    w.flush()
                    return@execute
                } catch (e: Throwable) {
                    synchronized(this) {
                        writer = null
                        try {
                            proc?.destroy()
                        } catch (_: Throwable) {
                        }
                        proc = null
                    }
                }
            }
        }
    }
}
