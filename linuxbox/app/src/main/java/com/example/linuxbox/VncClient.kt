package com.example.linuxbox

import android.graphics.Bitmap
import android.graphics.Canvas
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * Minimal VNC (RFB 3.8) client. No authentication, 32-bit colour,
 * Raw + CopyRect encodings. Enough to show the Xvnc desktop running inside the Linux.
 */
class VncClient(
    private val host: String,
    private val port: Int,
    private val onFrame: () -> Unit,
    private val onClosed: (String) -> Unit
) {
    val lock = Any()

    @Volatile
    var bitmap: Bitmap? = null

    @Volatile
    var width = 0
        private set

    @Volatile
    var height = 0
        private set

    private var socket: Socket? = null
    private var inp: DataInputStream? = null
    private var out: DataOutputStream? = null

    @Volatile
    private var running = false
    private val sender = Executors.newSingleThreadExecutor()

    /** Keeps trying to connect until timeoutMs passes. Returns null on success, otherwise the last error. */
    fun connect(timeoutMs: Long): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastError = "could not connect"
        while (System.currentTimeMillis() < deadline) {
            try {
                val s = Socket()
                s.connect(InetSocketAddress(host, port), 2000)
                s.soTimeout = 20000
                s.tcpNoDelay = true
                socket = s
                inp = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 16))
                out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                handshake()
                s.soTimeout = 0
                running = true
                Thread { loop() }.apply { isDaemon = true }.start()
                return null
            } catch (e: Exception) {
                lastError = e.toString()
                try { socket?.close() } catch (_: Exception) {}
                try { Thread.sleep(1500) } catch (_: InterruptedException) {}
            }
        }
        return lastError
    }

    private fun handshake() {
        val i = inp!!
        val o = out!!

        i.readFully(ByteArray(12)) // server version
        o.write("RFB 003.008\n".toByteArray())
        o.flush()

        val n = i.readUnsignedByte()
        if (n == 0) {
            val len = i.readInt()
            val msg = ByteArray(len)
            i.readFully(msg)
            throw IOException("server refused: " + String(msg))
        }
        val types = ByteArray(n)
        i.readFully(types)
        if (!types.contains(1.toByte())) {
            throw IOException("server wants a password (security types ${types.toList()})")
        }
        o.writeByte(1) // "None"
        o.flush()
        if (i.readInt() != 0) throw IOException("security check failed")

        o.writeByte(1) // ClientInit: shared
        o.flush()

        width = i.readUnsignedShort()
        height = i.readUnsignedShort()
        i.readFully(ByteArray(16)) // server pixel format
        val nameLen = i.readInt()
        i.readFully(ByteArray(nameLen))

        synchronized(lock) {
            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }

        // SetPixelFormat: 32 bpp, depth 24, little endian, true colour, RGB shifts 16/8/0
        o.writeByte(0)
        o.write(ByteArray(3))
        o.writeByte(32); o.writeByte(24); o.writeByte(0); o.writeByte(1)
        o.writeShort(255); o.writeShort(255); o.writeShort(255)
        o.writeByte(16); o.writeByte(8); o.writeByte(0)
        o.write(ByteArray(3))

        // SetEncodings: CopyRect, Raw, DesktopSize
        o.writeByte(2); o.writeByte(0); o.writeShort(3)
        o.writeInt(1); o.writeInt(0); o.writeInt(-223)

        // first full update request
        o.writeByte(3); o.writeByte(0)
        o.writeShort(0); o.writeShort(0); o.writeShort(width); o.writeShort(height)
        o.flush()
    }

    private fun loop() {
        val i = inp!!
        var buf = ByteArray(0)
        var ints = IntArray(0)
        val alpha = 0xFF000000.toInt()
        try {
            while (running) {
                when (val type = i.readUnsignedByte()) {
                    0 -> { // FramebufferUpdate
                        i.readUnsignedByte()
                        val rects = i.readUnsignedShort()
                        for (r in 0 until rects) {
                            val x = i.readUnsignedShort()
                            val y = i.readUnsignedShort()
                            val w = i.readUnsignedShort()
                            val h = i.readUnsignedShort()
                            when (val enc = i.readInt()) {
                                0 -> { // Raw
                                    val count = w * h
                                    val len = count * 4
                                    if (buf.size < len) buf = ByteArray(len)
                                    if (ints.size < count) ints = IntArray(count)
                                    i.readFully(buf, 0, len)
                                    ByteBuffer.wrap(buf, 0, len).order(ByteOrder.LITTLE_ENDIAN)
                                        .asIntBuffer().get(ints, 0, count)
                                    for (p in 0 until count) ints[p] = ints[p] or alpha
                                    synchronized(lock) {
                                        bitmap?.setPixels(ints, 0, w, x, y, w, h)
                                    }
                                }
                                1 -> { // CopyRect
                                    val sx = i.readUnsignedShort()
                                    val sy = i.readUnsignedShort()
                                    synchronized(lock) {
                                        val bmp = bitmap
                                        if (bmp != null) {
                                            val piece = Bitmap.createBitmap(bmp, sx, sy, w, h)
                                            Canvas(bmp).drawBitmap(piece, x.toFloat(), y.toFloat(), null)
                                        }
                                    }
                                }
                                -223 -> { // DesktopSize
                                    synchronized(lock) {
                                        width = w
                                        height = h
                                        bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                    }
                                }
                                else -> throw IOException("unsupported encoding $enc")
                            }
                        }
                        onFrame()
                        requestUpdate(true)
                    }
                    1 -> { // SetColourMapEntries
                        i.readUnsignedByte()
                        i.readUnsignedShort()
                        val n = i.readUnsignedShort()
                        skip(i, n * 6)
                    }
                    2 -> { /* Bell */ }
                    3 -> { // ServerCutText
                        skip(i, 3)
                        skip(i, i.readInt())
                    }
                    else -> throw IOException("unknown server message $type")
                }
            }
        } catch (e: Exception) {
            if (running) {
                running = false
                onClosed(e.toString())
            }
        }
    }

    private fun skip(i: DataInputStream, n: Int) {
        var left = n
        val tmp = ByteArray(4096)
        while (left > 0) {
            val c = minOf(left, tmp.size)
            i.readFully(tmp, 0, c)
            left -= c
        }
    }

    private fun send(block: (DataOutputStream) -> Unit) {
        sender.execute {
            try {
                val o = out ?: return@execute
                synchronized(o) {
                    block(o)
                    o.flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun requestUpdate(incremental: Boolean) {
        val w = width
        val h = height
        send {
            it.writeByte(3)
            it.writeByte(if (incremental) 1 else 0)
            it.writeShort(0); it.writeShort(0); it.writeShort(w); it.writeShort(h)
        }
    }

    /** Button mask: 1 = left, 2 = middle, 4 = right, 8 = wheel up, 16 = wheel down. */
    fun pointer(mask: Int, x: Int, y: Int) {
        send {
            it.writeByte(5)
            it.writeByte(mask)
            it.writeShort(x)
            it.writeShort(y)
        }
    }

    fun key(down: Boolean, keysym: Int) {
        send {
            it.writeByte(4)
            it.writeByte(if (down) 1 else 0)
            it.writeShort(0)
            it.writeInt(keysym)
        }
    }

    fun close() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        sender.shutdownNow()
    }
}
