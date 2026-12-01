package com.office.mdm.agent

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.PW_INPUT
import com.office.mdm.Prefs
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.dp
import com.office.mdm.localIp
import com.office.mdm.row
import com.office.mdm.screen
import com.office.mdm.text
import com.office.mdm.toast

/** หน้าโฮมโหมด Kiosk: เปิดได้เฉพาะแอปที่ IT อนุญาต — IT ปลดล็อกด้วยรหัส */
class KioskActivity : AppCompatActivity() {

    override fun onResume() {
        super.onResume()
        // ไม่ได้อยู่ในโหมด Kiosk แล้ว → ส่งต่อไปหน้าโฮมปกติ
        if (!Prefs.kioskOn(this)) {
            runCatching {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            finish()
            return
        }
        build()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* หน้าโฮม — ปุ่มย้อนกลับไม่ทำอะไร */ }

    private fun build() {
        val suspended = Prefs.kioskSuspended(this)
        screen {
            text(Prefs.deviceName(this@KioskActivity), 22f, true)
            text("IP ${localIp()}", 13f)
            if (suspended) {
                button("⚠️ IT ปลดล็อกอยู่ — แตะเพื่อกลับเข้าโหมดล็อก") {
                    Kiosk.resume(this@KioskActivity); build()
                }
            }
            text("")
            val apps = allowedApps()
            if (apps.isEmpty()) text("(ยังไม่มีแอปที่อนุญาต — ให้ IT ตั้งค่า)", 15f)
            apps.chunked(2).forEach { pair ->
                row { pair.forEach { (label, pkg, icon) -> appTile(this, label, icon) { open(pkg) } } }
            }
            if (suspended) {
                text("\nเมนู IT", 15f, true)
                button("⚙️ การตั้งค่าเครื่อง") { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) } }
                button("🛠 ตั้งค่า JRFB MDM") { startActivity(Intent(this@KioskActivity, AgentSetupActivity::class.java)) }
            }
            text("")
            if (!suspended) button("🔑 IT") { askUnlock() }
        }
    }

    private data class App(val label: String, val pkg: String, val icon: Drawable?)

    private fun allowedApps(): List<App> {
        val pm = packageManager
        return Prefs.kioskApps(this).mapNotNull { pkg ->
            if (pm.getLaunchIntentForPackage(pkg) == null) return@mapNotNull null
            val ai = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
            App(pm.getApplicationLabel(ai).toString(), pkg, runCatching { pm.getApplicationIcon(ai) }.getOrNull())
        }.sortedBy { it.label.lowercase() }
    }

    private fun appTile(parent: LinearLayout, label: String, icon: Drawable?, onClick: () -> Unit) {
        val b = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = dp(110)
            icon?.let { it.setBounds(0, 0, dp(48), dp(48)); setCompoundDrawables(null, it, null, null) }
            compoundDrawablePadding = dp(6)
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        lp.setMargins(dp(4), dp(4), dp(4), dp(4))
        parent.addView(b, lp)
    }

    private fun open(pkg: String) {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: run { toast("เปิดแอปไม่ได้"); return }
        runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast("เปิดแอปไม่ได้: ${it.message}") }
    }

    private fun askUnlock() {
        askText("🔑 สำหรับ IT", "รหัสผ่าน", type = PW_INPUT) { pw ->
            if (!Prefs.checkPin(this, pw)) { toast("รหัสผ่านไม่ถูกต้อง"); return@askText }
            Kiosk.suspend(this)
            toast("ปลดล็อกชั่วคราวแล้ว — ปิดจอแล้วจะล็อกกลับเอง")
            build()
        }
    }
}
