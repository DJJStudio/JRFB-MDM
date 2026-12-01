package com.office.mdm.lite

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast

/** เลือกแอปที่จะล็อก (ต้องใส่รหัสก่อนเปิด) */
class AppPickerActivity : Activity() {

    private data class App(val name: String, val pkg: String)

    private lateinit var lv: ListView
    private var apps = listOf<App>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
        }
        box.addView(TextView(this).apply { text = "เลือกแอปที่จะล็อก"; textSize = 20f })
        box.addView(TextView(this).apply { text = "ติ๊กแอปที่จะให้ใส่รหัสผ่านก่อนเปิด"; textSize = 13f })
        box.addView(Button(this).apply {
            text = "บันทึก"; isAllCaps = false
            setOnClickListener { save() }
        })
        lv = ListView(this).apply { choiceMode = ListView.CHOICE_MODE_MULTIPLE }
        box.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(box)
        load()
    }

    private fun load() {
        val pm = packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = pm.queryIntentActivities(main, 0)
            // ใช้ชื่อแอป ไม่ใช่ชื่อหน้าย่อย (บางรอมการตั้งค่าโผล่เป็น "User Define")
            .map { App(pm.getApplicationLabel(it.activityInfo.applicationInfo).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.name.lowercase() }
        val locked = Prefs.lockedApps(this)
        lv.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice,
            apps.map { "${it.name}\n${it.pkg}" })
        apps.forEachIndexed { i, a -> if (a.pkg in locked) lv.setItemChecked(i, true) }
    }

    private fun save() {
        val sel = HashSet<String>()
        for (i in apps.indices) if (lv.isItemChecked(i)) sel.add(apps[i].pkg)
        Prefs.setLockedApps(this, sel)
        if (sel.isNotEmpty()) try { LockService.start(this) } catch (e: Exception) {}
        Toast.makeText(this, "บันทึกแล้ว: ล็อก ${sel.size} แอป", Toast.LENGTH_SHORT).show()
        finish()
    }
}
