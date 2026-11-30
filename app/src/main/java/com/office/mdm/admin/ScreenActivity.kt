package com.office.mdm.admin

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.T
import com.office.mdm.applySystemInsets
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.dp
import com.office.mdm.toJson
import com.office.mdm.toast
import kotlin.math.hypot
import kotlin.math.min

/** ดูหน้าจอเครื่องพนักงานแบบสด + แตะ/ปัด/กดปุ่มเพื่อควบคุม */
class ScreenActivity : AppCompatActivity() {

    private lateinit var iv: ImageView
    private lateinit var status: TextView
    @Volatile private var frame: Bitmap? = null

    private var downX = 0f
    private var downY = 0f
    private var downT = 0L

    private val listener: (Int, ByteArray) -> Unit = { t, b ->
        when (t) {
            T.JPEG -> {
                val bmp = BitmapFactory.decodeByteArray(b, 0, b.size)
                if (bmp != null) runOnUiThread {
                    frame = bmp
                    iv.setImageBitmap(bmp)
                    status.visibility = TextView.GONE
                }
            }
            T.JSON -> {
                val o = b.toJson()
                runOnUiThread {
                    when (o.optString("t")) {
                        "screen_wait" -> showStatus("รอผู้ใช้กด \"อนุญาต / เริ่มเลย\" บนเครื่องพนักงาน…")
                        "screen_denied" -> showStatus("ผู้ใช้ไม่อนุญาตให้แชร์หน้าจอ")
                        "screen_stopped" -> showStatus("การแชร์หน้าจอถูกหยุดบนเครื่องพนักงาน")
                        "err" -> toast(o.optString("msg"))
                    }
                }
            }
            AdminClient.DISCONNECTED -> runOnUiThread {
                toast("การเชื่อมต่อหลุด")
                finish()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val frameBox = FrameLayout(this)
        iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            gravity = Gravity.CENTER
            text = "กำลังเชื่อมต่อหน้าจอ…"
        }
        frameBox.addView(iv, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        frameBox.addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        root.addView(frameBox, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.button("◁") { key("back") }
        bar.button("○") { key("home") }
        bar.button("▢") { key("recents") }
        bar.button("🔔") { key("notifications") }
        bar.button("⌨") {
            askText("พิมพ์ข้อความ", "ข้อความจะถูกใส่ในช่องที่โฟกัสอยู่") { s ->
                if (s.isNotEmpty()) AdminClient.send("text", "s" to s)
            }
        }
        bar.button("⌫") { AdminClient.send("text", "s" to "\b") }
        root.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        setContentView(root)
        root.applySystemInsets(dp(2))

        iv.setOnTouchListener { _, e -> onTouch(e); true }
    }

    private fun key(k: String) = AdminClient.send("key", "k" to k)

    private fun showStatus(s: String) {
        status.text = s
        status.visibility = TextView.VISIBLE
    }

    /** แปลงพิกัดบน ImageView -> สัดส่วน 0..1 ของหน้าจอเครื่องพนักงาน */
    private fun norm(x: Float, y: Float): Pair<Double, Double>? {
        val b = frame ?: return null
        val s = min(iv.width.toFloat() / b.width, iv.height.toFloat() / b.height)
        val ox = (iv.width - b.width * s) / 2
        val oy = (iv.height - b.height * s) / 2
        val nx = ((x - ox) / (b.width * s)).toDouble()
        val ny = ((y - oy) / (b.height * s)).toDouble()
        return nx to ny
    }

    private fun onTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; downT = e.eventTime
            }
            MotionEvent.ACTION_UP -> {
                val a = norm(downX, downY) ?: return
                if (a.first !in 0.0..1.0 || a.second !in 0.0..1.0) return
                val dur = e.eventTime - downT
                if (hypot(e.x - downX, e.y - downY) < dp(12)) {
                    AdminClient.send(if (dur > 500) "long" else "tap", "x" to a.first, "y" to a.second)
                } else {
                    val b = norm(e.x, e.y) ?: return
                    AdminClient.send(
                        "swipe", "x1" to a.first, "y1" to a.second,
                        "x2" to b.first.coerceIn(0.0, 1.0), "y2" to b.second.coerceIn(0.0, 1.0),
                        "ms" to dur.coerceIn(100, 3000)
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!AdminClient.connected) { finish(); return }
        AdminClient.listeners.add(listener)
        AdminClient.send("screen_start")
    }

    override fun onStop() {
        AdminClient.send("screen_stop")
        AdminClient.listeners.remove(listener)
        super.onStop()
    }
}
