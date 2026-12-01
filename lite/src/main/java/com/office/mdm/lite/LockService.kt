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
import android.os.SystemClock

/**
 * เฝ้าดูแอปที่เปิดอยู่ แล้วถ้าเป็นแอปที่ถูกล็อกและยังไม่ปลด → เปิด LockActivity ให้ใส่รหัส
 *
 * หาแอปหน้าสุด:
 *  - Android 5.0+ (API 21+): UsageStatsManager (ต้องเปิดสิทธิ์ "Usage access")
 *    ต้องดูทั้ง event เข้า (FOREGROUND) และออก (BACKGROUND) ไม่งั้นพอกดโฮมแล้ว
 *    บางรอม launcher ไม่ปล่อย event เข้า → จะคิดว่ายังอยู่แอปเดิม แล้วล็อกซ้ำไม่ได้
 *  - Android 4.x (API < 21): getRunningTasks
 */
class LockService : Service() {

    companion object {
        private const val NID = 101
        private const val CH = "mdmlite"
        // แอปที่เพิ่งปลดล็อก (ยังอยู่หน้าแอปนั้น) — ออกจากแอปเมื่อไหร่ต้องใส่รหัสใหม่
        @Volatile var unlockedPkg: String? = null

        fun start(c: Context) {
            val i = Intent(c, LockService::class.java)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }
    }

    private val handler = Handler()
    private var usm: UsageStatsManager? = null
    private var lockLaunchedAt = 0L   // กันเปิด LockActivity ซ้ำช่วงที่มันยังไม่ขึ้นหน้า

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
        val top = topPackage()
        if (top == packageName) return               // จอล็อก/หน้าหลักของเราแสดงอยู่ — ไม่ยุ่ง (กันล็อกซ้ำ)

        val stillUnlocked = top != null && top == unlockedPkg
        if (!stillUnlocked) unlockedPkg = null       // ออกจากแอปที่ปลดไว้ (หรือกดโฮม) → ต้องใส่รหัสใหม่

        if (top == null || stillUnlocked) return
        // กันเปิดซ้ำช่วง LockActivity กำลังจะขึ้น (ยังไม่ทันเป็น foreground)
        if (SystemClock.uptimeMillis() - lockLaunchedAt < 1500) return

        if (top in Prefs.lockedApps(this)) {
            lockLaunchedAt = SystemClock.uptimeMillis()
            val i = Intent(this, LockActivity::class.java)
            i.putExtra("pkg", top)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        }
    }

    /** แพ็กเกจของแอปที่อยู่หน้าสุดตอนนี้ (null = อยู่หน้าโฮม/หาไม่ได้/ไม่มีสิทธิ์) */
    private fun topPackage(): String? {
        if (Build.VERSION.SDK_INT >= 21) {
            val u = usm ?: return null
            return try {
                val now = System.currentTimeMillis()
                val events = u.queryEvents(now - 3_600_000L, now + 1_000L)
                val e = UsageEvents.Event()
                var fg: String? = null
                while (events.hasNextEvent()) {
                    events.getNextEvent(e)
                    when (e.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND -> fg = e.packageName
                        UsageEvents.Event.MOVE_TO_BACKGROUND -> if (e.packageName == fg) fg = null
                    }
                }
                fg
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
