package com.example.linuxbox

import java.io.File
import java.util.concurrent.Executors

/** Runs /bin/sh inside the Linux root filesystem through proot and streams its output. */
class LinuxShell(
    private val env: LinuxEnv,
    private val onOutput: (String) -> Unit
) {
    private var proc: Process? = null
    private val writer = Executors.newSingleThreadExecutor()

    fun start() {
        val cmd = listOf(
            File(env.binDir, "proot").path,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", env.rootfs.path,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "/sys",
            "-w", "/root",
            "/usr/bin/env", "-i",
            "HOME=/root",
            "TERM=dumb",
            "LANG=C.UTF-8",
            "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "/bin/sh"
        )
        val pb = ProcessBuilder(cmd)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            put("PROOT_LOADER", File(env.binDir, "loader").path)
            put("PROOT_TMP_DIR", env.tmpDir.path)
            put("PROOT_NO_SECCOMP", "1")
            put("LD_LIBRARY_PATH", env.libDir.path)
        }
        val p = pb.start()
        proc = p

        Thread {
            val reader = p.inputStream.reader(Charsets.UTF_8)
            val buf = CharArray(4096)
            while (true) {
                val n = reader.read(buf)
                if (n < 0) break
                onOutput(String(buf, 0, n))
            }
        }.apply { isDaemon = true }.start()

        Thread {
            val code = p.waitFor()
            onOutput("\n[session ended: exit code $code]\n")
        }.apply { isDaemon = true }.start()
    }

    fun send(line: String) {
        val p = proc ?: return
        writer.execute {
            try {
                p.outputStream.write((line + "\n").toByteArray())
                p.outputStream.flush()
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        proc?.destroy()
        proc = null
    }
}
