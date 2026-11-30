package com.office.mdm.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.MDM_PORT
import com.office.mdm.MainActivity
import com.office.mdm.PIN_INPUT
import com.office.mdm.Prefs
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.input
import com.office.mdm.localIp
import com.office.mdm.row
import com.office.mdm.screen
import com.office.mdm.text
import com.office.mdm.toast
import com.office.mdm.vbox

/** หน้าตั้งค่าเครื่องพนักงาน */
class AgentSetupActivity : AppCompatActivity() {

    private lateinit var status: LinearLayout
    private lateinit var head: TextView

    private val admin by lazy { ComponentName(this, AdminReceiver::class.java) }
    private val dpm by lazy { getSystemService(DevicePolicyManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen {
            text("เครื่องพนักงาน (Agent)", 22f, true)
            head = text("")

            text("\nชื่อเครื่อง (แสดงในรายการของ IT)", bold = true)
            val name = input("เช่น ACC-01 / คุณสมชาย", Prefs.deviceName(this@AgentSetupActivity))
            text("PIN สำหรับให้ IT เชื่อมต่อ (ตัวเลข 4 หลักขึ้นไป)", bold = true)
            val pin = input(if (Prefs.pinHash(this@AgentSetupActivity).isEmpty()) "ตั้ง PIN" else "•••• (เว้นว่าง = ใช้ PIN เดิม)", "", PIN_INPUT)
            button("💾 บันทึก") {
                val ctx = this@AgentSetupActivity
                val p = pin.text.toString().trim()
                if (p.isNotEmpty()) {
                    if (p.length < 4) { toast("PIN ต้องมีอย่างน้อย 4 หลัก"); return@button }
                    Prefs.setPin(ctx, p)
                    pin.setText("")
                }
                val n = name.text.toString().trim()
                if (n.isNotEmpty()) Prefs.setDeviceName(ctx, n)
                toast("บันทึกแล้ว")
                if (AgentService.instance != null) { // ให้ชื่อใหม่ประกาศในเครือข่าย
                    stopService(Intent(ctx, AgentService::class.java))
                    AgentService.start(ctx)
                }
                refresh()
            }

            text("\nสิทธิ์ที่ต้องอนุญาต", 17f, true)
            status = vbox()

            text("")
            row {
                button("▶ เริ่ม Agent") { startAgent() }
                button("■ หยุด") {
                    Prefs.setAgentEnabled(this@AgentSetupActivity, false)
                    stopService(Intent(this@AgentSetupActivity, AgentService::class.java))
                    status.postDelayed({ refresh() }, 300)
                }
            }
            button("🖥 อนุญาตแชร์หน้าจอไว้ล่วงหน้า") {
                if (AgentService.instance == null) startAgent()
                startActivity(Intent(this@AgentSetupActivity, ProjectionActivity::class.java))
            }
            button("เปลี่ยนโหมดเครื่อง (ต้องใส่ PIN)") { switchMode() }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun startAgent() {
        if (Prefs.pinHash(this).isEmpty()) {
            toast("กรุณาตั้ง PIN ก่อน")
            return
        }
        Prefs.setAgentEnabled(this, true)
        AgentService.start(this)
        status.postDelayed({ refresh() }, 500)
    }

    private fun switchMode() {
        val go = {
            Prefs.setAgentEnabled(this, false)
            stopService(Intent(this, AgentService::class.java))
            Prefs.setRole(this, null)
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
        if (Prefs.pinHash(this).isEmpty()) { go(); return }
        askText("ยืนยัน PIN", "PIN", type = PIN_INPUT) { p ->
            if (Prefs.checkPin(this, p)) go() else toast("PIN ไม่ถูกต้อง")
        }
    }

    @SuppressLint("BatteryLife")
    private fun refresh() {
        val running = AgentService.instance != null
        val screenOn = AgentService.instance?.capturer != null
        val owner = dpm.isDeviceOwnerApp(packageName)
        head.text = buildString {
            append(if (running) "🟢 Agent ทำงานอยู่" else "🔴 Agent หยุดทำงาน")
            append("\nIP: ${localIp()}   Port: $MDM_PORT")
            append("\n🌐 รีโมทผ่านเว็บ: http://${localIp()}:$WEB_PORT")
            append("\nแชร์หน้าจอ: ${if (screenOn) "อนุญาตแล้ว" else "ยังไม่อนุญาต (จะถามเมื่อ IT ขอดู)"}")
            if (owner) append("\n🛡 Device Owner: ป้องกันการถอนแอปแล้ว")
        }

        status.removeAllViews()
        item("PIN", Prefs.pinHash(this).isNotEmpty(), null)
        item("แจ้งเตือน (Notifications)", Perms.hasNotifications(this)) {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        item("เข้าถึงไฟล์ทั้งหมด (All files access)", Perms.hasFiles(this)) {
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            } else {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
            }
        }
        item("ควบคุมระยะไกล (Accessibility → JRFB MDM)", Perms.hasAccessibility(this)) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            toast("เลือก \"JRFB MDM - Remote control\" แล้วเปิดใช้งาน")
        }
        item("ล็อกหน้าจอระยะไกล (Device Admin)", dpm.isAdminActive(admin)) {
            startActivity(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN).apply {
                putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
                putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "ให้ IT ล็อกหน้าจอเครื่องนี้ได้เมื่อจำเป็น")
            })
        }
        item("ไม่จำกัดแบตเตอรี่ (ให้ทำงานตลอด)", Perms.ignoresBattery(this)) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    private fun item(label: String, ok: Boolean, fix: (() -> Unit)?) {
        status.row {
            text((if (ok) "✅ " else "❌ ") + label).also {
                (it.layoutParams as LinearLayout.LayoutParams).weight = 2f
            }
            if (!ok && fix != null) button("ตั้งค่า") { fix() } else text("")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }
}
