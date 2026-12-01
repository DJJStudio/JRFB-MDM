package com.office.mdm.lite

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder

/**
 * เฝ้าดูแอปที่เปิดอยู่ แล้วถ้าเป็นแอปที่ถูกล็อกและยังไม่ปลด → เปิด LockActivity ให้ใส่รหัส
 *
 * วิธีหาแอปหน้าสุด:
 *  - Android 5.0+ (API 21+): ใช้ UsageStatsManager (ต้องเปิดสิทธิ์ "Usage access")
 *    เพราะ getRunningTasks คืนแค่ task ของแอปตัวเองตั้งแต่ Lollipop
 *  - Android 4.x (API < 21): ใช้ getRunningTasks ได้ตามปกติ
 */
class LockService : Service() {

    companion object {
        private const val NID = 101
        private const val CH = "mdmlite"
        // แอปที่ปลดล็อกแล้วในรอบนี้ (เคลียร์เมื่อออกจากแอป)
        val unlocked = HashSet<String>()
        @Volatile var lockShowing = false

        fun start(c: Context) {
            val i = Intent(c, LockService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    private val handler = Handler()
    private var lastTop: String? = null
    private var usm: UsageStatsManager? = null

    private val poll = object : Runnable {
        override fun run() {
            checkTop()
            handler.postDelayed(this, 350)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 21) {
            usm = runCatching { getSystemService("usagestats") as? UsageStatsManager }.getOrNull()
        }
        goForeground()
        handler.post(poll)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    private fun checkTop() {
        if (lockShowing) return
        val top = topPackage() ?: return

        if (top == packageName) { lastTop = top; return }

        // ออกจากแอปที่ปลดไว้ → ให้ล็อกใหม่รอบหน้า
        lastTop?.let { if (it != top) unlocked.remove(it) }
        lastTop = top

        if (top in Prefs.lockedApps(this) && top !in unlocked) {
            lockShowing = true
            val i = Intent(this, LockActivity::class.java)
            i.putExtra("pkg", top)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        }
    }

    /** แพ็กเกจของแอปที่อยู่หน้าสุดตอนนี้ (null = หาไม่ได้/ไม่มีสิทธิ์) */
    private fun topPackage(): String? {
        if (Build.VERSION.SDK_INT >= 21) {
            val u = usm ?: return null
            return try {
                val now = System.currentTimeMillis()
                // ย้อนหลัง 1 ชั่วโมงเผื่อโพลล์แรกหลังบูต/หลังปลดล็อกจอ
                val events = u.queryEvents(now - 3_600_000L, now + 1_000L)
                val e = UsageEvents.Event()
                var pkg: String? = null
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    if (e.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND) pkg = e.packageName
                }
                pkg
            } catch (e: Exception) { null }
        }
        // Android 4.x
        @Suppress("DEPRECATION")
        return try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
        } catch (e: Exception) { null }
    }

    private fun goForeground() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            runCatching {
                nm.createNotificationChannel(
                    NotificationChannel(CH, "JRFB MDM Lite", NotificationManager.IMPORTANCE_MIN)
                )
            }
        }
        val n: Notification = try {
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH)
                    else @Suppress("DEPRECATION") Notification.Builder(this)
            b.setContentTitle("JRFB MDM Lite")
                .setContentText("ป้องกันแอปทำงานอยู่")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .build()
        } catch (e: Exception) {
            @Suppress("DEPRECATION") Notification()
        }
        try { startForeground(NID, n) } catch (e: Exception) {}
    }
}
