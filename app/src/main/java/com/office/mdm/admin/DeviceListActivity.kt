package com.office.mdm.admin

import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.MDM_PORT
import com.office.mdm.MainActivity
import com.office.mdm.NSD_TYPE
import com.office.mdm.PW_INPUT
import com.office.mdm.Prefs
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.input
import com.office.mdm.row
import com.office.mdm.screen
import com.office.mdm.text
import com.office.mdm.toast
import com.office.mdm.vbox
import com.office.mdm.agent.WEB_PORT
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** หน้าแรกของเครื่อง IT: ค้นหาเครื่องพนักงานในเครือข่ายอัตโนมัติ หรือใส่ IP เอง */
class DeviceListActivity : AppCompatActivity() {

    data class Dev(val name: String, val host: String, val port: Int, val web: String? = null)

    private val keyencePort = 8080

    private val found = linkedMapOf<String, Dev>()
    private lateinit var list: LinearLayout
    private lateinit var scanStatus: TextView
    private val nsd by lazy { getSystemService(NsdManager::class.java) }
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadKnown()
        screen {
            text("JRFB MDM – IT Admin", 22f, true)
            text("แตะชื่อเครื่องเพื่อเชื่อมต่อ")
            scanStatus = text("กำลังค้นหาเครื่องในเครือข่าย…", 13f)
            list = vbox()
            button("🔄 ค้นหาใหม่") { restartDiscovery() }

            text("\nเชื่อมต่อด้วย IP", 17f, true)
            val ip = input("เช่น 192.168.1.50", Prefs.lastHosts(this@DeviceListActivity).firstOrNull() ?: "")
            button("เชื่อมต่อ") {
                val h = ip.text.toString().trim()
                if (h.isNotEmpty()) askPin(Dev(h, h, MDM_PORT))
            }
            val recent = Prefs.lastHosts(this@DeviceListActivity)
            if (recent.isNotEmpty()) {
                text("ล่าสุด:", 13f)
                recent.take(5).forEach { h -> button("🕘 $h") { askPin(Dev(h, h, MDM_PORT)) } }
            }

            text("\nสแกนข้าม VLAN (เลือกวง หรือพิมพ์วงอื่นเอง)", 17f, true)
            val sub = input("เช่น 192.168.88", "192.168.101")   // ค่าเริ่มต้น = วงหลัก
            button("🔎 สแกนวง 192.168.100") { sub.setText("192.168.100"); scanSubnet("192.168.100") }
            button("🔎 สแกนวง 192.168.101") { sub.setText("192.168.101"); scanSubnet("192.168.101") }
            button("🔎 สแกนวงที่พิมพ์เอง") {
                val p = sub.text.toString().trim().trimEnd('.')
                if (Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}$""").matches(p)) scanSubnet(p)
                else toast("ใส่ 3 ชุดแรกของ subnet เช่น 192.168.88")
            }
            text("ต้องให้ VLAN route ถึงกัน และเปิดพอร์ต $WEB_PORT/$MDM_PORT ระหว่างวง", 12f)

            text("")
            button("⬆️ ตรวจหาอัปเดตจาก GitHub (เวอร์ชันนี้ ${com.office.mdm.BuildConfig.VERSION_NAME})") {
                com.office.mdm.agent.Updater.prompt(this@DeviceListActivity)
            }
            button("เปลี่ยนโหมดเครื่อง") {
                Prefs.setRole(this@DeviceListActivity, null)
                startActivity(Intent(this@DeviceListActivity, MainActivity::class.java))
                finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        startDiscovery()
        probeKnown()
    }

    override fun onStop() {
        stopDiscovery()
        super.onStop()
    }

    // ---------------- เครื่องที่เคยเจอ (จำไว้ แม้ตอนนี้หลับ/ไม่ตอบ) ----------------

    private val known = linkedMapOf<String, Dev>()

    private fun loadKnown() {
        known.clear()
        val o = Prefs.knownDevices(this)
        o.keys().forEach { k ->
            val d = o.optJSONObject(k) ?: return@forEach
            known[k] = Dev(d.optString("name"), d.optString("host"), d.optInt("port", MDM_PORT),
                d.optString("web").ifEmpty { null })
        }
    }

    private fun saveKnown() {
        val o = JSONObject()
        known.forEach { (k, d) ->
            o.put(k, JSONObject().put("name", d.name).put("host", d.host).put("port", d.port).put("web", d.web ?: ""))
        }
        Prefs.setKnownDevices(this, o)
    }

    /** เจอเครื่อง (จากสแกน/ค้นหาอัตโนมัติ) → ขึ้นรายการ + จำไว้ (ต้องเรียกบน UI thread) */
    private fun addFound(key: String, d: Dev) {
        // ค้นหาอัตโนมัติใช้ IP เป็น key — กันซ้ำกับรายการที่จำไว้ของเครื่องเดียวกัน
        found[key] = d
        val old = known[key]
        // ชื่อจากสแกนที่ /ping ตอบไม่ทัน = IP — อย่าเอาไปทับชื่อจริงที่จำไว้
        val keep = if (old != null && d.name == d.host) d.copy(name = old.name) else d
        known[key] = keep
        if (keep != d) found[key] = keep
        saveKnown()
        renderList()
    }

    /** เช็กเครื่องที่จำไว้ทีละเครื่อง (2 รอบ ให้เวลาเครื่องที่ WiFi หลับตื่นขึ้นมาตอบ) */
    private fun probeKnown() {
        val targets = known.entries.filter { it.key !in found }.map { it.key to it.value }
        if (targets.isEmpty()) return
        thread {
            for (timeout in listOf(1500, 3000)) {
                val pool = Executors.newFixedThreadPool(16)
                targets.forEach { (k, d) ->
                    if (k in found) return@forEach
                    pool.execute {
                        val port = if (d.web != null) keyencePort else WEB_PORT
                        if (portOpen(d.host, port, timeout)) {
                            val dev = if (d.web != null) d.copy(name = keyenceName(d.host) ?: d.name)
                                else (probePing(d.host) ?: d)
                            runOnUiThread { addFound(k, dev) }
                        }
                    }
                }
                pool.shutdown()
                runCatching { pool.awaitTermination(30, TimeUnit.SECONDS) }
            }
        }
    }

    private fun renderList() {
        list.removeAllViews()
        val offline = known.filterKeys { it !in found }
        if (found.isEmpty() && offline.isEmpty()) {
            list.text("(ยังไม่พบ — ตรวจว่าเครื่องพนักงานเปิด Agent และอยู่ Wi-Fi เดียวกัน)", 13f)
        }
        found.forEach { (k, d) -> devButton(k, d, online = true) }
        if (offline.isNotEmpty()) {
            list.text("เครื่องที่เคยเจอ (ตอนนี้ไม่ตอบ — อาจจอดับ/WiFi หลับ ลองแตะเชื่อมต่อได้ · กดค้างเพื่อลบ)", 12f)
            offline.forEach { (k, d) -> devButton(k, d, online = false) }
        }
    }

    private fun devButton(key: String, d: Dev, online: Boolean) {
        val dot = if (online) "🟢" else "⚪"
        list.row {
            val b = if (d.web != null) {
                button("$dot 🟣 ${d.name}\n${d.host} · Keyence (เปิดเว็บ)") { openWeb(d.web) }
            } else {
                button("$dot 📱 ${d.name}\n${d.host}") { askPin(d) }
            }
            b.setOnLongClickListener {
                androidx.appcompat.app.AlertDialog.Builder(this@DeviceListActivity)
                    .setMessage("ลบ ${d.name} (${d.host}) ออกจากรายการที่จำไว้?")
                    .setPositiveButton("ลบ") { _, _ ->
                        known.remove(key); found.remove(key); saveKnown(); renderList()
                    }
                    .setNegativeButton("ยกเลิก", null).show()
                true
            }
        }
    }

    private fun openWeb(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            .onFailure { toast("เปิดเบราว์เซอร์ไม่ได้") }
    }

    private fun askPin(d: Dev) {
        askText("รหัสผ่านของ ${d.name}", "รหัสผ่าน", Prefs.savedPin(this, d.host), PW_INPUT) { pin ->
            toast("กำลังเชื่อมต่อ ${d.host}…")
            thread {
                try {
                    val name = AdminClient.connect(this, d.host, d.port, pin)
                    Prefs.savePin(this, d.host, pin)
                    Prefs.addHost(this, d.host)
                    runOnUiThread {
                        startActivity(Intent(this, DeviceActivity::class.java).putExtra("name", name))
                    }
                } catch (e: Exception) {
                    runOnUiThread { toast("เชื่อมต่อไม่สำเร็จ: ${e.message}") }
                }
            }
        }
    }

    // ---------------- สแกน subnet ข้าม VLAN ----------------

    @Volatile private var scanning = false

    private fun scanSubnet(prefix: String) {
        if (scanning) { toast("กำลังสแกนอยู่…"); return }
        scanning = true
        scanStatus.text = "กำลังสแกน $prefix.0/24 (JRFB $WEB_PORT + Keyence $keyencePort)…"
        thread {
            // สแกน 2 รอบ: รอบแรกเร็ว, รอบสองให้เวลานานขึ้นเฉพาะ IP ที่ยังไม่เจอ
            // (มือถือที่ Wi-Fi อยู่โหมดประหยัดพลังงานมักตอบช้ากว่า 0.4 วิ จนหลุดจากรายการ)
            val hit = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            for ((pass, timeout) in listOf(1 to 1000, 2 to 2500)) {
                if (pass == 2) runOnUiThread { scanStatus.text = "สแกน $prefix.0/24 รอบสอง (เครื่องที่ตอบช้า)…" }
                val pool = Executors.newFixedThreadPool(64)
                for (i in 1..254) {
                    val ip = "$prefix.$i"
                    if (ip in hit) continue
                    pool.execute { if (probeHost(ip, timeout)) hit.add(ip) }
                }
                pool.shutdown()
                runCatching { pool.awaitTermination(60, TimeUnit.SECONDS) }
            }
            runOnUiThread {
                scanning = false
                scanStatus.text = "สแกน $prefix.0/24 เสร็จ — พบรวม ${found.size} เครื่อง (แตะเพื่อเชื่อมต่อ)"
            }
        }
    }

    private fun portOpen(ip: String, port: Int, timeout: Int) = try {
        Socket().use { s -> s.connect(InetSocketAddress(ip, port), timeout) }; true
    } catch (_: Exception) { false }

    /** เช็ก IP เดียว: JRFB MDM (6606) ก่อน ไม่ใช่ค่อยเช็ก Keyence (8080) — คืน true ถ้าเจอ */
    private fun probeHost(ip: String, timeout: Int): Boolean {
        if (portOpen(ip, WEB_PORT, timeout)) {
            // พอร์ตเปิดแต่ /ping ตอบช้า/พัง ก็ยังโชว์ (ใช้ IP เป็นชื่อ) ไม่ทิ้งเครื่อง
            val dev = probePing(ip) ?: probePing(ip) ?: Dev(ip, ip, MDM_PORT)
            runOnUiThread { addFound(ip, dev) }
            return true
        }
        if (portOpen(ip, keyencePort, timeout)) {
            val name = keyenceName(ip) ?: "Keyence $ip"
            runOnUiThread { addFound("k_$ip", Dev(name, ip, keyencePort, "http://$ip:$keyencePort")) }
            return true
        }
        return false
    }

    /**
     * ชื่อเครื่อง Keyence จาก /api/info (ไม่ต้องล็อกอิน) — ถ้าชื่อยังเป็นค่าโรงงาน (= รุ่น)
     * ต่อท้าย 4 ตัวท้ายของซีเรียล เช่น "BT-A2000 #1738" ให้แยกเครื่องได้
     */
    private fun keyenceName(ip: String): String? = try {
        val c = URL("http://$ip:$keyencePort/api/info").openConnection() as HttpURLConnection
        c.connectTimeout = 1500; c.readTimeout = 2500
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val name = o.optString("name"); val model = o.optString("model"); val serial = o.optString("serial")
        when {
            name.isEmpty() -> null
            name == model && serial.length >= 4 -> "$name #${serial.takeLast(4)}"
            else -> name
        }
    } catch (_: Exception) { null }

    /** ยืนยันว่าเป็น JRFB MDM + อ่านชื่อเครื่องจาก /ping (เชื่อมต่อจริงผ่านพอร์ต TCP $MDM_PORT) */
    private fun probePing(ip: String): Dev? = try {
        val c = URL("http://$ip:$WEB_PORT/ping").openConnection() as HttpURLConnection
        c.connectTimeout = 1500; c.readTimeout = 2500
        val body = c.inputStream.bufferedReader().use { it.readText() }
        val o = JSONObject(body)
        if (o.optString("app") == "JRFB MDM") Dev(o.optString("name", ip), ip, MDM_PORT) else null
    } catch (_: Exception) { null }

    // ---------------- NSD discovery ----------------

    private fun restartDiscovery() {
        stopDiscovery()
        found.clear()
        renderList()
        startDiscovery()
        probeKnown()
    }

    private fun startDiscovery() {
        if (discovery != null) return
        renderList()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                runOnUiThread { scanStatus.text = "กำลังค้นหาเครื่องในเครือข่าย…" }
            }
            override fun onServiceFound(si: NsdServiceInfo) {
                runOnUiThread { enqueueResolve(si) }
            }
            override fun onServiceLost(si: NsdServiceInfo) {
                runOnUiThread {
                    found.entries.removeAll { it.value.name == si.serviceName }
                    renderList()
                }
            }
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runOnUiThread { scanStatus.text = "ค้นหาอัตโนมัติไม่ได้ (code $errorCode) — ใช้การใส่ IP แทน" }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        runCatching {
            nsd.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            discovery = l
        }
    }

    private fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    private fun enqueueResolve(si: NsdServiceInfo) {
        resolveQueue.add(si)
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val si = resolveQueue.poll() ?: return
        resolving = true
        nsd.resolveService(si, object : NsdManager.ResolveListener {
            override fun onResolveFailed(s: NsdServiceInfo, errorCode: Int) {
                runOnUiThread { resolving = false; resolveNext() }
            }
            override fun onServiceResolved(s: NsdServiceInfo) {
                runOnUiThread {
                    val host = s.host?.hostAddress
                    if (host != null) {
                        addFound(host, Dev(s.serviceName, host, s.port))
                        renderList()
                    }
                    resolving = false
                    resolveNext()
                }
            }
        })
    }
}
