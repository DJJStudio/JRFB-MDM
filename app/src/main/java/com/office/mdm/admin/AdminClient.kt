package com.office.mdm.admin

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.office.mdm.Conn
import com.office.mdm.T
import com.office.mdm.obj
import com.office.mdm.sha256
import com.office.mdm.toJson
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** การเชื่อมต่อจากเครื่อง IT ไปยังเครื่องพนักงาน (ใช้ร่วมกันทุกหน้าจอฝั่ง Admin) */
object AdminClient {
    const val DISCONNECTED = -1

    @Volatile var conn: Conn? = null
        private set
    var deviceName = ""
        private set
    var host = ""
        private set

    private lateinit var app: Context
    private val io = Executors.newSingleThreadExecutor()
    private val pinger = Executors.newSingleThreadScheduledExecutor()

    /** listener(type, payload) ถูกเรียกบน network thread — type = DISCONNECTED เมื่อหลุด */
    val listeners = CopyOnWriteArrayList<(Int, ByteArray) -> Unit>()

    // สถานะดาวน์โหลด (บันทึกลง Download/OfficeMDM)
    @Volatile var transferBusy = false
    @Volatile var dlName = ""
    @Volatile var dlSize = 0L
    @Volatile var dlDone = 0L
    private var dlUri: Uri? = null
    private var dlOut: OutputStream? = null
    private var dlFile: java.io.File? = null   // Android 9 (ไม่มี MediaStore.Downloads) เขียนไฟล์ตรง ๆ

    init {
        pinger.scheduleWithFixedDelay({ conn?.let { c -> runCatching { c.json(obj("ping")) }.onFailure { c.close() } } }, 15, 15, TimeUnit.SECONDS)
    }

    /** เชื่อมต่อ + ยืนยัน PIN (เรียกจาก background thread) คืนชื่อเครื่อง */
    fun connect(ctx: Context, host: String, port: Int, pin: String): String {
        disconnect()
        app = ctx.applicationContext
        val s = Socket()
        s.connect(InetSocketAddress(host, port), 5000)
        s.soTimeout = 10_000
        val c = Conn(s)
        try {
            val hello = c.read().second.toJson()
            if (hello.optString("t") != "hello") throw IOException("ไม่ใช่เครื่อง JRFB MDM")
            c.json(obj("auth", "h" to sha256(hello.getString("nonce") + sha256(pin))))
            val r = c.read().second.toJson()
            if (r.optString("t") != "auth_ok") throw IOException("PIN ไม่ถูกต้อง")
            s.soTimeout = 0
            deviceName = r.optString("name", hello.optString("name"))
            this.host = host
            conn = c
            thread(name = "mdm-client") { readLoop(c) }
            return deviceName
        } catch (e: Exception) {
            c.close()
            throw e
        }
    }

    fun disconnect() {
        conn?.close()
        conn = null
    }

    val connected get() = conn?.closed == false

    fun send(o: JSONObject) {
        val c = conn ?: return
        io.execute { runCatching { c.json(o) }.onFailure { c.close() } }
    }

    fun send(t: String, vararg kv: Pair<String, Any?>) = send(obj(t, *kv))

    /** ส่งไฟล์ไปเครื่องพนักงาน */
    fun upload(uri: Uri, remotePath: String, onDone: (String?) -> Unit) {
        val c = conn ?: return onDone("ไม่ได้เชื่อมต่อ")
        transferBusy = true
        thread(name = "mdm-upload") {
            try {
                c.json(obj("put", "path" to remotePath))
                val buf = ByteArray(com.office.mdm.CHUNK)
                app.contentResolver.openInputStream(uri)!!.use { inp ->
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        c.send(T.BIN, buf, 0, n)
                    }
                }
                c.json(obj("put_end"))
                onDone(null)
            } catch (e: Exception) {
                onDone(e.message ?: e.toString())
            } finally {
                transferBusy = false
            }
        }
    }

    private fun readLoop(c: Conn) {
        try {
            while (true) {
                val (t, b) = c.read()
                if (t == T.BIN) {
                    dlOut?.write(b)
                    dlDone += b.size
                } else if (t == T.JSON) {
                    handleDownloadMsg(b.toJson())
                }
                listeners.forEach { runCatching { it(t, b) } }
            }
        } catch (_: Exception) {
        } finally {
            c.close()
            if (conn === c) conn = null
            finishDownload(false)
            listeners.forEach { runCatching { it(DISCONNECTED, ByteArray(0)) } }
        }
    }

    private fun handleDownloadMsg(o: JSONObject) {
        when (o.optString("t")) {
            "file_begin" -> {
                finishDownload(false)
                dlName = o.getString("name")
                dlSize = o.optLong("size")
                dlDone = 0
                if (android.os.Build.VERSION.SDK_INT < 29) {
                    // Android 9: โฟลเดอร์ Download สาธารณะ (ถ้าเขียนได้) ไม่งั้นโฟลเดอร์ของแอปเอง
                    @Suppress("DEPRECATION")
                    val pub = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "OfficeMDM")
                    val dir = if ((pub.isDirectory || pub.mkdirs()) && pub.canWrite()) pub
                        else java.io.File(app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "OfficeMDM").apply { mkdirs() }
                    val f = java.io.File(dir, dlName)
                    dlFile = f
                    dlOut = runCatching { f.outputStream() }.getOrNull()
                    return
                }
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, dlName)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/OfficeMDM")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                dlUri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                dlOut = dlUri?.let { app.contentResolver.openOutputStream(it) }
            }
            "file_end" -> finishDownload(true)
            "file_error" -> finishDownload(false)
        }
    }

    private fun finishDownload(ok: Boolean) {
        dlFile?.let { f ->
            runCatching { dlOut?.close() }
            dlOut = null; dlFile = null; transferBusy = false
            if (!ok) f.delete()
            return
        }
        val uri = dlUri ?: return
        runCatching { dlOut?.close() }
        dlOut = null
        dlUri = null
        transferBusy = false
        runCatching {
            if (ok) {
                app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } else {
                app.contentResolver.delete(uri, null, null)
            }
        }
    }
}
