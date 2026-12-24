package com.office.mdm.admin

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.Prefs
import com.office.mdm.T
import org.json.JSONArray
import org.json.JSONObject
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
                                append("JRFB MDM: ${o.optString("ver").ifEmpty { "1.6.17 หรือเก่ากว่า" }}\n")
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
                        "config" -> {
                            waiting = ""
                            // เก็บ PIN ของเครื่องต้นแบบไว้ด้วย — ถ้าวางพร้อมรหัส Admin จะจำ PIN ใหม่ของเครื่องปลายทางได้
                            o.put("src_host", AdminClient.host)
                            o.put("pin_plain", Prefs.savedPin(this, AdminClient.host))
                            Prefs.setConfigClip(this, o)
                            AlertDialog.Builder(this)
                                .setTitle("คัดลอกการตั้งค่าแล้ว")
                                .setMessage(summary(o) + "\n\nเชื่อมต่อเครื่องปลายทาง แล้วกด \"วางการตั้งค่า\"")
                                .setPositiveButton("ตกลง", null).show()
                        }
                        "ok" -> when (o.optString("op")) {
                            "lock" -> toast("ล็อกหน้าจอแล้ว")
                            "reboot" -> toast("กำลังรีบูตเครื่อง…")
                            "update" -> { waiting = ""; toast(o.optString("msg")) }
                            "set_config" -> {
                                waiting = ""
                                if (pendingPin.isNotEmpty()) { Prefs.savePin(this, AdminClient.host, pendingPin); pendingPin = "" }
                                val miss = o.optJSONArray("missing")
                                val msg = buildString {
                                    append("ใส่การตั้งค่าแล้ว")
                                    o.optString("kiosk").takeIf { it.isNotEmpty() }?.let { append("\n$it") }
                                    if (miss != null && miss.length() > 0) {
                                        append("\n\n⚠️ แอปที่ยังไม่ได้ลงในเครื่องนี้:")
                                        for (i in 0 until miss.length()) append("\n• ${miss.getString(i)}")
                                    }
                                }
                                AlertDialog.Builder(this).setMessage(msg).setPositiveButton("ตกลง", null).show()
                            }
                        }
                        "err" -> { waiting = ""; pendingPin = ""; toast(o.optString("msg")) }
                    }
                }
            }
        }
    }

    private fun flag(ok: Boolean, s: String) = (if (ok) "✅ " else "⚠️ ") + s + "\n"

    private fun list(a: JSONArray?): String =
        if (a == null || a.length() == 0) "  (ไม่มี)" else (0 until a.length()).joinToString("\n") { "  • ${a.getString(it)}" }

    private fun summary(o: JSONObject) = buildString {
        append("จากเครื่อง: ${o.optString("name")}\n")
        append("โหมด Kiosk: ${if (o.optBoolean("kiosk_on")) "เปิด" else "ปิด"}\n")
        append("แอปที่อนุญาตใน Kiosk:\n${list(o.optJSONArray("kiosk_apps"))}\n")
        append("แอปที่ล็อกด้วยรหัส:\n${list(o.optJSONArray("locked_apps"))}")
    }

    private fun paste() {
        val clip = Prefs.configClip(this) ?: return toast("ยังไม่ได้คัดลอก — เปิดเครื่องต้นแบบแล้วกด \"คัดลอกการตั้งค่า\" ก่อน")
        if (clip.optString("src_host") == AdminClient.host) return toast("นี่คือเครื่องต้นแบบเอง")
        val copyPin = booleanArrayOf(false)
        AlertDialog.Builder(this)
            .setTitle("วางการตั้งค่าใส่ ${AdminClient.deviceName}?")
            .setMessage(summary(clip))
            .setMultiChoiceItems(arrayOf("ใช้รหัสผ่าน/รหัสกู้คืน เดียวกับเครื่องต้นแบบ"), copyPin) { _, _, on -> copyPin[0] = on }
            .setPositiveButton("วาง") { _, _ ->
                val o = JSONObject().put("t", "set_config")
                    .put("kiosk_on", clip.optBoolean("kiosk_on"))
                    .put("kiosk_apps", clip.optJSONArray("kiosk_apps") ?: JSONArray())
                    .put("locked_apps", clip.optJSONArray("locked_apps") ?: JSONArray())
                if (copyPin[0]) {
                    o.put("copy_pin", true)
                        .put("pin_hash", clip.optString("pin_hash"))
                        .put("recovery_hash", clip.optString("recovery_hash"))
                    pendingPin = clip.optString("pin_plain")
                }
                waitReply("set_config")
                AdminClient.send(o)
            }
            .setNegativeButton("ยกเลิก", null).show()
    }

    /** เครื่องที่ยังเป็น MDM เวอร์ชันเก่าจะเงียบ — เตือนถ้าไม่ตอบ */
    private var waiting = ""
    private var pendingPin = ""
    private fun waitReply(op: String, minVer: String = "1.6.16", ms: Long = 5000) {
        waiting = op
        infoView.postDelayed({
            if (waiting == op) { waiting = ""; toast("เครื่องนี้ไม่ตอบ — ต้องอัปเดต JRFB MDM เป็น $minVer ขึ้นไป") }
        }, ms)
    }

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
            row {
                button("📋 คัดลอกการตั้งค่า") { waitReply("config"); AdminClient.send("get_config") }
                button("📥 วางการตั้งค่า") { paste() }
            }
            button("⬆️ อัปเดต JRFB MDM เครื่องนี้") {
                AlertDialog.Builder(this@DeviceActivity)
                    .setMessage("ให้เครื่องนี้โหลด JRFB MDM เวอร์ชันล่าสุดจาก GitHub แล้วติดตั้ง?\n\n" +
                        "• Android 12 ขึ้นไป: ติดตั้งเงียบ ไม่ต้องกดอะไร\n" +
                        "• ต่ำกว่านั้น: จะขึ้นหน้าต่าง \"ติดตั้ง\" ให้คนที่เครื่องกดยืนยัน\n" +
                        "การเชื่อมต่อจะหลุดตอนติดตั้ง")
                    .setPositiveButton("อัปเดต") { _, _ ->
                        waitReply("update", "1.6.18", 15000)
                        AdminClient.send("update")
                    }
                    .setNegativeButton("ยกเลิก", null).show()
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
