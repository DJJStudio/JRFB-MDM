package com.office.mdm.lite

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * โหลดไฟล์แบบ HTTPS ที่ใช้ได้บน Android 5.x:
 *  - เชื่อถือ CA ของระบบ + ฝังใบรับรอง Let's Encrypt (ISRG Root X1/X2) ที่เครื่องเก่าไม่มี
 *    → โหลดจาก GitHub (ที่เด้งไป githubusercontent) ผ่าน
 *  - บังคับเปิด TLSv1.2 บนทุก socket (Android 5.x ปิดไว้โดยปริยายใน HttpsURLConnection)
 */
object SecureDownload {

    /** โหลด url ไปเก็บที่ dest (เรียกใน background thread); คืน true ถ้าสำเร็จ */
    fun download(ctx: Context, url: String, dest: File, onProgress: (Int) -> Unit): Boolean {
        return try {
            val sf = tlsFactory(ctx)
            var current = url
            var redirects = 0
            var conn: HttpURLConnection
            while (true) {
                conn = (URL(current).openConnection() as HttpURLConnection).apply {
                    if (this is HttpsURLConnection) sslSocketFactory = sf
                    connectTimeout = 15000
                    readTimeout = 20000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "JRFB-MDM-Lite")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (loc == null || ++redirects > 8) return false
                    current = loc
                    continue
                }
                if (code != 200) { conn.disconnect(); return false }
                break
            }
            val len = conn.contentLength
            conn.inputStream.use { inp ->
                FileOutputStream(dest).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    var n = inp.read(buf)
                    while (n > 0) {
                        out.write(buf, 0, n)
                        total += n
                        if (len > 0) onProgress((total * 100 / len).toInt())
                        n = inp.read(buf)
                    }
                }
            }
            conn.disconnect()
            dest.length() > 0
        } catch (e: Exception) {
            false
        }
    }

    /** สร้าง SSLSocketFactory ที่เชื่อถือ CA ระบบ + ISRG Root และบังคับ TLSv1.2 (ใช้ร่วมกับ Updater) */
    fun tlsFactory(ctx: Context): SSLSocketFactory {
        val cf = CertificateFactory.getInstance("X.509")
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        intArrayOf(R.raw.isrg_root_x1, R.raw.isrg_root_x2).forEachIndexed { i, res ->
            runCatching {
                ctx.resources.openRawResource(res).use { ks.setCertificateEntry("isrg$i", cf.generateCertificate(it)) }
            }
        }
        val extraTm = tmFrom(ks)
        val sysTm = tmFrom(null)
        val composite = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                try { sysTm.checkServerTrusted(chain, authType) }
                catch (e: Exception) { extraTm.checkServerTrusted(chain, authType) }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> =
                sysTm.acceptedIssuers + extraTm.acceptedIssuers
        }
        val sslCtx = SSLContext.getInstance("TLSv1.2")
        sslCtx.init(null, arrayOf<TrustManager>(composite), null)
        return Tls12SocketFactory(sslCtx.socketFactory)
    }

    private fun tmFrom(ks: KeyStore?): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        return tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    /** บังคับเปิด TLSv1.2/1.1 บนทุก socket ที่สร้าง */
    private class Tls12SocketFactory(private val d: SSLSocketFactory) : SSLSocketFactory() {
        private val protos = arrayOf("TLSv1.2", "TLSv1.1", "TLSv1")
        private fun enable(s: Socket): Socket {
            if (s is SSLSocket) runCatching { s.enabledProtocols = protos }
            return s
        }
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            enable(d.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = enable(d.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            enable(d.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = enable(d.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            enable(d.createSocket(address, port, localAddress, localPort))
    }
}
