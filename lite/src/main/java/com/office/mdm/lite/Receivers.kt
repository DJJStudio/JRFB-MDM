package com.office.mdm.lite

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Device Admin — สำหรับล็อกหน้าจอ */
class AdminReceiver : DeviceAdminReceiver()

/** เปิด LockService อัตโนมัติหลังบูตเครื่อง */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs.hasPassword(context) && Prefs.lockedApps(context).isNotEmpty()) {
            try { LockService.start(context) } catch (e: Exception) {}
        }
    }
}
