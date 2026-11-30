package com.office.mdm.admin

import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.office.mdm.T
import com.office.mdm.applySystemInsets
import com.office.mdm.askText
import com.office.mdm.button
import com.office.mdm.dp
import com.office.mdm.fmtSize
import com.office.mdm.toJson
import com.office.mdm.toast
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** จัดการไฟล์บนเครื่องพนักงาน: ดู / ดาวน์โหลด / อัปโหลด / ลบ / สร้างโฟลเดอร์ / เปลี่ยนชื่อ */
class FilesActivity : AppCompatActivity() {

    private lateinit var pathView: TextView
    private lateinit var progress: TextView
    private lateinit var adapter: ArrayAdapter<String>
    private var root = "/storage/emulated/0"
    private var path = root
    private var items = listOf<JSONObject>()
    private val dateFmt = SimpleDateFormat("dd/MM/yy HH:mm", Locale.US)
    private var lastProgressUi = 0L

    private val pickFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) upload(uri)
    }

    private val listener: (Int, ByteArray) -> Unit = { t, b ->
        when (t) {
            T.BIN -> {
                val now = System.currentTimeMillis()
                if (now - lastProgressUi > 300) {
                    lastProgressUi = now
                    val done = AdminClient.dlDone
                    val size = AdminClient.dlSize
                    runOnUiThread { progress.text = "⬇ ${AdminClient.dlName}: ${fmtSize(done)} / ${fmtSize(size)}" }
                }
            }
            T.JSON -> {
                val o = b.toJson()
                runOnUiThread { onJson(o) }
            }
            AdminClient.DISCONNECTED -> runOnUiThread {
                toast("การเชื่อมต่อหลุด")
                finish()
            }
        }
    }

    private fun onJson(o: JSONObject) {
        when (o.optString("t")) {
            "ls" -> {
                path = o.getString("path")
                val arr = o.getJSONArray("items")
                items = (0 until arr.length()).map { arr.getJSONObject(it) }
                pathView.text = path
                adapter.clear()
                adapter.addAll(items.map { label(it) })
                if (items.isEmpty()) adapter.add("(โฟลเดอร์ว่าง)")
            }
            "file_begin" -> progress.text = "⬇ กำลังดาวน์โหลด ${o.optString("name")}…"
            "file_end" -> {
                progress.text = "✅ บันทึกแล้ว: Download/OfficeMDM/${o.optString("name")}"
                toast("ดาวน์โหลดเสร็จ: ${o.optString("name")}")
            }
            "file_error" -> {
                progress.text = ""
                toast("ดาวน์โหลดไม่สำเร็จ: ${o.optString("msg")}")
            }
            "ok" -> {
                if (o.optString("op") == "put") {
                    progress.text = "✅ อัปโหลดแล้ว: ${o.optString("name")}"
                }
                refresh()
            }
            "err" -> toast(o.optString("msg"))
        }
    }

    private fun label(o: JSONObject): String {
        val date = dateFmt.format(Date(o.optLong("m")))
        return if (o.optBoolean("d")) "📁  ${o.getString("n")}\n      $date"
        else "📄  ${o.getString("n")}\n      ${fmtSize(o.optLong("s"))} • $date"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = intent.getStringExtra("root") ?: root
        path = savedInstanceState?.getString("path") ?: root

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        pathView = TextView(this).apply { textSize = 13f; text = path }
        box.addView(pathView)
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.button("⬆ ขึ้น") { goUp() }
        bar.button("⟳") { refresh() }
        bar.button("＋📁") {
            askText("สร้างโฟลเดอร์ใหม่", "ชื่อโฟลเดอร์") { n ->
                if (n.isNotBlank()) AdminClient.send("mkdir", "path" to child(n.trim()))
            }
        }
        bar.button("⤴ อัปโหลด") {
            if (AdminClient.transferBusy) toast("มีการโอนไฟล์อยู่ รอสักครู่") else pickFile.launch(arrayOf("*/*"))
        }
        box.addView(bar)
        progress = TextView(this).apply { textSize = 13f }
        box.addView(progress)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        val lv = ListView(this).apply { this.adapter = this@FilesActivity.adapter }
        box.addView(lv, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        lv.setOnItemClickListener { _, _, pos, _ -> items.getOrNull(pos)?.let { onItem(it) } }
        lv.setOnItemLongClickListener { _, _, pos, _ -> items.getOrNull(pos)?.let { menu(it) }; true }

        setContentView(box)
        box.applySystemInsets(dp(8))

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (path != root && path != "/") goUp() else finish()
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("path", path)
    }

    override fun onStart() {
        super.onStart()
        if (!AdminClient.connected) { finish(); return }
        AdminClient.listeners.add(listener)
        refresh()
    }

    override fun onStop() {
        AdminClient.listeners.remove(listener)
        super.onStop()
    }

    private fun child(name: String) = if (path.endsWith("/")) path + name else "$path/$name"
    private fun refresh() = ls(path)
    private fun ls(p: String) = AdminClient.send("ls", "path" to p)
    private fun goUp() { File(path).parent?.let { ls(it) } }

    private fun onItem(o: JSONObject) {
        if (o.optBoolean("d")) ls(child(o.getString("n"))) else menu(o)
    }

    private fun menu(o: JSONObject) {
        val name = o.getString("n")
        val isDir = o.optBoolean("d")
        val opts = if (isDir) arrayOf("เปิด", "เปลี่ยนชื่อ", "ลบ") else arrayOf("ดาวน์โหลด", "เปลี่ยนชื่อ", "ลบ")
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(opts) { _, which ->
                when (opts[which]) {
                    "เปิด" -> ls(child(name))
                    "ดาวน์โหลด" -> download(name)
                    "เปลี่ยนชื่อ" -> askText("เปลี่ยนชื่อ", "ชื่อใหม่", name) { n ->
                        if (n.isNotBlank() && n != name) AdminClient.send("rename", "path" to child(name), "name" to n.trim())
                    }
                    "ลบ" -> AlertDialog.Builder(this)
                        .setMessage("ลบ \"$name\" บนเครื่องพนักงาน?\n(กู้คืนไม่ได้)")
                        .setPositiveButton("ลบ") { _, _ -> AdminClient.send("rm", "path" to child(name)) }
                        .setNegativeButton("ยกเลิก", null).show()
                }
            }.show()
    }

    private fun download(name: String) {
        if (AdminClient.transferBusy) { toast("มีการโอนไฟล์อยู่ รอสักครู่"); return }
        AdminClient.transferBusy = true
        AdminClient.send("get", "path" to child(name))
    }

    private fun upload(uri: Uri) {
        var name = "upload_${System.currentTimeMillis()}"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.let { name = it }
        }
        progress.text = "⤴ กำลังอัปโหลด $name…"
        AdminClient.upload(uri, child(name)) { err ->
            if (err != null) runOnUiThread { progress.text = ""; toast("อัปโหลดไม่สำเร็จ: $err") }
        }
    }
}
