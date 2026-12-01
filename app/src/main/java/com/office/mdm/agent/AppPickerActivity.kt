package com.office.mdm.agent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.Prefs
import com.office.mdm.applySystemInsets
import com.office.mdm.button
import com.office.mdm.dp
import com.office.mdm.text
import com.office.mdm.toast
import kotlin.concurrent.thread

/** เลือกแอปที่จะล็อก (ต้องใส่รหัสผ่านก่อนเปิด) */
class AppPickerActivity : AppCompatActivity() {

    private data class App(val name: String, val pkg: String)

    private lateinit var lv: ListView
    private var apps = listOf<App>()
    private val kioskMode by lazy { intent.getBooleanExtra("kiosk", false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (kioskMode) {
            box.text("เลือกแอปที่อนุญาตในโหมด Kiosk", 20f, true)
            box.text("หน้าโฮมจะโชว์เฉพาะแอปที่ติ๊ก แอปอื่นทั้งหมด (รวมถึงการตั้งค่า) เปิดไม่ได้", 13f)
        } else {
            box.text("เลือกแอปที่จะล็อก", 20f, true)
            box.text("แอปที่ติ๊กไว้ จะต้องใส่รหัสผ่าน (รหัสเดียวกับที่ตั้งไว้) ทุกครั้งก่อนเปิด", 13f)
        }
        if (android.os.Build.VERSION.SDK_INT < 26 || !Settings.canDrawOverlays(this)) {
            box.button("⚠️ เปิดสิทธิ์ \"แสดงทับแอปอื่น\" (แนะนำ เพื่อให้ล็อกชัวร์)") {
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
            }
        }
        box.button("💾 บันทึก") { save() }
        lv = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        box.addView(lv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(box)
        box.applySystemInsets(dp(12))

        loading = box.text("กำลังโหลดรายชื่อแอป…")
        load()
    }

    private var loading: android.widget.TextView? = null

    override fun onResume() {
        super.onResume()
        // แอปถูกพักไปพื้นหลังแล้ว → ปิดหน้านี้ ให้กลับไปเจอด่านรหัสของหน้าตั้งค่า
        if (AgentSetupActivity.needGate) finish()
    }

    private fun load() {
        thread {
            val pm = packageManager
            val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val list = pm.queryIntentActivities(main, 0)
                // ใช้ "ชื่อแอป" ไม่ใช่ชื่อหน้าย่อย — บางรอม (iData) การตั้งค่ามีหลายไอคอน
                // ถ้าใช้ชื่อหน้าย่อยจะโผล่เป็น "User Define" จนไม่รู้ว่าคือการตั้งค่า
                .map { App(pm.getApplicationLabel(it.activityInfo.applicationInfo).toString(), it.activityInfo.packageName) }
                .filter { it.pkg != packageName }
                .distinctBy { it.pkg }
                .sortedBy { it.name.lowercase() }
            val locked = if (kioskMode) Prefs.kioskApps(this) else Prefs.lockedApps(this)
            runOnUiThread {
                apps = list
                val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice,
                    list.map { "${it.name}\n${it.pkg}" })
                lv.adapter = adapter
                loading?.visibility = android.view.View.GONE
                list.forEachIndexed { i, a -> if (a.pkg in locked) lv.setItemChecked(i, true) }
            }
        }
    }

    private fun save() {
        val sel = HashSet<String>()
        for (i in apps.indices) if (lv.isItemChecked(i)) sel.add(apps[i].pkg)
        if (kioskMode) {
            Prefs.setKioskApps(this, sel)
            toast("บันทึกแล้ว: อนุญาต ${sel.size} แอปในโหมด Kiosk")
        } else {
            Prefs.setLockedApps(this, sel)
            toast("บันทึกแล้ว: ล็อก ${sel.size} แอป")
        }
        finish()
    }
}
