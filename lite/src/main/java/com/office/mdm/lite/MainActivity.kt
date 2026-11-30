package com.office.mdm.lite

import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

/** หน้าหลักของ JRFB MDM Lite (Android 4): ตั้งรหัส, เลือกแอปล็อก, ล็อกจอ, ดูข้อมูลเครื่อง */
class MainActivity : Activity() {

    private val admin by lazy { ComponentName(this, AdminReceiver::class.java) }
    private val dpm by lazy { getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager }
    private lateinit var info: TextView
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
        }
        setContentView(ScrollView(this).apply { addView(root) })

        root.addView(title("JRFB MDM Lite"))
        root.addView(label("สำหรับ Android 4 — ล็อกแอป / ล็อกจอ / ดูข้อมูลเครื่อง"))
        info = label("")
        root.addView(info)

        root.addView(label("\nรหัสผ่าน (อย่างน้อย 4 ตัว)"))
        val pw = EditText(this).apply {
            hint = if (Prefs.hasPassword(this@MainActivity)) "เว้นว่าง = ใช้รหัสเดิม" else "ตั้งรหัสผ่าน"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(pw)
        root.addView(button("บันทึกรหัสผ่าน") {
            val p = pw.text.toString().trim()
            if (p.isNotEmpty()) {
                if (p.length < 4) { toast("รหัสผ่านต้องอย่างน้อย 4 ตัว"); return@button }
                Prefs.setPassword(this, p); pw.setText(""); toast("บันทึกแล้ว")
                ensureService()
            }
        })
        root.addView(button("ลืมรหัสผ่าน / รีเซ็ต") {
            AlertDialog.Builder(this)
                .setMessage("ล้างรหัสผ่าน? (ตั้งใหม่ได้ทันที)")
                .setPositiveButton("ล้าง") { _, _ -> Prefs.setPassword(this, ""); toast("ล้างแล้ว") }
                .setNegativeButton("ยกเลิก", null).show()
        })

        root.addView(label("\nฟังก์ชัน"))
        root.addView(button("🔐 เลือกแอปที่จะล็อก") {
            if (!Prefs.hasPassword(this)) { toast("ตั้งรหัสผ่านก่อน"); return@button }
            startActivity(Intent(this, AppPickerActivity::class.java))
        })
        root.addView(button("🔒 ล็อกหน้าจอตอนนี้") {
            if (dpm.isAdminActive(admin)) dpm.lockNow() else enableAdmin()
        })
        root.addView(button("เปิดสิทธิ์ล็อกจอ (Device Admin)") { enableAdmin() })
    }

    override fun onResume() {
        super.onResume()
        showInfo()
        ensureService()
    }

    private fun ensureService() {
        if (Prefs.hasPassword(this) && Prefs.lockedApps(this).isNotEmpty()) {
            try { LockService.start(this) } catch (e: Exception) {}
        }
    }

    private fun enableAdmin() {
        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        i.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
        i.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "ให้ JRFB MDM Lite ล็อกหน้าจอได้")
        startActivity(i)
    }

    @Suppress("DEPRECATION")
    private fun showInfo() {
        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0) level * 100 / scale else -1
        val st = StatFs(Environment.getExternalStorageDirectory().path)
        val bs = st.blockSize.toLong()
        val total = bs * st.blockCount
        val free = bs * st.availableBlocks
        info.text = buildString {
            append("รุ่น: ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}\n")
            append("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n")
            append("แบตเตอรี่: $pct%\n")
            append("พื้นที่ว่าง: ${size(free)} / ${size(total)}\n")
            append("IP: ${ip()}\n")
            append("ล็อกจอ: ${if (dpm.isAdminActive(admin)) "พร้อม" else "ยังไม่เปิดสิทธิ์"}\n")
            append("แอปที่ล็อก: ${Prefs.lockedApps(this@MainActivity).size} แอป")
        }
    }

    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return String.format(Locale.US, "%.1f %s", v, u[i])
    }

    private fun ip(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull()?.hostAddress ?: "-"
    } catch (e: Exception) { "-" }

    // ---- ui helpers ----
    private fun title(s: String) = TextView(this).apply { text = s; textSize = 22f }
    private fun label(s: String) = TextView(this).apply { text = s; textSize = 14f }
    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener { onClick() }
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
