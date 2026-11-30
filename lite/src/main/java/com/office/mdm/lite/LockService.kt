package com.office.mdm.lite

import android.app.ActivityManager
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder

/**
 * เฝ้าดูแอปที่เปิดอยู่ (ด้วย getRunningTasks — ใช้ได้บน Android 4)
 * ถ้าเป็นแอปที่ถูกล็อก และยังไม่ปลด → เปิดหน้า LockActivity ให้ใส่รหัส
 */
class LockService : Service() {

    companion object {
        private const val NID = 101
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

    @Suppress("DEPRECATION")
    private val poll = object : Runnable {
        override fun run() {
            checkTop()
            handler.postDelayed(this, 350)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        handler.post(poll)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun checkTop() {
        if (lockShowing) return
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val top = try {
            am.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
        } catch (e: Exception) { null } ?: return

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

    @Suppress("DEPRECATION")
    private fun goForeground() {
        val n: Notification = try {
            val b = Notification.Builder(this)
                .setContentTitle("JRFB MDM Lite")
                .setContentText("ป้องกันแอปทำงานอยู่")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
            b.build()
        } catch (e: Exception) {
            Notification()
        }
        try { startForeground(NID, n) } catch (e: Exception) {}
    }
}
