package com.office.mdm.lite

import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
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

    private var uiBuilt = false
    private var locked = false   // true = ต้องใส่รหัส IT ก่อนเข้าหน้าตั้งค่า

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ตั้งรหัสแล้ว → ต้องใส่รหัส IT ก่อนเข้าหน้าตั้งค่า (พนักงานเปิดเองไม่ได้)
        locked = Prefs.hasPassword(this)
        if (!locked) buildUi()   // ถ้า locked ปล่อยให้ onResume เป็นคนโชว์ด่าน
    }

    /** ด่านรหัสผ่านก่อนเข้าหน้าตั้งค่า */
    private fun showGate() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(40), px(24), px(24))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        root.addView(title("JRFB MDM Lite"))
        root.addView(label("🔒 ใส่รหัสผ่าน IT เพื่อเข้าหน้าตั้งค่า"))
        val pw = EditText(this).apply {
            hint = "รหัสผ่าน"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(pw)
        val msg = TextView(this).apply { textSize = 13f }
        root.addView(msg)
        root.addView(button("เข้า") {
            if (Prefs.checkPassword(this, pw.text.toString())) { locked = false; buildUi() }
            else { msg.text = "รหัสผ่านไม่ถูกต้อง"; pw.setText("") }
        })
        root.addView(button("ออก") { finish() })
    }

    private fun buildUi() {
        uiBuilt = true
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
        root.addView(button("ล้าง/เปลี่ยนรหัสผ่าน") {
            AlertDialog.Builder(this)
                .setMessage("ล้างรหัสผ่าน? (ตั้งใหม่ได้ทันที)\nหลังล้าง ใครก็เปิดหน้านี้ได้จนกว่าจะตั้งรหัสใหม่")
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
        root.addView(button("เปิดสิทธิ์ดูการใช้แอป (Usage access) *จำเป็นสำหรับล็อกแอป") {
            openUsageAccess()
        })
        root.addView(button("⬆️ ตรวจหาอัปเดต") { manualCheck() })

        autoCheckUpdate()
    }

    // ---- ตรวจหาอัปเดตจาก GitHub ----
    private var checkedThisRun = false

    private fun autoCheckUpdate() {
        if (checkedThisRun) return
        checkedThisRun = true
        Updater.check(this) { info ->
            runOnUiThread {
                if (info != null && info.tag.isNotEmpty() && info.tag != Prefs.skippedVersion(this)) {
                    promptUpdate(info, auto = true)
                }
            }
        }
    }

    private fun manualCheck() {
        toast("กำลังตรวจสอบ…")
        Updater.check(this) { info ->
            runOnUiThread {
                if (info == null) toast("ตรวจสอบไม่ได้ — เช็กการเชื่อมต่ออินเทอร์เน็ต")
                else promptUpdate(info, auto = false)
            }
        }
    }

    private fun promptUpdate(info: Updater.Info, auto: Boolean) {
        val b = AlertDialog.Builder(this)
            .setTitle("เวอร์ชันล่าสุด: ${info.tag}")
            .setMessage(
                if (auto) "มีเวอร์ชันใหม่บน GitHub\nดาวน์โหลดมาติดตั้งทับได้เลย (รหัส/ข้อมูลไม่หาย)"
                else "ดาวน์โหลดตัวล่าสุดมาติดตั้งทับ (รหัส/ข้อมูลไม่หาย)"
            )
            .setPositiveButton("ดาวน์โหลด") { _, _ -> openDownload(info) }
        if (auto) b.setNegativeButton("ภายหลัง") { _, _ -> Prefs.setSkippedVersion(this, info.tag) }
        else b.setNegativeButton("ปิด", null)
        b.show()
    }

    private fun openDownload(info: Updater.Info) {
        val url = info.apkUrl
        if (url == null) { openInBrowser(Updater.RELEASES); return }
        toast("กำลังดาวน์โหลด…")
        Thread {
            val dest = File(getExternalFilesDir(null), "jrfb-mdm-lite-update.apk")
            val ok = SecureDownload.download(this, url, dest) { p ->
                if (p % 25 == 0) runOnUiThread { toast("ดาวน์โหลด $p%") }
            }
            runOnUiThread {
                if (ok) installApk(dest)
                else {
                    toast("ดาวน์โหลดในแอปไม่สำเร็จ — ลองเปิดเบราว์เซอร์")
                    openInBrowser(url)
                }
            }
        }.start()
    }

    private fun installApk(f: File) {
        try {
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive")
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(i)
        } catch (e: Exception) {
            toast("เปิดตัวติดตั้งไม่ได้ (เปิด 'ไม่ทราบที่มา' ในตั้งค่า)")
        }
    }

    private fun openInBrowser(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (e: Exception) { toast("เปิดลิงก์ดาวน์โหลดไม่ได้") }
    }

    /** ตั้งแต่ Android 5.0 การล็อกแอปต้องเปิด "Usage access" ให้แอปนี้ก่อน */
    private fun hasUsageAccess(): Boolean {
        if (Build.VERSION.SDK_INT < 21) return true
        return try {
            val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= 29)
                ops.unsafeCheckOpNoThrow("android:get_usage_stats", Process.myUid(), packageName)
            else
                @Suppress("DEPRECATION")
                ops.checkOpNoThrow("android:get_usage_stats", Process.myUid(), packageName)
            mode == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) { false }
    }

    private fun openUsageAccess() {
        if (Build.VERSION.SDK_INT < 21) { toast("Android นี้ไม่ต้องตั้งค่านี้"); return }
        val i = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        // พยายามพาไปที่หน้าของแอปนี้โดยตรง (บางรุ่นรองรับ)
        runCatching { i.data = Uri.parse("package:$packageName") }
        try {
            startActivity(i)
            toast("เลือก 'JRFB MDM Lite' แล้วเปิดสวิตช์ Usage access")
        } catch (e: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        }
    }

    override fun onResume() {
        super.onResume()
        ensureService()                 // ให้บริการล็อกทำงานเสมอ แม้ยังไม่ผ่านด่านรหัส
        if (locked) showGate()          // กลับเข้าแอพใหม่ → ถามรหัสทุกครั้ง
        else if (uiBuilt) showInfo()    // อัปเดตข้อมูลเฉพาะเมื่อเข้าหน้าตั้งค่าแล้ว
    }

    override fun onStop() {
        super.onStop()
        // ออกจากแอพ/สลับไปแอพอื่น → ครั้งหน้าต้องใส่รหัสใหม่
        if (Prefs.hasPassword(this)) locked = true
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
            if (Build.VERSION.SDK_INT >= 21)
                append("Usage access (ล็อกแอป): ${if (hasUsageAccess()) "✅ เปิดแล้ว" else "⚠️ ยังไม่เปิด — ล็อกแอปจะไม่ทำงาน"}\n")
            append("แอปที่ล็อก: ${Prefs.lockedApps(this@MainActivity).size} แอป")
        }
    }

    private fun size(b: Long): String {
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return String.format(Locale.US, "%.1f %s", v, u[i])
    }

    private fun ip(): String {
        // 1) ดึงจาก Wi-Fi โดยตรง — เชื่อถือได้บนเครื่องเก่า (Android 5.1)
        try {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val ipInt = wifi?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return String.format(
                    Locale.US, "%d.%d.%d.%d",
                    ipInt and 0xff, (ipInt shr 8) and 0xff, (ipInt shr 16) and 0xff, (ipInt shr 24) and 0xff
                )
            }
        } catch (e: Exception) { /* ลองวิธีถัดไป */ }
        // 2) fallback: ไล่ network interface (ไม่พึ่ง isUp ที่มักเหวี่ยงบนเครื่องเก่า)
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                for (addr in ni.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val h = addr.hostAddress ?: continue
                        if (!h.startsWith("169.254")) return h   // ข้าม link-local
                    }
                }
            }
        } catch (e: Exception) { /* ไม่มี */ }
        return "-"
    }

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
