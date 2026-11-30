package com.office.mdm.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PointF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.office.mdm.realMetrics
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

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    /** เริ่มโหมดกดยอมรับกล่องแชร์หน้าจออัตโนมัติ (มีผล ~20 วินาที) */
    fun armAutoAccept() {
        autoAcceptUntil = SystemClock.uptimeMillis() + 20_000
        main.post { confirmProjection(0) }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (SystemClock.uptimeMillis() < autoAcceptUntil &&
            event?.packageName?.toString()?.contains("systemui") == true
        ) {
            confirmProjection(0)
        }
    }

    override fun onInterrupt() {}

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
