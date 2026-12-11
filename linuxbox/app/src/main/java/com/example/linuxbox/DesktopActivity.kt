package com.example.linuxbox

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Starts a VNC server (Xvnc) + a light window manager (Openbox) inside the Linux,
 * and shows that desktop inside the app.
 */
class DesktopActivity : Activity() {
    private lateinit var env: LinuxEnv
    private lateinit var view: VncView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var kbd: EditText
    private lateinit var ctrlBtn: Button

    private var shell: LinuxShell? = null
    private var vnc: VncClient? = null
    private var ctrl = false
    private var clearing = false

    @Volatile
    private var pkgsLatch: CountDownLatch? = null
    private val tail = StringBuilder()
    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        env = LinuxEnv(this)
        buildUi()
        startDesktop()
    }

    override fun onDestroy() {
        vnc?.close()
        shell?.stop()
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- UI

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        val stage = FrameLayout(this)
        view = VncView(this)
        stage.addView(view, FrameLayout.LayoutParams(-1, -1))

        logView = TextView(this).apply {
            setTextColor(Color.rgb(220, 255, 220))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        logScroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(logView)
        }
        stage.addView(logScroll, FrameLayout.LayoutParams(-1, -1))

        kbd = EditText(this).apply {
            alpha = 0.01f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (clearing || s == null || s.isEmpty()) return
                    val text = s.toString()
                    clearing = true
                    s.clear()
                    clearing = false
                    typeText(text)
                }
            })
            setOnKeyListener { _, keyCode, ev ->
                val ks = keysymFor(keyCode)
                if (ks != null) {
                    if (ev.action == KeyEvent.ACTION_DOWN) pressKey(ks)
                    true
                } else false
            }
        }
        stage.addView(kbd, FrameLayout.LayoutParams(dp(2), dp(2)))
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun tbtn(label: String, action: () -> Unit): Button {
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                minWidth = dp(56)
                minimumWidth = dp(56)
                setOnClickListener { action() }
            }
            bar.addView(b, LinearLayout.LayoutParams(-2, dp(44)))
            return b
        }
        tbtn("Terminal") { shellCmd("DISPLAY=:1 xterm -fa Monospace -fs 12 &") }
        tbtn("Files") { shellCmd("DISPLAY=:1 pcmanfm &") }
        tbtn("Editor") { shellCmd("DISPLAY=:1 mousepad &") }
        tbtn("Menu") { rightClickCenter() }
        tbtn("Keyboard") { showKeyboard() }
        tbtn("Esc") { pressKey(0xFF1B) }
        tbtn("Tab") { pressKey(0xFF09) }
        ctrlBtn = tbtn("Ctrl") {
            ctrl = !ctrl
            ctrlBtn.alpha = if (ctrl) 0.5f else 1f
        }
        tbtn("Log") {
            logScroll.visibility = if (logScroll.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        tbtn("Exit") { finish() }

        root.addView(HorizontalScrollView(this).apply { addView(bar) }, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun log(s: String) {
        runOnUiThread {
            logView.append(ansi.replace(s, "").replace("\r", ""))
            if (logView.length() > 60_000) {
                logView.text = logView.text.subSequence(logView.length() - 40_000, logView.length())
            }
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // ---------------------------------------------------------------- input

    private fun shellCmd(cmd: String) {
        shell?.send(cmd)
    }

    private fun rightClickCenter() {
        val c = vnc ?: return
        c.pointer(4, c.width / 2, c.height / 2)
        c.pointer(0, c.width / 2, c.height / 2)
    }

    private fun showKeyboard() {
        kbd.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(kbd, InputMethodManager.SHOW_FORCED)
    }

    private fun keysymFor(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> 0xFF08
        KeyEvent.KEYCODE_ENTER -> 0xFF0D
        KeyEvent.KEYCODE_TAB -> 0xFF09
        KeyEvent.KEYCODE_ESCAPE -> 0xFF1B
        KeyEvent.KEYCODE_FORWARD_DEL -> 0xFFFF
        KeyEvent.KEYCODE_DPAD_LEFT -> 0xFF51
        KeyEvent.KEYCODE_DPAD_UP -> 0xFF52
        KeyEvent.KEYCODE_DPAD_RIGHT -> 0xFF53
        KeyEvent.KEYCODE_DPAD_DOWN -> 0xFF54
        KeyEvent.KEYCODE_MOVE_HOME -> 0xFF50
        KeyEvent.KEYCODE_MOVE_END -> 0xFF57
        else -> null
    }

    private fun typeText(text: String) {
        for (cp in text.codePoints().toArray()) {
            val ks = when {
                cp == 10 -> 0xFF0D
                cp in 0x20..0x7E -> cp
                cp in 0xA0..0xFF -> cp
                else -> 0x01000000 + cp
            }
            pressKey(ks)
        }
    }

    private fun pressKey(keysym: Int) {
        val c = vnc ?: return
        val withCtrl = ctrl
        if (withCtrl) c.key(true, 0xFFE3)
        c.key(true, keysym)
        c.key(false, keysym)
        if (withCtrl) {
            c.key(false, 0xFFE3)
            ctrl = false
            runOnUiThread { ctrlBtn.alpha = 1f }
        }
    }

    // ---------------------------------------------------------------- desktop startup

    private fun readTail(path: String, max: Int = 1500): String {
        val f = File(env.rootfs, path)
        if (!f.exists()) return "(no $path)"
        val t = f.readText()
        return if (t.length > max) t.substring(t.length - max) else t
    }

    private fun startDesktop() {
        if (!env.isInstalled()) {
            log("Linux is not installed yet. Go back and wait for the first-run install to finish.\n")
            return
        }
        thread {
            try {
                val s = LinuxShell(env) { text ->
                    log(text)
                    tail.append(text)
                    if (tail.contains("__PKGS_DONE__")) {
                        tail.setLength(0)
                        pkgsLatch?.countDown()
                    } else if (tail.length > 200) {
                        tail.delete(0, tail.length - 100)
                    }
                }
                shell = s
                s.start()

                val marker = File(env.rootfs, "root/.desktop-installed")
                if (!marker.exists()) {
                    log("Installing desktop packages (first time only, needs internet, a few minutes)...\n")
                    val latch = CountDownLatch(1)
                    pkgsLatch = latch
                    s.send(
                        "apk add --no-cache tigervnc openbox xterm xkbcomp xkeyboard-config " +
                            "font-misc-misc font-cursor-misc font-dejavu xsetroot"
                    )
                    s.send("for p in tint2 pcmanfm mousepad; do apk add --no-cache \$p; done")
                    s.send("echo __PKGS_DONE__")
                    if (!latch.await(40, TimeUnit.MINUTES)) {
                        log("\nTimed out while installing packages.\n")
                        return@thread
                    }
                    if (!File(env.rootfs, "usr/bin/Xvnc").exists()) {
                        log("\nERROR: Xvnc was not installed. Check the messages above (internet?).\n")
                        return@thread
                    }
                    marker.writeText("ok")
                }

                writeDesktopFiles()
                log("\nStarting the desktop...\n")
                s.send("sh /root/start-desktop.sh > /tmp/desktop.log 2>&1 &")

                val client = VncClient(
                    "127.0.0.1", 5901,
                    onFrame = { view.postInvalidate() },
                    onClosed = { reason ->
                        log("\nDisconnected: $reason\n")
                        runOnUiThread { logScroll.visibility = View.VISIBLE }
                    }
                )
                val err = client.connect(60_000)
                if (err != null) {
                    log("\nCould not connect to the desktop: $err\n")
                    log("--- xvnc.log ---\n" + readTail("tmp/xvnc.log") + "\n")
                    log("--- desktop.log ---\n" + readTail("tmp/desktop.log") + "\n")
                    client.close()
                    return@thread
                }
                vnc = client
                runOnUiThread {
                    view.client = client
                    logScroll.visibility = View.GONE
                    view.invalidate()
                }
            } catch (t: Throwable) {
                log("\nERROR: $t\n${t.stackTraceToString().take(1200)}\n")
            }
        }
    }

    private fun writeDesktopFiles() {
        val root = File(env.rootfs, "root")
        File(root, ".config/openbox").mkdirs()

        File(root, "start-desktop.sh").writeText(
            """#!/bin/sh
export DISPLAY=:1
export HOME=/root
export XDG_RUNTIME_DIR=/tmp
export NO_AT_BRIDGE=1
export LIBGL_ALWAYS_SOFTWARE=1
rm -f /tmp/.X1-lock /tmp/.X11-unix/X1
mkdir -p /tmp/.X11-unix
chmod 1777 /tmp/.X11-unix
Xvnc :1 -geometry 1024x576 -depth 24 -SecurityTypes None -localhost -AlwaysShared > /tmp/xvnc.log 2>&1 &
timeout 40 sh -c 'until [ -e /tmp/.X11-unix/X1 ]; do sleep 1; done'
sleep 1
xsetroot -solid "#2e3440"
openbox > /tmp/openbox.log 2>&1 &
sleep 1
tint2 > /tmp/tint2.log 2>&1 &
wait
"""
        )

        File(root, ".config/openbox/menu.xml").writeText(
            """<?xml version="1.0" encoding="UTF-8"?>
<openbox_menu xmlns="http://openbox.org/3.4/menu">
  <menu id="root-menu" label="Menu">
    <item label="Terminal"><action name="Execute"><command>xterm -fa Monospace -fs 12</command></action></item>
    <item label="Files"><action name="Execute"><command>pcmanfm</command></action></item>
    <item label="Text editor"><action name="Execute"><command>mousepad</command></action></item>
    <separator />
    <item label="Reconfigure"><action name="Reconfigure" /></item>
  </menu>
</openbox_menu>
"""
        )
    }
}
