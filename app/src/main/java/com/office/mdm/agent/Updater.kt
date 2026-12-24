package com.office.mdm.agent

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.office.mdm.BuildConfig
import com.office.mdm.toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * ตรวจ/ดาวน์โหลดอัปเดตจาก GitHub Releases แล้วติดตั้งผ่าน PackageInstaller
 *  - Android 12+ : อัปเดตตัวเองเงียบ ไม่ต้องกดอะไร (UPDATE_PACKAGES_WITHOUT_USER_ACTION)
 *  - ต่ำกว่านั้น / ระบบไม่ยอม : ขึ้นหน้าต่าง "ติดตั้ง" ให้กดยืนยันครั้งเดียว
 */
object Updater {

    private const val TAG = "Updater"
    private const val REPO = "DJJStudio/JRFB-MDM"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Info(val tag: String, val apkUrl: String, val notes: String)

    /** ช่วงเวลาที่ Kiosk ต้องปล่อยหน้าต่างตัวติดตั้งให้ขึ้น (ตอนระบบขอให้กดยืนยัน) */
    @Volatile var promptUntil = 0L

    /** ผลการติดตั้ง (error=null คือสำเร็จ/รอผู้ใช้กด) — ใช้ส่งกลับไปบอก Admin */
    @Volatile var onResult: ((String?) -> Unit)? = null

    /** callback บน UI thread: info=null เมื่อไม่มีอัปเดตใหม่, error != null เมื่อผิดพลาด */
    fun check(ctx: Context, cb: (info: Info?, error: String?) -> Unit) {
        val post = { i: Info?, e: String? ->
            android.os.Handler(ctx.mainLooper).post { cb(i, e) }
        }
        thread(name = "mdm-update-check") {
            try {
                val json = httpGet(API)
                val o = JSONObject(json)
                val tag = o.getString("tag_name")
                val ver = tag.removePrefix("v")
                val assets = o.getJSONArray("assets")
                var apk = ""
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.getString("name")
                    // แอปเต็มต้องเอา jrfb-mdm.apk ไม่ใช่ jrfb-mdm-lite.apk (GitHub เรียง lite มาก่อน)
                    if (name.endsWith(".apk", true) && !name.contains("lite", true)) {
                        apk = a.getString("browser_download_url"); break
                    }
                }
                when {
                    apk.isEmpty() -> post(null, "release ล่าสุดยังไม่มีไฟล์ APK")
                    ver == BuildConfig.VERSION_NAME -> post(null, null) // เวอร์ชันล่าสุดแล้ว
                    else -> post(Info(tag, apk, o.optString("body", "")), null)
                }
            } catch (e: Exception) {
                post(null, e.message ?: e.toString())
            }
        }
    }

    /** ดาวน์โหลด APK แล้วติดตั้ง; onProgress(percent) และ onDone(error?) บน UI thread */
    fun downloadAndInstall(ctx: Context, url: String, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        val ui = android.os.Handler(ctx.mainLooper)
        thread(name = "mdm-update-dl") {
            try {
                val file = File(ctx.cacheDir, "update.apk")
                var conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000; conn.readTimeout = 30000
                conn.connect()
                // GitHub redirect ไป codeload / objects — ตาม redirect เอง
                if (conn.responseCode in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    conn = URL(loc).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000; conn.readTimeout = 30000
                    conn.connect()
                }
                val total = conn.contentLength
                conn.inputStream.use { input ->
                    file.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var read = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); read += n
                            if (total > 0) ui.post { onProgress((read * 100 / total).toInt()) }
                        }
                    }
                }
                conn.disconnect()
                if (total > 0 && file.length() != total.toLong()) throw java.io.IOException("ดาวน์โหลดไม่ครบ")
                installFile(ctx, file)
                ui.post { onDone(null) }
            } catch (e: Exception) {
                ui.post { onDone(e.message ?: e.toString()) }
            }
        }
    }

    /** ส่ง APK เข้า PackageInstaller — ผลจริงมาที่ [InstallReceiver] */
    private fun installFile(ctx: Context, file: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            file.inputStream().use { inp ->
                s.openWrite("base.apk", 0, file.length()).use { out -> inp.copyTo(out); s.fsync(out) }
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val sender = PendingIntent.getBroadcast(ctx, id,
                Intent(ctx, InstallReceiver::class.java), flags).intentSender
            s.commit(sender)
        }
    }

    /** ปุ่ม "ตรวจหาอัปเดต" — ใช้ได้ทั้งหน้าเครื่องพนักงานและหน้า Admin */
    fun prompt(act: android.app.Activity) {
        act.toast("กำลังตรวจอัปเดต…")
        check(act) { info, err ->
            when {
                err != null -> act.toast("ตรวจอัปเดตไม่ได้: $err")
                info == null -> act.toast("ใช้เวอร์ชันล่าสุดแล้ว (${BuildConfig.VERSION_NAME})")
                else -> android.app.AlertDialog.Builder(act)
                    .setTitle("มีอัปเดต ${info.tag}")
                    .setMessage("เวอร์ชันนี้: ${BuildConfig.VERSION_NAME}\n\n" +
                        (if (info.notes.isBlank()) "ดาวน์โหลดและติดตั้งเวอร์ชันใหม่?" else info.notes.take(400)))
                    .setPositiveButton("อัปเดต") { _, _ -> install(act, info.apkUrl) }
                    .setNegativeButton("ภายหลัง", null)
                    .show()
            }
        }
    }

    private fun install(act: android.app.Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            act.toast("อนุญาต \"ติดตั้งแอปที่ไม่รู้จัก\" ให้ JRFB MDM ก่อน")
            runCatching {
                act.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${act.packageName}")))
            }
            return
        }
        act.toast("กำลังดาวน์โหลด…")
        var last = -1
        downloadAndInstall(act, url, { p ->
            val step = p / 25
            if (step != last) { last = step; if (p > 0) act.toast("ดาวน์โหลด $p%") }
        }, { err -> if (err != null) act.toast("อัปเดตไม่สำเร็จ: $err") else act.toast("กำลังติดตั้ง…") })
    }

    /**
     * สั่งจาก Admin: ตรวจ → ดาวน์โหลด → ติดตั้ง (ไม่มีหน้าจอ) — report(ok, ข้อความ) เรียกหลายครั้งตามขั้น
     * ok=false คือจบด้วยข้อผิดพลาด
     */
    fun remote(ctx: Context, report: (Boolean, String) -> Unit) {
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            report(false, "เครื่องนี้ยังไม่อนุญาต \"ติดตั้งแอปที่ไม่รู้จัก\" ให้ JRFB MDM — เปิดที่เครื่องครั้งเดียว " +
                "(หน้าตั้งค่า JRFB MDM > ตรวจหาอัปเดต)")
            return
        }
        check(ctx) { info, err ->
            when {
                err != null -> report(false, "ตรวจอัปเดตไม่ได้: $err")
                info == null -> report(true, "ใช้เวอร์ชันล่าสุดแล้ว (${BuildConfig.VERSION_NAME})")
                else -> {
                    report(true, "กำลังดาวน์โหลด ${info.tag} (เวอร์ชันนี้ ${BuildConfig.VERSION_NAME})…")
                    onResult = { e ->
                        if (e != null) report(false, "อัปเดตไม่สำเร็จ: $e")
                        else report(true, "เครื่องขอให้กดยืนยัน \"ติดตั้ง\" ที่หน้าจอ (Android ต่ำกว่า 12)")
                    }
                    downloadAndInstall(ctx, info.apkUrl, {}) { e ->
                        if (e != null) report(false, "อัปเดตไม่สำเร็จ: $e")
                        else report(true, "ดาวน์โหลดเสร็จ กำลังติดตั้ง ${info.tag} — การเชื่อมต่อจะหลุดสักครู่ แล้วเชื่อมต่อใหม่ได้")
                    }
                }
            }
        }
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "JRFB-MDM")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10000; c.readTimeout = 10000
        c.inputStream.use { return it.readBytes().toString(Charsets.UTF_8) }
    }

    /** ผลจาก PackageInstaller */
    class InstallReceiver : BroadcastReceiver() {
        override fun onReceive(ctx: Context, i: Intent) {
            val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val msg = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            Log.i(TAG, "install status=$status msg=$msg")
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    // ระบบไม่ยอมติดตั้งเงียบ → เปิดหน้าต่างยืนยัน (Kiosk ปล่อยให้ขึ้น 3 นาที)
                    promptUntil = SystemClock.uptimeMillis() + 180_000
                    @Suppress("DEPRECATION")
                    val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) {
                        confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { ctx.startActivity(confirm) }.onFailure { Log.w(TAG, "เปิดหน้ายืนยันไม่ได้", it) }
                    }
                    onResult?.invoke(null)
                }
                PackageInstaller.STATUS_SUCCESS -> Unit // แอปถูกแทนที่ — process นี้กำลังจะปิด
                else -> {
                    if (status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                        runCatching { ctx.toast("อัปเดตไม่สำเร็จ: ${msg ?: status}") }
                    }
                    onResult?.invoke(msg ?: "status $status")
                }
            }
        }
    }
}
