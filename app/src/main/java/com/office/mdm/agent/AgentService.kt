package com.office.mdm.agent

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.office.mdm.MDM_PORT
import com.office.mdm.NSD_TYPE
import com.office.mdm.Prefs
import com.office.mdm.R
import com.office.mdm.Conn
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Service หลักของเครื่องพนักงาน
 * - เปิด TCP server port 8765 ให้ Admin เชื่อมต่อ (ต้องยืนยันด้วย PIN)
 * - ประกาศตัวในเครือข่ายด้วย NSD (mDNS) ให้ Admin ค้นหาเจอเอง
 * - แสดง notification ตลอดเวลาที่ทำงาน เพื่อให้ผู้ใช้รู้ว่าเครื่องถูกจัดการอยู่
 */
class AgentService : Service() {

    companion object {
        const val ACTION_PROJECTION = "com.office.mdm.PROJECTION"
        const val ACTION_PROJECTION_DENIED = "com.office.mdm.PROJECTION_DENIED"
        private const val CH_AGENT = "agent"
        private const val CH_ASK = "ask"
        private const val NID = 1
        private const val NID_ASK = 2
        private const val TAG = "AgentService"

        @Volatile
        var instance: AgentService? = null

        fun start(c: Context) =
            ContextCompat.startForegroundService(c, Intent(c, AgentService::class.java))
    }

    @Volatile
    var capturer: ScreenCapturer? = null
    val sessions = CopyOnWriteArrayList<AgentSession>()

    private var server: ServerSocket? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var web: WebServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannels()
        goForeground()
        thread(name = "mdm-server") { serve() }
        web = WebServer(this).also { it.start() }
        registerNsd()
        acquireWifiLock()
        blockUninstallIfDeviceOwner()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PROJECTION -> {
                val code = intent.getIntExtra("code", 0)
                val data = IntentCompat.getParcelableExtra(intent, "data", Intent::class.java)
                if (data != null) startCapture(code, data) else goForeground()
            }
            ACTION_PROJECTION_DENIED -> {
                goForeground()
                sessions.forEach { it.onScreenDenied() }
            }
            else -> goForeground()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        runCatching { server?.close() }
        runCatching { web?.stop() }
        sessions.forEach { it.close() }
        capturer?.release()
        capturer = null
        nsdListener?.let { l -> runCatching { getSystemService(NsdManager::class.java).unregisterService(l) } }
        runCatching { wifiLock?.release() }
        super.onDestroy()
    }

    // ---------------- screen capture ----------------

    private fun startCapture(code: Int, data: Intent) {
        capturer?.release()
        capturer = null
        try {
            goForeground(capturing = true) // Android 14+: ต้องเป็น FGS type mediaProjection ก่อน getMediaProjection
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = mpm.getMediaProjection(code, data) ?: run { goForeground(); return }
            capturer = ScreenCapturer(this, mp) {
                capturer = null
                goForeground()
                sessions.forEach { it.onScreenStopped() }
            }
            getSystemService(NotificationManager::class.java).cancel(NID_ASK)
            sessions.forEach { it.onScreenReady() }
        } catch (e: Exception) {
            Log.e(TAG, "startCapture", e)
            goForeground()
            sessions.forEach { it.onScreenDenied() }
        }
    }

    /**
     * Admin ขอดูหน้าจอ: เครื่องเป็นของบริษัท จึงกดยอมรับให้อัตโนมัติผ่าน Accessibility
     * โดยผู้ใช้ไม่ต้องแตะเอง ถ้า Accessibility ยังไม่เปิดจะ fallback เป็นแจ้งเตือนให้กดยอมรับ
     */
    fun requestScreen(s: AgentSession) {
        val cap = capturer
        if (cap != null) {
            cap.addViewer(s)
            return
        }
        s.send("screen_wait")
        val i = Intent(this, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val a11y = RemoteInputService.instance
        if (a11y != null) {
            a11y.armAutoAccept() // กดยอมรับกล่องแชร์หน้าจอให้เองทันที
            runCatching { startActivity(i) }
        } else {
            runCatching { startActivity(i) }
            notifyAsk(i)
        }
    }

    /**
     * ใช้โดย web server (เรียกจาก background thread): ทำให้มีการจับภาพหน้าจอ
     * ถ้ายังไม่มี จะทริกเกอร์ projection + กดยอมรับอัตโนมัติ แล้วรอจนพร้อม (สูงสุด ~15 วิ)
     */
    fun ensureScreen(): ScreenCapturer? {
        capturer?.let { return it }
        val i = Intent(this, ProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val a11y = RemoteInputService.instance
        if (a11y != null) {
            a11y.armAutoAccept()
            runCatching { startActivity(i) }
        } else {
            runCatching { startActivity(i) }
            notifyAsk(i)
        }
        var n = 0
        while (capturer == null && n < 150) { Thread.sleep(100); n++ }
        return capturer
    }

    /**
     * ปลดล็อก/ปลุกหน้าจอจากระยะไกล
     * - ปลุกจอด้วย wakelock
     * - ถ้าเป็น Device Owner จะปิด keyguard ให้เลย (เครื่องที่ไม่ตั้ง PIN)
     * - เปิดหน้า WakeUnlockActivity เพื่อปัดปลดล็อก (ล็อกแบบ None/ปัด)
     */
    @Suppress("DEPRECATION")
    fun unlockScreen() {
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            val wl = pm.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "mdm:wake"
            )
            wl.acquire(5000)
            wl.release()
        }
        runCatching {
            val dpm = getSystemService(DevicePolicyManager::class.java)
            val admin = ComponentName(this, AdminReceiver::class.java)
            if (dpm.isDeviceOwnerApp(packageName) || dpm.isProfileOwnerApp(packageName)) {
                dpm.setKeyguardDisabled(admin, true) // ปิดล็อกจอ (เฉพาะเครื่องที่ไม่มีรหัสผ่าน)
            }
        }
        runCatching {
            startActivity(
                Intent(this, WakeUnlockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_HISTORY)
            )
        }
    }

    /**
     * รีบูตเครื่องจากระยะไกล — ได้เฉพาะเมื่อแอปเป็น Device Owner (เครื่องบริษัทที่ตั้งผ่าน adb)
     * คืน true ถ้าสั่งรีบูตสำเร็จ (เครื่องจะรีสตาร์ต), false ถ้าไม่ใช่ Device Owner
     */
    fun rebootDevice(): Boolean = try {
        val dpm = getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(this, AdminReceiver::class.java)
        when {
            // ทางที่ 1: เป็น Device Owner → รีบูตตรงๆ ชัวร์สุด
            Build.VERSION.SDK_INT >= 24 && dpm.isDeviceOwnerApp(packageName) -> {
                dpm.reboot(admin); true
            }
            // ทางที่ 2: ไม่ใช่ Device Owner → ใช้ Accessibility กดเมนูเพาเวอร์ > รีสตาร์ท ให้เอง
            RemoteInputService.instance != null -> {
                RemoteInputService.instance?.rebootViaPowerMenu(); true
            }
            else -> false
        }
    } catch (e: Exception) { Log.w(TAG, "reboot: ${e.message}"); false }

    @SuppressLint("MissingPermission")
    private fun notifyAsk(i: Intent) {
        val pi = PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CH_ASK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("IT ขอดูหน้าจอเครื่องนี้")
            .setContentText("แตะเพื่ออนุญาตการแชร์หน้าจอ")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(NID_ASK, n) }
    }

    // ---------------- server ----------------

    private fun serve() {
        try {
            val ss = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(MDM_PORT))
            }
            server = ss
            while (!ss.isClosed) {
                val sock = ss.accept()
                val sess = AgentSession(this, Conn(sock))
                sessions.add(sess)
                sess.start()
            }
        } catch (e: Exception) {
            Log.w(TAG, "server stopped: ${e.message}")
        }
    }

    fun onSessionClosed(s: AgentSession) {
        sessions.remove(s)
        capturer?.removeViewer(s)
        goForeground(capturing = capturer != null)
    }

    // ---------------- foreground notification ----------------

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_AGENT, "JRFB MDM Agent", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ASK, "คำขอจาก IT", NotificationManager.IMPORTANCE_HIGH)
        )
    }

    fun goForeground(capturing: Boolean = capturer != null) {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, AgentSetupActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val connected = sessions.size
        val text = when {
            capturing && connected > 0 -> "IT กำลังเชื่อมต่อ ($connected) • แชร์หน้าจออยู่"
            connected > 0 -> "IT กำลังเชื่อมต่อ ($connected)"
            capturing -> "อนุญาตแชร์หน้าจอแล้ว • พร้อมให้ IT เชื่อมต่อ"
            else -> "พร้อมให้ IT เชื่อมต่อ"
        }
        val n: Notification = NotificationCompat.Builder(this, CH_AGENT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("เครื่องนี้อยู่ภายใต้การจัดการของ IT")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                (if (capturing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
        } else {
            if (capturing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        }
        try {
            ServiceCompat.startForeground(this, NID, n, type)
        } catch (e: Exception) {
            Log.e(TAG, "startForeground", e)
        }
    }

    // ---------------- misc ----------------

    private fun registerNsd() {
        val info = NsdServiceInfo().apply {
            serviceName = Prefs.deviceName(this@AgentService)
            serviceType = NSD_TYPE
            port = MDM_PORT
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(si: NsdServiceInfo) {}
            override fun onRegistrationFailed(si: NsdServiceInfo, code: Int) { Log.w(TAG, "nsd fail $code") }
            override fun onServiceUnregistered(si: NsdServiceInfo) {}
            override fun onUnregistrationFailed(si: NsdServiceInfo, code: Int) {}
        }
        runCatching {
            getSystemService(NsdManager::class.java).registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            nsdListener = l
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        runCatching {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "mdm:wifi").apply { acquire() }
        }
    }

    /** ถ้าตั้งเป็น Device Owner (ผ่าน adb) จะป้องกันไม่ให้ถอนการติดตั้งแอป */
    private fun blockUninstallIfDeviceOwner() {
        runCatching {
            val dpm = getSystemService(DevicePolicyManager::class.java)
            if (dpm.isDeviceOwnerApp(packageName)) {
                dpm.setUninstallBlocked(ComponentName(this, AdminReceiver::class.java), packageName, true)
            }
        }
    }
}
