package com.office.mdm.agent

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import com.office.mdm.CHUNK
import com.office.mdm.Conn
import com.office.mdm.Prefs
import com.office.mdm.T
import com.office.mdm.localIp
import com.office.mdm.obj
import com.office.mdm.sha256
import com.office.mdm.toJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread

/** การเชื่อมต่อจาก Admin 1 เครื่อง */
class AgentSession(private val svc: AgentService, private val conn: Conn) : Thread("mdm-session"), ScreenViewer {

    private var authed = false
    @Volatile private var wantScreen = false
    private var upload: OutputStream? = null
    private var uploadFile: File? = null
    private val nonce = UUID.randomUUID().toString()
    private val main = Handler(Looper.getMainLooper())

    override fun run() {
        try {
            conn.socket.soTimeout = 15_000
            send("hello", "name" to Prefs.deviceName(svc), "nonce" to nonce, "v" to 1)
            while (true) {
                val (t, b) = conn.read()
                if (!authed) {
                    if (!tryAuth(t, b)) break
                    continue
                }
                when (t) {
                    T.JSON -> handle(b.toJson())
                    T.BIN -> upload?.write(b)
                }
            }
        } catch (_: Exception) {
        } finally {
            close()
            svc.onSessionClosed(this)
        }
    }

    /** challenge-response: h = sha256(nonce + sha256(PIN)) — PIN ไม่ถูกส่งผ่านเครือข่ายตรงๆ */
    private fun tryAuth(t: Int, b: ByteArray): Boolean {
        val pinHash = Prefs.pinHash(svc)
        val o = if (t == T.JSON) b.toJson() else null
        if (pinHash.isNotEmpty() && o?.optString("t") == "auth" && o.optString("h") == sha256(nonce + pinHash)) {
            authed = true
            conn.socket.soTimeout = 60_000 // Admin ส่ง ping ทุก 15 วินาที
            send("auth_ok", "name" to Prefs.deviceName(svc))
            svc.goForeground()
            return true
        }
        Thread.sleep(1500) // หน่วงกันเดา PIN
        runCatching { send("auth_fail") }
        return false
    }

    private fun handle(o: JSONObject) {
        try {
            when (o.getString("t")) {
                "ping" -> send("pong")
                "info" -> conn.json(info())
                "get_config" -> conn.json(getConfig())
                "set_config" -> setConfig(o)
                "update" -> Updater.remote(svc) { ok, msg ->
                    // callback มาบน UI thread — ห้ามเขียน socket บน main
                    thread(name = "mdm-update-reply") {
                        runCatching { if (ok) send("ok", "op" to "update", "msg" to msg) else err(msg) }
                    }
                }

                // ----- หน้าจอ -----
                "screen_start" -> {
                    wantScreen = true
                    svc.requestScreen(this)
                }
                "screen_stop" -> {
                    wantScreen = false
                    svc.capturer?.removeViewer(this)
                }

                // ----- ควบคุม -----
                "tap" -> input { it.tap(o.getDouble("x"), o.getDouble("y")) }
                "long" -> input { it.longPress(o.getDouble("x"), o.getDouble("y")) }
                "swipe" -> input {
                    it.swipe(o.getDouble("x1"), o.getDouble("y1"), o.getDouble("x2"), o.getDouble("y2"), o.optLong("ms", 300))
                }
                "key" -> input { it.global(o.getString("k")) }
                "text" -> input { if (!it.typeText(o.getString("s"))) err("ไม่พบช่องพิมพ์ที่โฟกัสอยู่") }
                "lock" -> lock()
                "unlock" -> { svc.unlockScreen(); send("ok", "op" to "unlock") }
                "reboot" -> {
                    if (svc.rebootDevice()) send("ok", "op" to "reboot")
                    else err("รีบูตไม่ได้ — เปิด Accessibility ของ JRFB MDM หรือตั้งเป็น Device Owner")
                }

                // ----- ไฟล์ -----
                "ls" -> ls(o.getString("path"))
                "get" -> {
                    val path = o.getString("path")
                    thread(name = "mdm-get") { sendFile(path) }
                }
                "put" -> beginUpload(o.getString("path"))
                "put_end" -> endUpload()
                "rm" -> {
                    val f = File(o.getString("path"))
                    if (!(if (f.isDirectory) f.deleteRecursively() else f.delete())) throw IOException("ลบไม่สำเร็จ")
                    send("ok", "op" to "rm")
                }
                "mkdir" -> {
                    if (!File(o.getString("path")).mkdirs()) throw IOException("สร้างโฟลเดอร์ไม่สำเร็จ")
                    send("ok", "op" to "mkdir")
                }
                "rename" -> {
                    val f = File(o.getString("path"))
                    if (!f.renameTo(File(f.parentFile, o.getString("name")))) throw IOException("เปลี่ยนชื่อไม่สำเร็จ")
                    send("ok", "op" to "rename")
                }
            }
        } catch (e: Exception) {
            err(e.message ?: e.toString())
        }
    }

    // ---------------- คัดลอกการตั้งค่า ----------------

    private fun getConfig(): JSONObject = JSONObject().apply {
        put("t", "config")
        put("name", Prefs.deviceName(svc))
        put("kiosk_on", Prefs.kioskOn(svc))
        put("kiosk_apps", JSONArray(Prefs.kioskApps(svc).sorted()))
        put("locked_apps", JSONArray(Prefs.lockedApps(svc).sorted()))
        put("pin_hash", Prefs.pinHash(svc))
        put("recovery_hash", Prefs.recoveryHash(svc))
    }

    private fun JSONArray.toSet(): Set<String> = (0 until length()).map { getString(it) }.toSet()

    private fun setConfig(o: JSONObject) {
        val pm = svc.packageManager
        fun installed(p: String) = runCatching { pm.getPackageInfo(p, 0); true }.getOrDefault(false)
        val kiosk = o.optJSONArray("kiosk_apps")?.toSet()
        val locked = o.optJSONArray("locked_apps")?.toSet()
        val missing = ((kiosk ?: emptySet()) + (locked ?: emptySet())).filterNot { installed(it) }.sorted()
        kiosk?.let { Prefs.setKioskApps(svc, it) }
        locked?.let { Prefs.setLockedApps(svc, it) }
        if (o.optBoolean("copy_pin")) {
            o.optString("pin_hash").takeIf { it.isNotEmpty() }?.let { Prefs.setPinHash(svc, it) }
            o.optString("recovery_hash").takeIf { it.isNotEmpty() }?.let { Prefs.setRecoveryHash(svc, it) }
        }
        var kioskMsg = ""
        if (o.has("kiosk_on")) {
            val want = o.getBoolean("kiosk_on")
            if (want) kioskMsg = Kiosk.enable(svc)
            else if (Prefs.kioskOn(svc)) { Kiosk.disable(svc); kioskMsg = "ปิดโหมด Kiosk แล้ว" }
        }
        // หน้า Kiosk ที่เปิดค้างอยู่ → โหลดรายการแอปใหม่
        if (Kiosk.active(svc)) main.post {
            runCatching {
                svc.startActivity(android.content.Intent(svc, KioskActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
        send("ok", "op" to "set_config", "missing" to JSONArray(missing), "kiosk" to kioskMsg)
    }

    // ---------------- info ----------------

    private fun info(): JSONObject {
        val bm = svc.getSystemService(BatteryManager::class.java)
        val root = Environment.getExternalStorageDirectory()
        val st = StatFs(root.path)
        val dpm = svc.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(svc, AdminReceiver::class.java)
        return obj(
            "info",
            "name" to Prefs.deviceName(svc),
            "model" to "${Build.MANUFACTURER} ${Build.MODEL}",
            "android" to Build.VERSION.RELEASE,
            "sdk" to Build.VERSION.SDK_INT,
            "battery" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            "charging" to bm.isCharging,
            "free" to st.availableBytes,
            "total" to st.totalBytes,
            "ip" to localIp(),
            "root" to root.absolutePath,
            "a11y" to (RemoteInputService.instance != null),
            "screen" to (svc.capturer != null),
            "files" to Perms.hasFiles(svc),
            "admin" to dpm.isAdminActive(admin),
            "owner" to dpm.isDeviceOwnerApp(svc.packageName),
            "ver" to com.office.mdm.BuildConfig.VERSION_NAME,
        )
    }

    // ---------------- screen callbacks ----------------

    fun onScreenReady() {
        if (wantScreen) svc.capturer?.addViewer(this)
    }

    fun onScreenDenied() {
        if (wantScreen) runCatching { send("screen_denied") }
    }

    fun onScreenStopped() {
        if (wantScreen) runCatching { send("screen_stopped") }
    }

    override fun sendFrame(bytes: ByteArray) {
        try {
            conn.send(T.JPEG, bytes)
        } catch (e: Exception) {
            close()
        }
    }

    // ---------------- input ----------------

    private fun input(block: (RemoteInputService) -> Unit) {
        val s = RemoteInputService.instance
        if (s == null) {
            err("ยังไม่ได้เปิด Accessibility ของ JRFB MDM บนเครื่องนี้")
            return
        }
        main.post { runCatching { block(s) } }
    }

    private fun lock() {
        val dpm = svc.getSystemService(DevicePolicyManager::class.java)
        val admin = ComponentName(svc, AdminReceiver::class.java)
        when {
            dpm.isAdminActive(admin) -> dpm.lockNow()
            RemoteInputService.instance != null -> input { it.global("lock") }
            else -> throw IOException("ยังไม่ได้เปิด Device Admin")
        }
        send("ok", "op" to "lock")
    }

    // ---------------- files ----------------

    private fun ls(path: String) {
        val dir = File(path)
        val files = dir.listFiles()
            ?: throw IOException("เปิดโฟลเดอร์ไม่ได้: $path (ตรวจสิทธิ์ All files access บนเครื่องพนักงาน)")
        val arr = JSONArray()
        files.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).forEach {
            arr.put(
                JSONObject()
                    .put("n", it.name)
                    .put("d", it.isDirectory)
                    .put("s", if (it.isDirectory) 0 else it.length())
                    .put("m", it.lastModified())
            )
        }
        conn.json(obj("ls", "path" to dir.absolutePath, "items" to arr))
    }

    private fun sendFile(path: String) {
        try {
            val f = File(path)
            if (!f.isFile) throw IOException("ไม่พบไฟล์")
            send("file_begin", "name" to f.name, "size" to f.length(), "path" to f.absolutePath)
            val buf = ByteArray(CHUNK)
            FileInputStream(f).use { inp ->
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    conn.send(T.BIN, buf, 0, n)
                }
            }
            send("file_end", "name" to f.name)
        } catch (e: Exception) {
            runCatching { send("file_error", "msg" to (e.message ?: e.toString())) }
        }
    }

    private fun beginUpload(path: String) {
        endUploadQuietly()
        val f = File(path)
        f.parentFile?.mkdirs()
        upload = FileOutputStream(f)
        uploadFile = f
    }

    private fun endUpload() {
        val f = uploadFile
        upload?.close()
        upload = null
        uploadFile = null
        send("ok", "op" to "put", "name" to f?.name)
    }

    private fun endUploadQuietly() {
        runCatching { upload?.close() }
        upload = null
        uploadFile = null
    }

    // ---------------- helpers ----------------

    fun send(t: String, vararg kv: Pair<String, Any?>) = conn.json(obj(t, *kv))

    private fun err(msg: String) = runCatching { send("err", "msg" to msg) }

    fun close() {
        wantScreen = false
        endUploadQuietly()
        conn.close()
    }
}
