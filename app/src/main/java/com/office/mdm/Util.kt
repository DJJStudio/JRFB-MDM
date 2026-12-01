package com.office.mdm

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.text.InputType
import android.util.DisplayMetrics
import android.view.Display
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
fun Context.toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

/** ขนาดหน้าจอจริง (pixel) + dpi ใช้ได้ทั้งจาก Activity และ Service */
@Suppress("DEPRECATION")
fun realMetrics(c: Context): DisplayMetrics {
    val d = c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    val m = DisplayMetrics()
    d.getRealMetrics(m)
    return m
}

fun localIp(): String = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .firstOrNull()?.hostAddress
}.getOrNull() ?: "-"

fun fmtSize(b: Long): String {
    if (b < 1024) return "$b B"
    val u = arrayOf("KB", "MB", "GB", "TB")
    var v = b / 1024.0
    var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return String.format(Locale.US, "%.1f %s", v, u[i])
}

// ---------- UI helpers (สร้างหน้าจอด้วยโค้ด) ----------

fun View.applySystemInsets(extra: Int = 0) {
    ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        // เว้นที่ด้านล่างให้พ้นคีย์บอร์ด (เลือกค่ามากกว่า ระหว่าง system bar กับ IME)
        v.setPadding(bars.left + extra, bars.top + extra, bars.right + extra, maxOf(bars.bottom, ime) + extra)
        // คีย์บอร์ดเด้ง → เลื่อนช่องที่กำลังพิมพ์ขึ้นมาเหนือคีย์บอร์ด
        // (บน edge-to-edge/targetSdk ใหม่ หน้าต่างไม่หด adjustResize เลยไม่เลื่อนให้ ต้องคำนวณเอง)
        if (ime > 0 && v is ScrollView) {
            val sv = v
            sv.post {
                val f = sv.findFocus() ?: return@post
                val r = android.graphics.Rect(0, 0, f.width, f.height)
                sv.offsetDescendantRectToMyCoords(f, r)      // r = ตำแหน่งช่องในเนื้อหา
                val margin = f.context.dp(16)
                val visibleH = sv.height - sv.paddingBottom   // พื้นที่เหนือคีย์บอร์ด
                if (r.bottom + margin > sv.scrollY + visibleH) {
                    sv.smoothScrollTo(0, r.bottom + margin - visibleH)
                }
            }
        }
        insets
    }
}

fun Activity.screen(build: LinearLayout.() -> Unit): LinearLayout {
    val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    root.build()
    val sv = ScrollView(this).apply {
        isFillViewport = true
        // สำคัญ: ให้ root สูงตามเนื้อหา (WRAP_CONTENT) ไม่งั้น ScrollView ใส่ MATCH_PARENT ให้
        // ทำให้เนื้อหาถูกบีบเท่าจอและเลื่อนไม่ได้
        addView(root, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }
    setContentView(sv)
    sv.applySystemInsets(dp(16))
    return root
}

fun LinearLayout.addChild(v: View): View {
    val lp = if (orientation == LinearLayout.HORIZONTAL)
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
    else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    lp.topMargin = context.dp(4)
    addView(v, lp)
    return v
}

fun LinearLayout.text(s: String, size: Float = 15f, bold: Boolean = false): TextView =
    TextView(context).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }.also { addChild(it) }

fun LinearLayout.button(s: String, onClick: () -> Unit): Button =
    Button(context).apply {
        text = s
        isAllCaps = false
        setOnClickListener { onClick() }
    }.also { addChild(it) }

fun LinearLayout.input(hint: String, value: String = "", type: Int = InputType.TYPE_CLASS_TEXT): EditText =
    EditText(context).apply {
        this.hint = hint
        inputType = type
        isSingleLine = true
        setText(value)
    }.also { addChild(it) }

fun LinearLayout.row(build: LinearLayout.() -> Unit): LinearLayout =
    LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        build()
    }.also { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }

fun LinearLayout.vbox(): LinearLayout =
    LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }.also { addChild(it) }

fun Activity.askText(
    title: String, hint: String, value: String = "",
    type: Int = InputType.TYPE_CLASS_TEXT, onOk: (String) -> Unit
) {
    val et = EditText(this).apply {
        this.hint = hint
        inputType = type
        setText(value)
    }
    val box = FrameLayout(this).apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(et)
    }
    AlertDialog.Builder(this)
        .setTitle(title)
        .setView(box)
        .setPositiveButton("ตกลง") { _, _ -> onOk(et.text.toString()) }
        .setNegativeButton("ยกเลิก", null)
        .show()
}

const val PIN_INPUT = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
const val PW_INPUT = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
