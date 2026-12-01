package com.office.mdm.lite

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * ตรวจเวอร์ชันล่าสุดจาก GitHub Releases (ไม่พึ่ง AndroidX ให้รันบนเครื่องเก่าได้)
 * คืนค่า tag ล่าสุด + ลิงก์ดาวน์โหลด APK ของ Lite
 */
object Updater {
    private const val REPO = "DJJStudio/JRFB-MDM"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES = "https://github.com/$REPO/releases/latest"

    data class Info(val tag: String, val apkUrl: String?)

    /** เรียกใน background thread ให้เอง; cb ถูกเรียกจาก background — ผู้เรียกต้อง post ไป UI เอง */
    fun check(ctx: Context, cb: (Info?) -> Unit) {
        Thread {
            val info = try {
                // บังคับ TLSv1.2 + ใบรับรองครบ ไม่งั้นบน Android 5.x handshake กับ api.github.com จะล้ม
                val sf = SecureDownload.tlsFactory(ctx)
                val c = (URL(API).openConnection() as HttpURLConnection).apply {
                    if (this is HttpsURLConnection) sslSocketFactory = sf
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "JRFB-MDM-Lite")
                }
                val txt = c.inputStream.bufferedReader().use { it.readText() }
                val o = JSONObject(txt)
                val tag = o.optString("tag_name")
                var url: String? = null
                val arr = o.optJSONArray("assets")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val a = arr.getJSONObject(i)
                        val n = a.optString("name")
                        if (n.contains("lite", true) && n.endsWith(".apk", true)) {
                            url = a.optString("browser_download_url"); break
                        }
                    }
                }
                if (tag.isNotEmpty()) Info(tag, url) else null
            } catch (e: Exception) {
                null
            }
            cb(info)
        }.start()
    }
}
