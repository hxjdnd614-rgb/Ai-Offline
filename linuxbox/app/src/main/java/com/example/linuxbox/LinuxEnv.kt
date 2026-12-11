package com.example.linuxbox

import android.content.Context
import android.system.Os
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Installs the bundled Linux (Alpine root filesystem + proot) into the app's private folder.
 * Assets are prepared at build time by scripts/fetch_assets.py.
 */
class LinuxEnv(private val ctx: Context) {
    val binDir = File(ctx.filesDir, "bin")
    val libDir = File(ctx.filesDir, "lib")
    val rootfs = File(ctx.filesDir, "rootfs")
    val tmpDir = File(ctx.cacheDir, "proot-tmp")
    private val marker = File(ctx.filesDir, ".installed")

    fun isInstalled(): Boolean = marker.exists() && File(binDir, "proot").exists()

    fun install(log: (String) -> Unit) {
        marker.delete()

        val tools = ctx.assets.list("bin")?.toList() ?: emptyList()
        val hasRootfs = ctx.assets.list("")?.contains("rootfs.tar.gz") == true
        if (!tools.contains("proot") || !hasRootfs) {
            throw IllegalStateException(
                "This APK was built without the Linux files " +
                    "(bin/proot found: ${tools.contains("proot")}, rootfs.tar.gz found: $hasRootfs). " +
                    "Build it with the GitHub Actions workflow, or run scripts/fetch_assets.py before building."
            )
        }

        log("Copying tools...")
        copyAssets("bin", binDir)
        copyAssets("lib", libDir)
        tmpDir.mkdirs()

        log("Extracting Linux (Alpine). Please wait, this can take a minute...")
        safeDelete(rootfs)
        rootfs.mkdirs()
        ctx.assets.open("rootfs.tar.gz").use { extractTarGz(it, rootfs, log) }

        File(rootfs, "etc").mkdirs()
        File(rootfs, "root").mkdirs()
        File(rootfs, "tmp").mkdirs()
        File(rootfs, "etc/resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
        File(rootfs, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost\n")

        marker.writeText("ok")
        log("Installed.\n")
    }

    private fun copyAssets(name: String, dest: File) {
        dest.mkdirs()
        for (f in ctx.assets.list(name) ?: emptyArray()) {
            val out = File(dest, f)
            ctx.assets.open("$name/$f").use { input ->
                out.outputStream().use { input.copyTo(it) }
            }
            out.setReadable(true, false)
            out.setExecutable(true, false)
        }
    }

    private fun extractTarGz(input: InputStream, dest: File, log: (String) -> Unit) {
        val destPath: Path = dest.absoluteFile.toPath().normalize()
        var count = 0
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(input))).use { tar ->
            while (true) {
                val e: TarArchiveEntry = tar.nextEntry ?: break
                val out = File(dest, e.name)
                val outPath = out.absoluteFile.toPath().normalize()
                if (!outPath.startsWith(destPath)) continue // path traversal guard

                when {
                    e.isDirectory -> {
                        out.mkdirs()
                        chmod(out, (e.mode and 0xFFF) or 0x1C0)
                    }
                    e.isSymbolicLink -> {
                        out.parentFile?.mkdirs()
                        try { Files.deleteIfExists(outPath) } catch (_: IOException) {}
                        Os.symlink(e.linkName, out.path)
                    }
                    e.isLink -> {
                        out.parentFile?.mkdirs()
                        val src = File(dest, e.linkName)
                        if (src.exists()) {
                            src.copyTo(out, overwrite = true)
                            chmod(out, (e.mode and 0xFFF) or 0x180)
                        }
                    }
                    e.isFile -> {
                        out.parentFile?.mkdirs()
                        out.outputStream().use { tar.copyTo(it) }
                        chmod(out, (e.mode and 0xFFF) or 0x180)
                    }
                    else -> { /* devices, fifos: skipped */ }
                }
                count++
                if (count % 500 == 0) log("  $count files...")
            }
        }
        log("  $count entries extracted.")
    }

    private fun chmod(f: File, mode: Int) {
        try { Os.chmod(f.path, mode) } catch (_: Exception) {}
    }

    /** Deletes a folder without following symlinks (the rootfs has absolute symlinks). */
    private fun safeDelete(dir: File) {
        val p = dir.toPath()
        if (!Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        Files.walkFileTree(p, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file); return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(d: Path, exc: IOException?): FileVisitResult {
                Files.delete(d); return FileVisitResult.CONTINUE
            }
        })
    }
}
