package com.office.mdm.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.office.mdm.Prefs
import com.office.mdm.dp
import com.office.mdm.realMetrics
import com.office.mdm.toast
import java.util.Locale

/**
 * รับคำสั่งควบคุมจาก Admin แล้วจำลองการแตะ/ปัด/กดปุ่ม ผ่าน Accessibility API
 * พิกัดที่ได้รับเป็นสัดส่วน 0..1 ของหน้าจอ
 * นอกจากนี้ยังกด "ยอมรับ" กล่องขออนุญาตแชร์หน้าจอให้อัตโนมัติ
 * เพื่อให้ IT ดูจอเครื่องบริษัทได้ทันทีโดยผู้ใช้ไม่ต้องแตะเอง
 */
class RemoteInputService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RemoteInputService? = null
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var autoAcceptUntil = 0L

    // ---- app lock ----
    private var wm: WindowManager? = null
    private var lockView: View? = null
    private var lockedPkg: String? = null
    private val unlocked = HashMap<String, Long>()
    private var lastPkg: String? = null
    private var launcherPkgs: Set<String> = emptySet()
    private var imePkgs: Set<String> = emptySet()

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            unlocked.clear() // ปิดจอแล้วให้ล็อกแอปใหม่ทุกตัว
            removeLock()
            // IT ปลดโหมด Kiosk ไว้ชั่วคราว → ปิดจอแล้วล็อกกลับเอง
            if (Prefs.kioskOn(this@RemoteInputService) && Prefs.kioskSuspended(this@RemoteInputService)) {
                Kiosk.resume(this@RemoteInputService)
            }
        }
    }

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WindowManager::class.java)
        launcherPkgs = resolveLaunchers()
        imePkgs = resolveImePackages()
        runCatching { registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF)) }
        // บูตเครื่องใหม่ → โหมด Kiosk กลับมาล็อกเต็ม (ยกเลิกการปลดชั่วคราว)
        if (Prefs.kioskOn(this)) runCatching { Kiosk.resume(this) }
        // เริ่ม Agent อัตโนมัติเมื่อ Accessibility ถูกผูก (ระบบผูกให้เองตั้งแต่บูต)
        // วิธีนี้เชื่อถือได้กว่า BOOT_COMPLETED บนรอมที่ชอบฆ่าแอปพื้นหลัง
        if (Prefs.role(this) == "agent" && Prefs.agentEnabled(this) && AgentService.instance == null) {
            runCatching { AgentService.start(this) }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        removeLock()
        runCatching { unregisterReceiver(screenOff) }
        super.onDestroy()
    }

    @Volatile
    private var rebootUntil = 0L

    /**
     * รีบูตโดยไม่ต้องเป็น Device Owner — เปิดเมนูเพาเวอร์แล้วกด "รีสตาร์ท" ให้อัตโนมัติ
     * (ได้บนเครื่องส่วนใหญ่ที่เมนูเพาเวอร์เปิดให้ Accessibility อ่าน/กดได้)
     */
    fun rebootViaPowerMenu() {
        rebootUntil = SystemClock.uptimeMillis() + 9_000
        performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
        main.postDelayed({ clickRestart(0) }, 400)
    }

    private fun clickRestart(attempt: Int) {
        if (SystemClock.uptimeMillis() > rebootUntil) return
        val roots = ArrayList<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        runCatching { windows }.getOrNull()?.forEach { w -> w.root?.let { roots.add(it) } }
        for (root in roots) {
            // ปุ่ม "รีสตาร์ท/Restart" (รวมปุ่มยืนยันที่มักเขียนว่า restart/ตกลง)
            val r = find(root, listOf("restart", "reboot", "รีสตาร์ท", "เริ่มระบบใหม่", "รีบูต", "รีบูท"))
                ?: find(root, listOf("ตกลง", "ยืนยัน", "confirm"), exclude = "ปิดเครื่อง", buttonOnly = true)
            if (r != null) { click(r); main.postDelayed({ clickRestart(attempt + 1) }, 500); return }
        }
        if (attempt < 45) main.postDelayed({ clickRestart(attempt + 1) }, 200)
    }

    /** เริ่มโหมดกดยอมรับกล่องแชร์หน้าจออัตโนมัติ (มีผล ~20 วินาที) */
    fun armAutoAccept() {
        autoAcceptUntil = SystemClock.uptimeMillis() + 20_000
        main.post { confirmProjection(0) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString()
        if (SystemClock.uptimeMillis() < autoAcceptUntil && pkg?.contains("systemui") == true) {
            confirmProjection(0)
        }
        // Android 12+: ดึงแถบแจ้งเตือนลงมาจะได้แค่ TYPE_WINDOWS_CHANGED (หน้าต่าง systemui ได้โฟกัส)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED && Kiosk.active(this)) {
            if (SystemClock.uptimeMillis() >= autoAcceptUntil && shadeOpen()) enforceKiosk("com.android.systemui", "")
            return
        }
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != null) {
            if (Kiosk.active(this) && enforceKiosk(pkg, event.className?.toString() ?: "")) return
            checkAppLock(pkg)
        }
    }

    override fun onInterrupt() {}

    // ---------- โหมด Kiosk ----------

    private var lastKioskKick = 0L

    /**
     * แถบแจ้งเตือน/ตั้งค่าด่วนเปิดอยู่ไหม — ดูจากหน้าต่างระบบ (TYPE_SYSTEM) ที่ active และสูงเกินครึ่งจอ
     * (บางรอม เช่น Android 14 ของ Keyence หน้าต่างนี้ไม่มีชื่อ/อ่านแพ็กเกจไม่ได้ เลยเช็กจากชนิด+ขนาดแทน)
     */
    private fun shadeOpen(): Boolean {
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) return false   // หน้าล็อกจอก็เป็นหน้าต่างระบบเต็มจอ — ห้ามยุ่ง
        val screenH = resources.displayMetrics.heightPixels
        val ws = runCatching { windows }.getOrNull() ?: return false
        return ws.any { w ->
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
            if (!w.isActive && !w.isFocused) return@any false
            val r = android.graphics.Rect(); w.getBoundsInScreen(r)
            if (r.height() < screenH / 2) return@any false
            val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
            pkg == null || pkg.contains("systemui")
        }
    }

    /** บังคับโหมด Kiosk — คืน true ถ้าจัดการเหตุการณ์นี้แล้ว (ไม่ต้องเช็กล็อกแอปต่อ) */
    private fun enforceKiosk(pkg: String, cls: String): Boolean {
        // เมนูเพาเวอร์ (รีบูต/ปิดเครื่อง) — ปิดทิ้งทันที
        if (cls.contains("GlobalActions", ignoreCase = true)) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            return true
        }
        if (pkg == packageName || pkg in imePkgs) return false
        if (pkg.contains("permissioncontroller") || pkg == "android") return false // กล่องขอสิทธิ์/ระบบของแอปที่อนุญาต
        if (pkg.contains("systemui")) {
            // กล่อง "แชร์หน้าจอ" ตอน IT ดูจอระยะไกล — ห้ามกดย้อนกลับ ไม่งั้นกล่องถูกยกเลิกทุกครั้ง
            // กล่อง "อนุญาต USB debugging" ตอน IT เสียบสายลงแอป — ห้ามปิด
            if (cls.contains("UsbDebugging", ignoreCase = true) ||
                cls.contains("MediaProjection", ignoreCase = true) ||
                SystemClock.uptimeMillis() < autoAcceptUntil) return true
            // แถบแจ้งเตือน/ตั้งค่าด่วน (เปิด-ปิด WiFi) — พับกลับ (ยกเว้นหน้าล็อกจอ)
            val km = getSystemService(android.app.KeyguardManager::class.java)
            if (km?.isKeyguardLocked != true) {
                // บางรอม (เช่น Keyence Android 14) ปฏิเสธคำสั่งพับแถบ → ใช้ปุ่มย้อนกลับแทน
                val ok = Build.VERSION.SDK_INT >= 31 && performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
                if (!ok) performGlobalAction(GLOBAL_ACTION_BACK)
            }
            return true
        }
        val allowed = Prefs.kioskApps(this)
        if (pkg in allowed) return false
        // หน้าต่าง "ติดตั้ง/อัปเดต" ของระบบ — แอปที่อนุญาต (เช่น OneBiz) อัปเดตตัวเองผ่านหน้านี้
        // ปล่อยได้: ติดตั้งได้เฉพาะแอปที่ IT เปิด "ติดตั้งแอปที่ไม่รู้จัก" ไว้ให้แล้ว
        // (หน้าตั้งค่าที่ใช้เปิดสิทธิ์นั้นยังถูก Kiosk ปิดอยู่)
        if (pkg.contains("packageinstaller")) return false
        // กล่องแนะนำรหัสผ่าน (Autofill) ที่ฝังบนคีย์บอร์ด ตอนกดช่อง password — ไม่ใช่แอป
        if (pkg.contains("ext.services") || pkg.contains("autofill", ignoreCase = true)) return false
        // หน้าต่างที่ active จริงยังเป็นแอปที่อนุญาต → เหตุการณ์มาจาก popup/ส่วนฝัง ไม่ต้องดีด
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        if (activePkg != null && activePkg != pkg &&
            (activePkg == packageName || activePkg in allowed || activePkg in imePkgs)) {
            // กันพลาด: ถ้าอีกครู่แอปนั้นกลายเป็นหน้าต่างหลักจริง ค่อยดีด
            main.postDelayed({
                val now = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
                if (now == pkg && Kiosk.active(this)) enforceKiosk(pkg, cls)
            }, 600)
            return false
        }
        // แอปที่ไม่อนุญาต (รวมถึงการตั้งค่า/หน้าโฮมเดิม) → ดีดกลับหน้า Kiosk
        val now = SystemClock.uptimeMillis()
        if (now - lastKioskKick > 700) {
            lastKioskKick = now
            runCatching {
                startActivity(Intent(this, KioskActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
            }
        }
        return true
    }

    // ---------- ล็อกแอป (ต้องใส่รหัสก่อนเปิด) ----------

    private fun resolveLaunchers(): Set<String> = runCatching {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        packageManager.queryIntentActivities(i, 0)
            // การตั้งค่ามี FallbackHome (หน้าโฮมชั่วคราวตอนบูต) — ห้ามนับเป็น launcher
            // ไม่งั้นแอปการตั้งค่าจะไม่ถูกล็อกเลยแม้จะติ๊กไว้
            .filter { !it.activityInfo.name.endsWith("FallbackHome") && it.activityInfo.packageName != "com.android.settings" }
            .map { it.activityInfo.packageName }.toSet()
    }.getOrDefault(emptySet())

    /** แพ็กเกจของคีย์บอร์ด (IME) ทั้งหมด — ต้องข้าม ไม่งั้นแป้นพิมพ์เด้งขึ้นจะทำให้ล็อกวนไม่เลิก */
    private fun resolveImePackages(): Set<String> = runCatching {
        getSystemService(InputMethodManager::class.java)
            .inputMethodList.map { it.packageName }.toSet()
    }.getOrDefault(emptySet())

    private fun checkAppLock(pkg: String) {
        if (pkg.isEmpty() || pkg == packageName) return   // แอป/หน้าล็อกของเราเอง
        if (pkg in imePkgs) return                        // คีย์บอร์ดเด้งขึ้น -> คงหน้าล็อกไว้
        if (pkg.contains("systemui")) return              // แถบสถานะ/ปุ่มนำทาง/ไดอะล็อกระบบ
        // ถึงหน้าต่างของแอปจริง ๆ แล้ว
        if (lockView != null) {
            if (pkg == lockedPkg) return                  // ยังอยู่แอปที่ล็อก -> คงหน้าล็อก
            removeLock()                                  // เปลี่ยนไปแอปอื่น -> เอาหน้าล็อกเดิมออก
        }
        // ออกจากแอปเดิม (รวมถึงกลับหน้าโฮม) -> ล็อกใหม่รอบหน้า
        // เดิมเช็กหน้าโฮมแล้ว return ก่อนบรรทัดนี้ ทำให้ปลดรหัสครั้งเดียวแล้วไม่ล็อกอีกจนปิดจอ
        lastPkg?.let { if (it != pkg) unlocked.remove(it) }
        lastPkg = pkg
        if (pkg in launcherPkgs) return
        val locked = Prefs.lockedApps(this)
        if (pkg in locked && !unlocked.containsKey(pkg)) showLock(pkg)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(this))
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private fun showLock(pkg: String) {
        if (lockView != null) return
        val appName = runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D1117"))
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        root.addView(TextView(this).apply { text = "🔒"; textSize = 48f; gravity = Gravity.CENTER })
        root.addView(TextView(this).apply {
            text = "$appName ถูกล็อก\nใส่รหัสผ่านเพื่อเปิด"
            setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(16))
        })
        val et = EditText(this).apply {
            hint = "รหัสผ่าน"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
            width = dp(240)
        }
        root.addView(et)
        val msg = TextView(this).apply { setTextColor(Color.parseColor("#F85149")); textSize = 13f }
        root.addView(msg)
        root.addView(Button(this).apply {
            text = "ปลดล็อก"; isAllCaps = false
            setOnClickListener {
                if (Prefs.checkPin(this@RemoteInputService, et.text.toString())) {
                    unlocked[pkg] = SystemClock.uptimeMillis()
                    removeLock()
                } else {
                    msg.text = "รหัสผ่านไม่ถูกต้อง"; et.setText("")
                }
            }
        })
        root.addView(Button(this).apply {
            text = "ยกเลิก (กลับหน้าหลัก)"; isAllCaps = false
            setOnClickListener { performGlobalAction(GLOBAL_ACTION_HOME); removeLock() }
        })

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.OPAQUE
        ).apply {
            dimAmount = 1f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        runCatching {
            wm?.addView(root, lp)
            lockView = root
            lockedPkg = pkg
        }.onFailure { toast("แสดงหน้าล็อกแอปไม่ได้ (เปิดสิทธิ์ 'แสดงทับแอปอื่น' ให้ JRFB MDM)") }
    }

    private fun removeLock() {
        lockView?.let { v -> runCatching { wm?.removeView(v) } }
        lockView = null
        lockedPkg = null
    }

    // ---------- กดยอมรับกล่อง MediaProjection อัตโนมัติ ----------

    private fun confirmProjection(attempt: Int) {
        if (SystemClock.uptimeMillis() > autoAcceptUntil) return
        // กล่องแชร์หน้าจออาจอยู่คนละ window จึงค้นทุก window ไม่ใช่แค่ active
        val roots = ArrayList<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots.add(it) }
        runCatching { windows }.getOrNull()?.forEach { w -> w.root?.let { roots.add(it) } }
        for (root in roots) {
            // ขั้นที่ 1: ถ้าตัวเลือกยังเป็น "แอปเดียว" ให้สลับเป็น "ทั้งหน้าจอ"
            val singleHdr = find(root, listOf("single app", "one app", "แอปเดียว"), exclude = "entire")
            if (singleHdr != null) {
                val entireOpt = find(root, listOf("entire screen", "ทั้งหน้าจอ"))
                click(entireOpt ?: singleHdr) // มี option = เมนูเปิดอยู่ → เลือก; ไม่มี = เปิดเมนู
                break
            }
            // ขั้นที่ 2: เลือกทั้งหน้าจอแล้ว → กดปุ่มเริ่ม
            val start = find(
                root,
                listOf("start now", "share screen", "start recording", "start", "allow", "เริ่มเลย", "แชร์หน้าจอ", "เริ่ม", "อนุญาต"),
                exclude = "entire", buttonOnly = true
            )
            if (start != null) { click(start); autoAcceptUntil = 0L; break }
        }
        if (autoAcceptUntil != 0L && attempt < 90) main.postDelayed({ confirmProjection(attempt + 1) }, 200)
    }

    private fun find(
        node: AccessibilityNodeInfo?, words: List<String>,
        exclude: String? = null, buttonOnly: Boolean = false
    ): AccessibilityNodeInfo? {
        if (node == null) return null
        val t = (node.text?.toString() ?: "").lowercase(Locale.ROOT)
        val d = (node.contentDescription?.toString() ?: "").lowercase(Locale.ROOT)
        val hay = "$t $d"
        val okExclude = exclude == null || !hay.contains(exclude)
        val okButton = !buttonOnly || (node.className?.toString()?.contains("Button") == true)
        if (okExclude && okButton && node.isVisibleToUser && words.any { hay.contains(it) }) return node
        for (i in 0 until node.childCount) {
            find(node.getChild(i), words, exclude, buttonOnly)?.let { return it }
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo?) {
        var n = node
        while (n != null) {
            if (n.isClickable) { n.performAction(AccessibilityNodeInfo.ACTION_CLICK); return }
            n = n.parent
        }
        node?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun px(nx: Double, ny: Double): PointF {
        val m = realMetrics(this)
        return PointF(
            (nx.coerceIn(0.0, 1.0) * (m.widthPixels - 1)).toFloat(),
            (ny.coerceIn(0.0, 1.0) * (m.heightPixels - 1)).toFloat()
        )
    }

    private fun stroke(path: Path, durationMs: Long) {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(g, null, null)
    }

    fun tap(x: Double, y: Double) {
        val p = px(x, y)
        stroke(Path().apply { moveTo(p.x, p.y) }, 60)
    }

    fun longPress(x: Double, y: Double) {
        val p = px(x, y)
        stroke(Path().apply { moveTo(p.x, p.y) }, 900)
    }

    fun swipe(x1: Double, y1: Double, x2: Double, y2: Double, ms: Long) {
        val a = px(x1, y1)
        val b = px(x2, y2)
        stroke(Path().apply { moveTo(a.x, a.y); lineTo(b.x, b.y) }, ms.coerceIn(50, 5000))
    }

    fun global(k: String) {
        val action = when (k) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock" -> GLOBAL_ACTION_LOCK_SCREEN
            "power" -> GLOBAL_ACTION_POWER_DIALOG
            else -> return
        }
        performGlobalAction(action)
    }

    /** ต่อข้อความเข้าไปในช่องที่กำลังโฟกัส ("\b" = ลบ 1 ตัว) */
    fun typeText(s: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val cur = if (node.isShowingHintText) "" else (node.text?.toString() ?: "")
        val next = if (s == "\b") cur.dropLast(1) else cur + s
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }
}
