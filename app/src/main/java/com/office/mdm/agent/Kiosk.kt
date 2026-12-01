package com.office.mdm.agent

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.office.mdm.Prefs

/**
 * โหมด Kiosk: หน้าโฮมเป็นของเรา โชว์เฉพาะแอปที่อนุญาต
 *  - เครื่อง iData: สั่งผ่าน iData CoreService (ตั้งหน้าโฮม, ปิดแถบด้านบน, ปิดปุ่ม Recent) — แน่นที่สุด
 *  - ทุกเครื่อง: Accessibility (RemoteInputService) ดีดแอปที่ไม่อนุญาตกลับหน้าโฮม, พับแถบด้านบน, ปิดเมนูเพาเวอร์
 * IT ปลดชั่วคราวได้ด้วยรหัส (กลับมาล็อกเองเมื่อปิดจอ) หรือปิดโหมดได้ที่หน้าตั้งค่า
 */
object Kiosk {

    fun component(c: Context) = ComponentName(c, KioskActivity::class.java)

    /** โหมดกำลังบังคับใช้อยู่ (เปิด และไม่ได้ปลดชั่วคราว) */
    fun active(c: Context) = Prefs.kioskOn(c) && !Prefs.kioskSuspended(c)

    /** หน้าโฮมเริ่มต้นตอนนี้คือของเราไหม */
    fun isDefaultHome(c: Context): Boolean {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val r = c.packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
        return r?.activityInfo?.packageName == c.packageName
    }

    /** หน้าโฮมเดิม (ที่ไม่ใช่ของเรา) เช่น launcher3 */
    private fun otherHome(c: Context): ComponentName? {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val pm = c.packageManager
        val def = pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        if (def != null && def.packageName != c.packageName && def.packageName != "android" &&
            !def.name.endsWith("FallbackHome") && !def.name.endsWith("ResolverActivity")) {
            return ComponentName(def.packageName, def.name)
        }
        return pm.queryIntentActivities(i, 0).map { it.activityInfo }
            .firstOrNull { it.packageName != c.packageName && it.packageName != "com.android.settings" }
            ?.let { ComponentName(it.packageName, it.name) }
    }

    /** เปิดโหมด Kiosk — คืนข้อความสถานะ */
    fun enable(c: Context): String {
        if (Prefs.pinHash(c).isEmpty()) return "ตั้งรหัสผ่านก่อนเปิดโหมด Kiosk"
        if (Prefs.kioskApps(c).isEmpty()) return "เลือกแอปที่อนุญาตก่อนอย่างน้อย 1 แอป"
        // จำค่าเดิมไว้คืนตอนปิด (ครั้งแรกที่เปิดเท่านั้น)
        if (Prefs.kioskSnapshot(c).isEmpty()) {
            val home = otherHome(c)
            val sb = IDataCore.isStatusBarDisabled(c)
            val rc = IDataCore.isRecentKeyDisabled(c)
            Prefs.setKioskSnapshot(c, "home=${home?.flattenToString() ?: ""};sb=${sb ?: ""};recent=${rc ?: ""}")
        }
        c.packageManager.setComponentEnabledSetting(
            component(c), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP
        )
        Prefs.setKioskOn(c, true)
        Prefs.setKioskSuspended(c, false)
        applyLock(c)
        return if (IDataCore.available(c)) "เปิดโหมด Kiosk แล้ว (ใช้ iData API)"
        else if (isDefaultHome(c)) "เปิดโหมด Kiosk แล้ว"
        else "เปิดโหมด Kiosk แล้ว — ต้องเลือก JRFB MDM เป็นหน้าโฮมเริ่มต้น"
    }

    /** ใส่ข้อจำกัดระดับระบบ (iData) */
    fun applyLock(c: Context) {
        if (!IDataCore.available(c)) return
        IDataCore.setDefaultLauncher(c, c.packageName, KioskActivity::class.java.name)
        IDataCore.setStatusBarDisabled(c, true)
        IDataCore.setRecentKeyDisabled(c, true)
    }

    /** ปลดข้อจำกัดระดับระบบชั่วคราว (ยังเป็นหน้าโฮมของเรา) */
    private fun releaseLock(c: Context) {
        if (!IDataCore.available(c)) return
        IDataCore.setStatusBarDisabled(c, false)
        IDataCore.setRecentKeyDisabled(c, snap(c, "recent") == "true")
    }

    /** IT ปลดล็อกชั่วคราว — เข้าตั้งค่า/แอปอื่นได้จนกว่าจะปิดจอหรือกดกลับเข้าโหมดล็อก */
    fun suspend(c: Context) {
        Prefs.setKioskSuspended(c, true)
        releaseLock(c)
    }

    fun resume(c: Context) {
        if (!Prefs.kioskOn(c)) return
        Prefs.setKioskSuspended(c, false)
        applyLock(c)
    }

    /** ปิดโหมด Kiosk และคืนค่าระบบเดิมทั้งหมด */
    fun disable(c: Context) {
        Prefs.setKioskOn(c, false)
        Prefs.setKioskSuspended(c, false)
        if (IDataCore.available(c)) {
            IDataCore.setStatusBarDisabled(c, snap(c, "sb") == "true")
            IDataCore.setRecentKeyDisabled(c, snap(c, "recent") == "true")
            IDataCore.clearDefaultLauncher(c, c.packageName)
            ComponentName.unflattenFromString(snap(c, "home"))?.let {
                IDataCore.setDefaultLauncher(c, it.packageName, it.className)
            }
        }
        c.packageManager.setComponentEnabledSetting(
            component(c), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
        )
        Prefs.setKioskSnapshot(c, "")
    }

    private fun snap(c: Context, key: String): String =
        Prefs.kioskSnapshot(c).split(";").firstOrNull { it.startsWith("$key=") }?.substringAfter("=") ?: ""
}
