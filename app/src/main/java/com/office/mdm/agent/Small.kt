package com.office.mdm.agent

import android.Manifest
import android.app.KeyguardManager
import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.office.mdm.Prefs

/** Device Admin — ใช้สำหรับล็อกหน้าจอจากระยะไกล */
class AdminReceiver : DeviceAdminReceiver()

/**
 * ปลุกหน้าจอ + ปัดปลดล็อก (ใช้ได้กับล็อกแบบ None/ปัด ที่ไม่มี PIN)
 * ถ้าเครื่องตั้ง PIN/รหัสไว้ จะเด้งหน้าให้กรอกรหัส (ปลดแทนกันไม่ได้ตามระบบ Android)
 */
class WakeUnlockActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val km = getSystemService(KeyguardManager::class.java)
        runCatching { km.requestDismissKeyguard(this, null) }
        // ปิดตัวเองหลังปลดล็อกเสร็จ เพื่อไม่บังหน้าจอจริง
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1200)
    }
}

/** เปิด Agent อัตโนมัติหลังรีสตาร์ทเครื่อง */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // LOCKED_BOOT_COMPLETED มาก่อนเครื่องปลดล็อกพื้นที่เก็บข้อมูล — อ่าน Prefs ตอนนี้แอปจะ crash
        // รอ BOOT_COMPLETED (หลังปลดล็อก) แทน
        val um = context.getSystemService(android.os.UserManager::class.java)
        if (um?.isUserUnlocked == false) return
        if (Prefs.role(context) == "agent" && Prefs.agentEnabled(context)) {
            runCatching { AgentService.start(context) }
        }
    }
}

/**
 * หน้าโปร่งใสสำหรับขอสิทธิ์แชร์หน้าจอ — Android บังคับให้ผู้ใช้กด "เริ่มเลย" เองทุกครั้ง
 */
class ProjectionActivity : AppCompatActivity() {
    private val launcher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val i = Intent(this, AgentService::class.java)
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            i.action = AgentService.ACTION_PROJECTION
            i.putExtra("code", r.resultCode)
            i.putExtra("data", data)
        } else {
            i.action = AgentService.ACTION_PROJECTION_DENIED
        }
        runCatching { ContextCompat.startForegroundService(this, i) }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            launcher.launch(mpm.createScreenCaptureIntent())
        }
    }
}

/** ตรวจสอบสิทธิ์ต่างๆ ของ Agent */
object Perms {
    fun hasFiles(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(c, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun hasAccessibility(c: Context): Boolean {
        val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(c, RemoteInputService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun hasNotifications(c: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun ignoresBattery(c: Context): Boolean =
        c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
}
