package com.office.mdm

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.admin.DeviceListActivity
import com.office.mdm.agent.AgentSetupActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (Prefs.role(this)) {
            "agent" -> { open(AgentSetupActivity::class.java); return }
            "admin" -> { open(DeviceListActivity::class.java); return }
        }
        screen {
            text("JRFB MDM", 26f, true)
            text("เลือกโหมดของเครื่องนี้ (เปลี่ยนภายหลังได้)\n")
            button("📱  เครื่องพนักงาน (Agent)\nให้ IT ดูหน้าจอ / ควบคุม / จัดการไฟล์ได้") {
                Prefs.setRole(this@MainActivity, "agent")
                open(AgentSetupActivity::class.java)
            }
            button("🛠  เครื่อง IT (Admin)\nค้นหาและควบคุมเครื่องพนักงานในออฟฟิศ") {
                Prefs.setRole(this@MainActivity, "admin")
                open(DeviceListActivity::class.java)
            }
            text("\nทั้งสองเครื่องต้องอยู่ใน Wi-Fi / LAN เดียวกัน", 13f)
        }
    }

    private fun open(c: Class<*>) {
        startActivity(Intent(this, c))
        finish()
    }
}
