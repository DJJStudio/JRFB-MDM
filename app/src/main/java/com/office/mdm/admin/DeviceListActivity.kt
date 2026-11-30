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
import java.util.ArrayDeque
import kotlin.concurrent.thread

/** หน้าแรกของเครื่อง IT: ค้นหาเครื่องพนักงานในเครือข่ายอัตโนมัติ หรือใส่ IP เอง */
class DeviceListActivity : AppCompatActivity() {

    data class Dev(val name: String, val host: String, val port: Int)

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
            list.row { button("📱 ${d.name}\n${d.host}") { askPin(d) } }
        }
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
