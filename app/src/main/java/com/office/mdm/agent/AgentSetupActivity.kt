package com.office.mdm.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.BuildConfig
import com.office.mdm.MDM_PORT
import com.office.mdm.MainActivity
import com.office.mdm.PW_INPUT
import com.office.mdm.Prefs
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.dp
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

    private var uiReady = false
    private var gateDialog: android.app.AlertDialog? = null
    private var kioskInfo: TextView? = null

    private fun toggleKiosk() {
        if (Prefs.kioskOn(this)) {
            android.app.AlertDialog.Builder(this)
                .setTitle("ปิดโหมด Kiosk?")
                .setMessage("คืนหน้าโฮมเดิม เปิดแถบด้านบน และเปิดแอปอื่นได้ตามปกติ")
                .setPositiveButton("ปิดโหมด") { _, _ -> Kiosk.disable(this); toast("ปิดโหมด Kiosk แล้ว"); refreshKiosk() }
                .setNegativeButton("ยกเลิก", null)
                .show()
        } else {
            toast(Kiosk.enable(this))
            refreshKiosk()
        }
    }

    private fun refreshKiosk() {
        val tv = kioskInfo ?: return
        val on = Prefs.kioskOn(this)
        val idata = IDataCore.available(this)
        tv.text = buildString {
            append("สถานะ: ").append(if (!on) "ปิด" else if (Prefs.kioskSuspended(this@AgentSetupActivity)) "เปิด (IT ปลดชั่วคราว)" else "เปิด — ล็อกอยู่").append('\n')
            append("แอปที่อนุญาต: ${Prefs.kioskApps(this@AgentSetupActivity).size} แอป\n")
            append("iData API: ").append(if (idata) "มี (ล็อกแถบด้านบน/ปุ่ม/หน้าโฮมได้จริง)" else "ไม่มี (ใช้ Accessibility ดักแทน)").append('\n')
            if (on) append("หน้าโฮมเริ่มต้นเป็น JRFB MDM: ").append(if (Kiosk.isDefaultHome(this@AgentSetupActivity)) "ใช่" else "ยังไม่ใช่ — กดปุ่มเลือกหน้าโฮม")
        }
    }

    companion object {
        /** true = แอปเพิ่งถูกพักไปพื้นหลัง (ไม่มีหน้าไหนของเราเปิดอยู่) → กลับมาต้องใส่รหัสใหม่ */
        @Volatile var needGate = false
        private val started = HashSet<Int>()   // หน้าที่เปิดอยู่ (นับเฉพาะที่เห็นตอน start)
        private var watching = false

        /** นับหน้าของแอปที่เปิดอยู่ — เดินระหว่างหน้าในแอปไม่นับ ออกไปแอปอื่น/หน้าโฮมถึงนับ */
        fun watch(app: android.app.Application) {
            if (watching) return
            watching = true
            app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(a: android.app.Activity) { started.add(System.identityHashCode(a)) }
                override fun onActivityStopped(a: android.app.Activity) {
                    if (!started.remove(System.identityHashCode(a))) return  // หน้าที่ไม่ได้นับไว้ (เช่นหน้าแรกที่ปิดตัว)
                    if (started.isEmpty() && !a.isChangingConfigurations) needGate = true
                }
                override fun onActivityCreated(a: android.app.Activity, b: Bundle?) {}
                override fun onActivityResumed(a: android.app.Activity) {}
                override fun onActivityPaused(a: android.app.Activity) {}
                override fun onActivitySaveInstanceState(a: android.app.Activity, b: Bundle) {}
                override fun onActivityDestroyed(a: android.app.Activity) {}
            })
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        watch(application)
        needGate = false
        // เครื่องบริษัท: agent ต้องทำงานเองแม้พนักงานยังไม่ผ่านด่านรหัส
        if (Prefs.pinHash(this).isNotEmpty() && AgentService.instance == null) {
            Prefs.setAgentEnabled(this, true)
            AgentService.start(this)
        }
        // ล็อกหน้าตั้งค่า: ต้องใส่รหัสผ่านก่อน (กันพนักงานเข้ามาปิด/แก้ไข) — เฉพาะ IT เข้าได้
        if (Prefs.pinHash(this).isNotEmpty()) promptGate() else buildUi()
    }

    /** ด่านรหัสผ่านก่อนเข้าหน้าตั้งค่า */
    private fun promptGate() {
        if (gateDialog?.isShowing == true) return
        if (!uiReady) setContentView(LinearLayout(this).apply { setBackgroundColor(Color.parseColor("#0D1117")) })
        val pad = dp(20)
        val et = EditText(this).apply { hint = "รหัสผ่าน"; inputType = PW_INPUT; setPadding(pad, pad, pad, pad) }
        val d = android.app.AlertDialog.Builder(this)
            .setTitle("🔒 JRFB MDM — เฉพาะ IT")
            .setMessage("ใส่รหัสผ่านเพื่อเข้าหน้าตั้งค่า")
            .setView(et)
            .setCancelable(false)
            .setPositiveButton("เข้า", null)
            .setNeutralButton("ลืมรหัสผ่าน", null)
            .setNegativeButton("ออก") { _, _ -> finish() }
            .create()
        d.setOnShowListener {
            d.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (Prefs.checkPin(this, et.text.toString())) { d.dismiss(); buildUi() }
                else { toast("รหัสผ่านไม่ถูกต้อง"); et.setText("") }
            }
            d.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener { d.dismiss(); forgotPassword() }
        }
        gateDialog = d
        d.show()
    }

    private fun buildUi() {
        uiReady = true
        screen {
            text("เครื่องพนักงาน (Agent)", 22f, true)
            head = text("")

            text("\nชื่อเครื่อง (แสดงในรายการของ IT)", bold = true)
            val name = input("เช่น ACC-01 / คุณสมชาย", Prefs.deviceName(this@AgentSetupActivity))
            text("รหัสผ่านสำหรับให้ IT เชื่อมต่อ / ปลดล็อกแอป (อย่างน้อย 4 ตัว)", bold = true)
            val pin = input(if (Prefs.pinHash(this@AgentSetupActivity).isEmpty()) "ตั้งรหัสผ่าน" else "•••• (เว้นว่าง = ใช้รหัสเดิม)", "", PW_INPUT)
            text("รหัสกู้คืน (IT เก็บไว้เอง — ไว้ใช้ยามลืมรหัสผ่าน; เว้นว่าง = ไม่เปลี่ยน)", bold = true)
            val rec = input(if (Prefs.recoveryHash(this@AgentSetupActivity).isEmpty()) "ตั้งรหัสกู้คืน" else "•••• (ตั้งไว้แล้ว)", "", PW_INPUT)
            button("💾 บันทึก") {
                val ctx = this@AgentSetupActivity
                val p = pin.text.toString().trim()
                if (p.isNotEmpty()) {
                    if (p.length < 4) { toast("รหัสผ่านต้องมีอย่างน้อย 4 ตัว"); return@button }
                    Prefs.setPin(ctx, p)
                    pin.setText("")
                }
                val r = rec.text.toString().trim()
                if (r.isNotEmpty()) { Prefs.setRecovery(ctx, r); rec.setText("") }
                val n = name.text.toString().trim()
                if (n.isNotEmpty()) Prefs.setDeviceName(ctx, n)
                toast("บันทึกแล้ว")
                if (Prefs.pinHash(ctx).isNotEmpty()) {
                    Prefs.setAgentEnabled(ctx, true)
                    if (AgentService.instance != null) stopService(Intent(ctx, AgentService::class.java))
                    AgentService.start(ctx) // เริ่ม/รีสตาร์ทเพื่อประกาศชื่อใหม่
                }
                status.postDelayed({ refresh() }, 400)
            }
            button("ลืมรหัสผ่าน?") { forgotPassword() }

            text("\nAgent ทำงานอัตโนมัติ (เปิดเครื่องก็เริ่มเอง) — เครื่องบริษัท IT ควบคุมได้เลย", 13f)
            text("\nสิทธิ์ที่ต้องอนุญาต", 17f, true)
            status = vbox()

            text("")
            button("🖥 อนุญาตแชร์หน้าจอไว้ล่วงหน้า") {
                if (AgentService.instance == null) startAgent()
                startActivity(Intent(this@AgentSetupActivity, ProjectionActivity::class.java))
            }
            button("🔐 ล็อกแอป (เลือกแอปที่ต้องใส่รหัส)") {
                startActivity(Intent(this@AgentSetupActivity, AppPickerActivity::class.java))
            }

            text("\n🧱 โหมด Kiosk (หน้าโฮมเฉพาะแอปที่เลือก)", 17f, true)
            kioskInfo = text("", 13f)
            button("📋 เลือกแอปที่อนุญาตในโหมด Kiosk") {
                startActivity(Intent(this@AgentSetupActivity, AppPickerActivity::class.java).putExtra("kiosk", true))
            }
            button("✅ เปิด / ⛔ ปิด โหมด Kiosk") { toggleKiosk() }
            button("🏠 เลือก JRFB MDM เป็นหน้าโฮม (เครื่องที่ไม่ใช่ iData)") {
                runCatching { startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
                    .onFailure { toast("เปิดหน้าตั้งค่าหน้าโฮมไม่ได้") }
            }
            button("⬆️ ตรวจหาอัปเดตจาก GitHub") { checkUpdate() }
            text("เวอร์ชัน ${BuildConfig.VERSION_NAME}", 12f)
            button("เปลี่ยนโหมดเครื่อง (ต้องใส่รหัสผ่าน)") { switchMode() }
        }
        // สร้างหน้าใหม่ (เช่นหลังผ่านด่านรหัส) → โหลดรายการสิทธิ์/สถานะทันที ไม่งั้นว่างจนกว่าจะออกแล้วกลับเข้ามา
        refresh()
    }

    /** ลืมรหัสผ่าน: ต้องใส่ "รหัสกู้คืน" ที่ IT ตั้งไว้ พนักงานรีเซ็ตเองไม่ได้ */
    private fun forgotPassword() {
        if (Prefs.recoveryHash(this).isEmpty()) {
            android.app.AlertDialog.Builder(this)
                .setTitle("รีเซ็ตรหัสผ่านไม่ได้")
                .setMessage("เครื่องนี้ยังไม่ได้ตั้ง \"รหัสกู้คืน\" ไว้ พนักงานจึงรีเซ็ตเองไม่ได้ (ตั้งใจให้ปลอดภัย)\n\nฝ่าย IT รีเซ็ตได้ด้วย adb ผ่านสาย USB:\nadb shell pm clear $packageName\nแล้วตั้งค่าเครื่องใหม่")
                .setCancelable(false)
                .setPositiveButton("เข้าใจแล้ว") { _, _ -> if (!uiReady) promptGate() }
                .show()
            return
        }
        val pad = dp(20)
        val et = EditText(this).apply { hint = "รหัสกู้คืน (IT)"; inputType = PW_INPUT; setPadding(pad, pad, pad, pad) }
        android.app.AlertDialog.Builder(this)
            .setTitle("ลืมรหัสผ่าน")
            .setMessage("ใส่รหัสกู้คืนที่ IT ตั้งไว้ เพื่อล้างรหัสผ่านเดิม")
            .setView(et)
            .setCancelable(false)
            .setPositiveButton("รีเซ็ต") { _, _ ->
                if (Prefs.checkRecovery(this, et.text.toString())) {
                    Prefs.setPin(this, "")
                    toast("ล้างรหัสผ่านแล้ว — ตั้งรหัสใหม่ได้เลย")
                    if (uiReady) refresh() else buildUi()
                } else { toast("รหัสกู้คืนไม่ถูกต้อง"); if (!uiReady) promptGate() }
            }
            .setNegativeButton("ยกเลิก") { _, _ -> if (!uiReady) promptGate() }
            .show()
    }

    private fun checkUpdate() {
        toast("กำลังตรวจอัปเดต…")
        Updater.check(this) { info, err ->
            when {
                err != null -> toast("ตรวจอัปเดตไม่ได้: $err")
                info == null -> toast("ใช้เวอร์ชันล่าสุดแล้ว (${BuildConfig.VERSION_NAME})")
                else -> android.app.AlertDialog.Builder(this)
                    .setTitle("มีอัปเดต ${info.tag}")
                    .setMessage(if (info.notes.isBlank()) "ดาวน์โหลดและติดตั้งเวอร์ชันใหม่?" else info.notes.take(400))
                    .setPositiveButton("อัปเดต") { _, _ -> doUpdate(info.apkUrl) }
                    .setNegativeButton("ภายหลัง", null)
                    .show()
            }
        }
    }

    private fun doUpdate(url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
            toast("อนุญาต \"ติดตั้งแอปที่ไม่รู้จัก\" ให้ JRFB MDM ก่อน")
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
            return
        }
        toast("กำลังดาวน์โหลด…")
        Updater.downloadAndInstall(this, url, { p -> if (p % 25 == 0) toast("ดาวน์โหลด $p%") }, { err ->
            if (err != null) toast("อัปเดตไม่สำเร็จ: $err")
        })
    }

    override fun onResume() {
        super.onResume()
        // กลับมาจากพื้นหลัง (หน้าโฮม/แอปอื่น) → ซ่อนหน้าตั้งค่าแล้วถามรหัสใหม่ทุกครั้ง
        if (needGate) {
            needGate = false
            if (Prefs.pinHash(this).isNotEmpty()) { uiReady = false; promptGate(); return }
        }
        if (!uiReady) return // ยังไม่ผ่านด่านรหัส — อย่าแตะ UI ที่ยังไม่สร้าง
        autoStart() // เครื่องบริษัท: agent ทำงานเองเสมอเมื่อมีรหัสผ่านแล้ว
        refresh()
    }

    /** เริ่ม agent อัตโนมัติถ้าตั้งรหัสผ่านแล้วและยังไม่ทำงาน */
    private fun autoStart() {
        if (Prefs.pinHash(this).isNotEmpty() && AgentService.instance == null) {
            Prefs.setAgentEnabled(this, true)
            AgentService.start(this)
            status.postDelayed({ refresh() }, 500)
        }
    }

    private fun startAgent() {
        if (Prefs.pinHash(this).isEmpty()) {
            toast("กรุณาตั้งรหัสผ่านก่อน")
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
        askText("ยืนยันรหัสผ่าน", "รหัสผ่าน", type = PW_INPUT) { p ->
            if (Prefs.checkPin(this, p)) go() else toast("รหัสผ่านไม่ถูกต้อง")
        }
    }

    @SuppressLint("BatteryLife")
    private fun refresh() {
        refreshKiosk()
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
