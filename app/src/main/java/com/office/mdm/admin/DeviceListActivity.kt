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
    }

    override fun onStop() {
        stopDiscovery()
        super.onStop()
    }

    private fun renderList() {
        list.removeAllViews()
        if (found.isEmpty()) {
            list.text("(ยังไม่พบ — ตรวจว่าเครื่องพนักงานเปิด Agent และอยู่ Wi-Fi เดียวกัน)", 13f)
        }
        found.values.forEach { d ->
            if (d.web != null) {
                list.row { button("🟣 ${d.name}\n${d.host} · Keyence (เปิดเว็บ)") { openWeb(d.web) } }
            } else {
                list.row { button("📱 ${d.name}\n${d.host}") { askPin(d) } }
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
            val pool = Executors.newFixedThreadPool(64)
            for (i in 1..254) {
                val ip = "$prefix.$i"
                pool.execute {
                    // JRFB MDM (พอร์ต 6606)
                    val jrfb = try {
                        Socket().use { s -> s.connect(InetSocketAddress(ip, WEB_PORT), 400) }; true
                    } catch (_: Exception) { false }
                    if (jrfb) {
                        val dev = probePing(ip)
                        if (dev != null) { runOnUiThread { found[ip] = dev; renderList() }; return@execute }
                    }
                    // Keyence (พอร์ต 8080)
                    val keyence = try {
                        Socket().use { s -> s.connect(InetSocketAddress(ip, keyencePort), 400) }; true
                    } catch (_: Exception) { false }
                    if (keyence) runOnUiThread {
                        found["k_$ip"] = Dev("Keyence $ip", ip, keyencePort, "http://$ip:$keyencePort")
                        renderList()
                    }
                }
            }
            pool.shutdown()
            runCatching { pool.awaitTermination(30, TimeUnit.SECONDS) }
            runOnUiThread {
                scanning = false
                scanStatus.text = "สแกน $prefix.0/24 เสร็จ — พบรวม ${found.size} เครื่อง (แตะเพื่อเชื่อมต่อ)"
            }
        }
    }

    /** ยืนยันว่าเป็น JRFB MDM + อ่านชื่อเครื่องจาก /ping (เชื่อมต่อจริงผ่านพอร์ต TCP $MDM_PORT) */
    private fun probePing(ip: String): Dev? = try {
        val c = URL("http://$ip:$WEB_PORT/ping").openConnection() as HttpURLConnection
        c.connectTimeout = 700; c.readTimeout = 1000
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
                        found[host] = Dev(s.serviceName, host, s.port)
                        renderList()
                    }
                    resolving = false
                    resolveNext()
                }
            }
        })
    }
}
