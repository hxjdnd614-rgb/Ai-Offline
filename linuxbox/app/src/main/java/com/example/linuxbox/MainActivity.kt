package com.example.linuxbox

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var env: LinuxEnv
    private lateinit var out: TextView
    private lateinit var scroll: ScrollView
    private lateinit var input: EditText
    private var shell: LinuxShell? = null
    private val ansi = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        env = LinuxEnv(this)
        buildUi()
        if (env.isInstalled()) startShell() else firstRun()
    }

    override fun onDestroy() {
        shell?.stop()
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        out = TextView(this).apply {
            setTextColor(Color.rgb(220, 255, 220))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(out) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, action: () -> Unit) {
            buttons.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        btn("Desktop") {
            if (env.isInstalled()) {
                startActivity(Intent(this@MainActivity, DesktopActivity::class.java))
            } else {
                append("Wait for the install to finish first.\n")
            }
        }
        btn("Restart") { startShell() }
        btn("Clear") { out.text = "" }
        btn("Reinstall") { firstRun() }
        root.addView(buttons, LinearLayout.LayoutParams(-1, -2))

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        input = EditText(this).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
            hint = "command..."
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                ) {
                    sendLine(); true
                } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(Button(this).apply {
            text = "Send"
            setOnClickListener { sendLine() }
        }, LinearLayout.LayoutParams(-2, -2))
        root.addView(row, LinearLayout.LayoutParams(-1, -2))

        setContentView(root)
    }

    private fun append(s: String) {
        runOnUiThread {
            out.append(ansi.replace(s, "").replace("\r", ""))
            if (out.length() > 120_000) {
                out.text = out.text.subSequence(out.length() - 80_000, out.length())
            }
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun sendLine() {
        val line = input.text.toString()
        input.setText("")
        append("$ $line\n")
        shell?.send(line)
    }

    private fun firstRun() {
        shell?.stop()
        shell = null
        append("First run: installing Linux...\n")
        thread {
            try {
                env.install { append(it + "\n") }
                runOnUiThread { startShell() }
            } catch (t: Throwable) {
                append("ERROR: $t\n${t.stackTraceToString().take(1500)}\n")
            }
        }
    }

    private fun startShell() {
        shell?.stop()
        val s = LinuxShell(env) { append(it) }
        shell = s
        try {
            s.start()
            s.send("echo; uname -m; head -n 2 /etc/os-release; echo; echo 'Try: apk update && apk add python3'")
        } catch (t: Throwable) {
            append("ERROR starting shell: $t\n")
        }
    }
}
