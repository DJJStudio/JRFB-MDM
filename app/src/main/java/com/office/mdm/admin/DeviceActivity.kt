package com.office.mdm.admin

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.T
import com.office.mdm.button
import com.office.mdm.fmtSize
import com.office.mdm.row
import com.office.mdm.screen
import com.office.mdm.text
import com.office.mdm.toJson
import com.office.mdm.toast

/** เมนูของเครื่องพนักงานที่เชื่อมต่ออยู่ */
class DeviceActivity : AppCompatActivity() {

    private lateinit var infoView: TextView
    private var root = "/storage/emulated/0"

    private val listener: (Int, ByteArray) -> Unit = { t, b ->
        runOnUiThread {
            when (t) {
                AdminClient.DISCONNECTED -> {
                    toast("การเชื่อมต่อหลุด")
                    finish()
                }
                T.JSON -> {
                    val o = b.toJson()
                    when (o.optString("t")) {
                        "info" -> {
                            root = o.optString("root", root)
                            infoView.text = buildString {
                                append("รุ่น: ${o.optString("model")}  (Android ${o.optString("android")})\n")
                                append("IP: ${o.optString("ip")}\n")
                                append("แบตเตอรี่: ${o.optInt("battery")}%${if (o.optBoolean("charging")) " ⚡ชาร์จอยู่" else ""}\n")
                                append("พื้นที่ว่าง: ${fmtSize(o.optLong("free"))} / ${fmtSize(o.optLong("total"))}\n")
                                append("\n")
                                append(flag(o.optBoolean("a11y"), "ควบคุมระยะไกล (Accessibility)"))
                                append(flag(o.optBoolean("files"), "เข้าถึงไฟล์"))
                                append(flag(o.optBoolean("admin"), "ล็อกหน้าจอ (Device Admin)"))
                                append(flag(o.optBoolean("screen"), "อนุญาตแชร์หน้าจอแล้ว"))
                                if (o.optBoolean("owner")) append("🛡 Device Owner\n")
                            }
                        }
                        "ok" -> when (o.optString("op")) {
                            "lock" -> toast("ล็อกหน้าจอแล้ว")
                            "reboot" -> toast("กำลังรีบูตเครื่อง…")
                        }
                        "err" -> toast(o.optString("msg"))
                    }
                }
            }
        }
    }

    private fun flag(ok: Boolean, s: String) = (if (ok) "✅ " else "⚠️ ") + s + "\n"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen {
            text("📱 ${intent.getStringExtra("name") ?: AdminClient.deviceName}", 22f, true)
            text(AdminClient.host, 13f)
            infoView = text("กำลังโหลดข้อมูล…")
            button("🖥  ดูหน้าจอ / ควบคุมระยะไกล") {
                startActivity(Intent(this@DeviceActivity, ScreenActivity::class.java))
            }
            button("📁  จัดการไฟล์") {
                startActivity(Intent(this@DeviceActivity, FilesActivity::class.java).putExtra("root", root))
            }
            row {
                button("🔒 ล็อกจอ") {
                    AlertDialog.Builder(this@DeviceActivity)
                        .setMessage("ล็อกหน้าจอเครื่องนี้?")
                        .setPositiveButton("ล็อก") { _, _ -> AdminClient.send("lock") }
                        .setNegativeButton("ยกเลิก", null).show()
                }
                button("🔓 ปลดล็อก") { AdminClient.send("unlock") }
                button("🔄 รีเฟรช") { AdminClient.send("info") }
            }
            button("♻ รีบูตเครื่อง") {
                AlertDialog.Builder(this@DeviceActivity)
                    .setMessage("รีบูตเครื่องนี้?\n(Device Owner = รีบูตตรงๆ, ไม่ใช่ = ใช้ Accessibility กดเมนูเพาเวอร์ให้)")
                    .setPositiveButton("รีบูต") { _, _ -> AdminClient.send("reboot") }
                    .setNegativeButton("ยกเลิก", null).show()
            }
            button("ตัดการเชื่อมต่อ") {
                AdminClient.disconnect()
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!AdminClient.connected) { finish(); return }
        AdminClient.listeners.add(listener)
        AdminClient.send("info")
    }

    override fun onStop() {
        AdminClient.listeners.remove(listener)
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) AdminClient.disconnect()
        super.onDestroy()
    }
}
