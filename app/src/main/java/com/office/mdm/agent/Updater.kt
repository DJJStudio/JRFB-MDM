package com.office.mdm.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.office.mdm.BuildConfig
import com.office.mdm.toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** ตรวจ/ดาวน์โหลดอัปเดตจาก GitHub Releases แล้วเปิดตัวติดตั้ง */
object Updater {

    private const val REPO = "DJJStudio/JRFB-MDM"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"

    data class Info(val tag: String, val apkUrl: String, val notes: String)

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

    /** ดาวน์โหลด APK แล้วเปิดหน้าติดตั้ง; onProgress(percent) และ onDone(error?) บน UI thread */
    fun downloadAndInstall(ctx: Context, url: String, onProgress: (Int) -> Unit, onDone: (String?) -> Unit) {
        val ui = android.os.Handler(ctx.mainLooper)
        thread(name = "mdm-update-dl") {
            try {
                val file = File(ctx.cacheDir, "update.apk")
                var conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connect()
                // GitHub redirect ไป codeload / objects — ตาม redirect เอง
                if (conn.responseCode in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    conn = URL(loc).openConnection() as HttpURLConnection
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
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                val i = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ui.post { ctx.startActivity(i); onDone(null) }
            } catch (e: Exception) {
                ui.post { onDone(e.message ?: e.toString()) }
            }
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
        if (android.os.Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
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
        }, { err -> if (err != null) act.toast("อัปเดตไม่สำเร็จ: $err") })
    }

    private fun httpGet(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "JRFB-MDM")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 10000; c.readTimeout = 10000
        c.inputStream.use { return it.readBytes().toString(Charsets.UTF_8) }
    }
}
