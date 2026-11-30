package com.office.mdm.agent

import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import com.office.mdm.Prefs
import com.office.mdm.fmtSize
import com.office.mdm.localIp
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread

const val WEB_PORT = 6606

/**
 * เว็บเซิร์ฟเวอร์ในตัว — ให้ IT รีโมทผ่านเบราว์เซอร์ที่ http://<ip>:6606
 * ไม่ต้องลงแอป Admin  รองรับ: ดูหน้าจอสด (MJPEG), ควบคุม, และจัดการไฟล์
 * ยืนยันด้วย PIN เดียวกับฝั่ง Admin app
 */
class WebServer(private val svc: AgentService) {

    private var server: ServerSocket? = null
    private val tokens = CopyOnWriteArraySet<String>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    fun start() {
        running = true
        thread(name = "mdm-web") {
            try {
                val ss = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(WEB_PORT)) }
                server = ss
                while (running && !ss.isClosed) {
                    val sock = ss.accept()
                    thread(name = "mdm-web-conn") { handle(sock) }
                }
            } catch (e: Exception) {
                if (running) Log.w("WebServer", "stopped: ${e.message}")
            }
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
    }

    // ---------------- request handling ----------------

    private fun handle(sock: Socket) {
        sock.use {
            try {
                val input = sock.getInputStream()
                val out = BufferedOutputStream(sock.getOutputStream())
                val reqLine = readLine(input)
                if (reqLine.isEmpty()) return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val rawPath = parts[1]
                val path = rawPath.substringBefore('?')
                val query = parseQuery(rawPath.substringAfter('?', ""))
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(input)
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
                }
                route(method, path, query, headers, input, out)
            } catch (e: Exception) {
                Log.w("WebServer", "conn err: ${e.message}")
            }
        }
    }

    private fun route(
        method: String, path: String, q: Map<String, String>,
        headers: Map<String, String>, input: InputStream, out: OutputStream
    ) {
        when (path) {
            "/" -> sendText(out, 200, "text/html; charset=utf-8", PAGE)
            // ให้แอปสแกนฝั่ง IT ระบุเครื่อง + ชื่อได้ (ไม่ต้องใส่รหัส — ชื่อถูกประกาศผ่าน mDNS อยู่แล้ว)
            "/ping" -> sendText(
                out, 200, "application/json",
                JSONObject()
                    .put("app", "JRFB MDM")
                    .put("name", Prefs.deviceName(svc))
                    .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
                    .put("android", Build.VERSION.RELEASE)
                    .put("port", WEB_PORT)
                    .toString()
            )
            "/auth" -> {
                val body = readBody(input, headers)
                val pin = parseQuery(body)["pin"] ?: JSONObject(if (body.startsWith("{")) body else "{}").optString("pin")
                if (Prefs.checkPin(svc, pin)) {
                    val tok = UUID.randomUUID().toString().replace("-", "")
                    tokens.add(tok)
                    sendText(out, 200, "application/json", JSONObject().put("token", tok).put("name", Prefs.deviceName(svc)).toString())
                } else {
                    Thread.sleep(1200)
                    sendText(out, 401, "application/json", "{\"err\":\"PIN ไม่ถูกต้อง\"}")
                }
            }
            else -> {
                if (!tokens.contains(q["t"])) { sendText(out, 401, "text/plain", "unauthorized"); return }
                when (path) {
                    "/info" -> sendText(out, 200, "application/json", info().toString())
                    "/stream" -> stream(out)
                    "/cmd" -> {
                        val b = readBody(input, headers)
                        val o = runCatching { JSONObject(b) }.getOrNull()
                        if (o?.optString("t") == "reboot") {
                            val ok = svc.rebootDevice()
                            sendText(out, 200, "application/json", "{\"ok\":${if (ok) 1 else 0}}")
                        } else {
                            cmd(b); sendText(out, 200, "application/json", "{\"ok\":1}")
                        }
                    }
                    "/ls" -> ls(out, q["path"] ?: root())
                    "/dl" -> download(out, q["path"] ?: "")
                    "/ul" -> { upload(input, headers, q["path"] ?: ""); sendText(out, 200, "application/json", "{\"ok\":1}") }
                    "/fop" -> fop(out, readBody(input, headers))
                    else -> sendText(out, 404, "text/plain", "not found")
                }
            }
        }
    }

    // ---------------- screen (MJPEG) ----------------

    /** ผู้ชมผ่านเว็บ: เก็บเฟรมล่าสุดแล้วให้ thread ของ HTTP ดึงไปเขียน */
    private class WebViewer : ScreenViewer {
        private val lock = Object()
        private var frame: ByteArray? = null
        @Volatile var alive = true
        override fun sendFrame(bytes: ByteArray) {
            synchronized(lock) { frame = bytes; lock.notifyAll() }
        }
        fun next(timeoutMs: Long): ByteArray? {
            synchronized(lock) {
                if (frame == null) lock.wait(timeoutMs)
                val f = frame; frame = null; return f
            }
        }
    }

    private fun stream(out: OutputStream) {
        val cap = svc.ensureScreen()
        if (cap == null) { sendText(out, 503, "text/plain", "screen unavailable"); return }
        val viewer = WebViewer()
        cap.addViewer(viewer)
        try {
            val head = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=mdmframe\r\n" +
                "Cache-Control: no-cache, private\r\nPragma: no-cache\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray())
            out.flush()
            while (running && viewer.alive) {
                val f = viewer.next(5000) ?: continue
                val h = "--mdmframe\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.size}\r\n\r\n"
                out.write(h.toByteArray())
                out.write(f)
                out.write("\r\n".toByteArray())
                out.flush()
            }
        } catch (_: Exception) {
            // เบราว์เซอร์ปิดการเชื่อมต่อ
        } finally {
            viewer.alive = false
            svc.capturer?.removeViewer(viewer)
        }
    }

    // ---------------- control ----------------

    private fun cmd(body: String) {
        val o = runCatching { JSONObject(body) }.getOrNull() ?: return
        val s = RemoteInputService.instance
        main.post {
            runCatching {
                when (o.optString("t")) {
                    "tap" -> s?.tap(o.getDouble("x"), o.getDouble("y"))
                    "long" -> s?.longPress(o.getDouble("x"), o.getDouble("y"))
                    "swipe" -> s?.swipe(o.getDouble("x1"), o.getDouble("y1"), o.getDouble("x2"), o.getDouble("y2"), o.optLong("ms", 300))
                    "key" -> s?.global(o.getString("k"))
                    "text" -> s?.typeText(o.getString("s"))
                    "lock" -> lock(s)
                    "unlock" -> svc.unlockScreen()
                }
            }
        }
    }

    private fun lock(s: RemoteInputService?) {
        val dpm = svc.getSystemService(android.app.admin.DevicePolicyManager::class.java)
        val admin = android.content.ComponentName(svc, AdminReceiver::class.java)
        if (dpm.isAdminActive(admin)) dpm.lockNow() else s?.global("lock")
    }

    // ---------------- files ----------------

    private fun root() = Environment.getExternalStorageDirectory().absolutePath

    private fun ls(out: OutputStream, path: String) {
        val dir = File(path)
        val files = dir.listFiles()
        if (files == null) { sendText(out, 200, "application/json", JSONObject().put("err", "เปิดโฟลเดอร์ไม่ได้").toString()); return }
        val arr = JSONArray()
        files.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() })).forEach {
            arr.put(JSONObject().put("n", it.name).put("d", it.isDirectory).put("s", if (it.isDirectory) 0 else it.length()).put("m", it.lastModified()))
        }
        sendText(out, 200, "application/json", JSONObject().put("path", dir.absolutePath).put("parent", dir.parent ?: "").put("items", arr).toString())
    }

    private fun download(out: OutputStream, path: String) {
        val f = File(path)
        if (!f.isFile) { sendText(out, 404, "text/plain", "not a file"); return }
        try {
            val head = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n" +
                "Content-Disposition: attachment; filename=\"${f.name.replace("\"", "")}\"\r\n" +
                "Content-Length: ${f.length()}\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray())
            FileInputStream(f).use { it.copyTo(out, 64 * 1024) }
            out.flush()
        } catch (_: Exception) {}
    }

    private fun upload(input: InputStream, headers: Map<String, String>, path: String) {
        val len = headers["content-length"]?.toLongOrNull() ?: return
        val f = File(path)
        f.parentFile?.mkdirs()
        FileOutputStream(f).use { fos ->
            val buf = ByteArray(64 * 1024)
            var left = len
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                fos.write(buf, 0, n)
                left -= n
            }
        }
    }

    private fun fop(out: OutputStream, body: String) {
        try {
            val o = JSONObject(body)
            val f = File(o.getString("path"))
            val ok = when (o.getString("op")) {
                "mkdir" -> f.mkdirs()
                "rm" -> if (f.isDirectory) f.deleteRecursively() else f.delete()
                "rename" -> f.renameTo(File(f.parentFile, o.getString("name")))
                else -> false
            }
            sendText(out, 200, "application/json", "{\"ok\":${if (ok) 1 else 0}}")
        } catch (e: Exception) {
            sendText(out, 200, "application/json", JSONObject().put("err", e.message ?: "error").toString())
        }
    }

    private fun info(): JSONObject {
        val bm = svc.getSystemService(BatteryManager::class.java)
        val st = StatFs(root())
        return JSONObject()
            .put("name", Prefs.deviceName(svc))
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", Build.VERSION.RELEASE)
            .put("battery", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("storage", "${fmtSize(st.availableBytes)} / ${fmtSize(st.totalBytes)} ว่าง")
            .put("ip", localIp())
            .put("root", root())
            .put("a11y", RemoteInputService.instance != null)
    }

    // ---------------- http helpers ----------------

    private fun readLine(input: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return sb.toString()
    }

    private fun readBody(input: InputStream, headers: Map<String, String>): String {
        val len = headers["content-length"]?.toIntOrNull() ?: return ""
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(buf, read, len - read)
            if (n < 0) break
            read += n
        }
        return String(buf, 0, read, Charsets.UTF_8)
    }

    private fun parseQuery(s: String): Map<String, String> {
        if (s.isEmpty()) return emptyMap()
        return s.split("&").mapNotNull {
            val i = it.indexOf('=')
            if (i < 0) null
            else try {
                URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
            } catch (e: Exception) { null }
        }.toMap()
    }

    private fun sendText(out: OutputStream, code: Int, type: String, body: String) {
        try {
            val b = body.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $code OK\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
            out.write(head.toByteArray())
            out.write(b)
            out.flush()
        } catch (_: Exception) {}
    }
}

/** หน้าเว็บ (เสิร์ฟที่ GET /) — ใช้ตัวอักษร $ ไม่ได้ในสตริงนี้ จึงเขียน JS ด้วยการต่อสตริง */
private val PAGE = """
<!doctype html><html lang="th"><head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<title>JRFB MDM</title>
<style>
*{box-sizing:border-box;font-family:system-ui,'Segoe UI',Roboto,sans-serif}
body{margin:0;background:#0d1117;color:#e6edf3}
#login{max-width:340px;margin:16vh auto;padding:24px;background:#161b22;border-radius:12px;text-align:center}
h1{font-size:22px;margin:0 0 4px} .sub{color:#8b949e;font-size:13px;margin-bottom:16px}
input,button{font-size:16px;padding:10px;border-radius:8px;border:1px solid #30363d;background:#0d1117;color:#e6edf3}
input{width:100%;margin-bottom:10px;text-align:center;letter-spacing:4px}
button{background:#1f6feb;border:0;color:#fff;cursor:pointer}
button.g{background:#21262d;color:#e6edf3;letter-spacing:0}
#err{color:#f85149;font-size:13px;min-height:18px}
#app{display:none} header{display:flex;align-items:center;gap:8px;padding:8px 12px;background:#161b22;flex-wrap:wrap;position:sticky;top:0;z-index:5}
header .nm{font-weight:600} header .meta{color:#8b949e;font-size:12px;flex:1;min-width:120px}
.tab{padding:6px 14px} .tab.on{background:#1f6feb}
.view{display:none;padding:10px} .view.on{display:block}
#scrWrap{max-width:520px;margin:0 auto;background:#000;border-radius:8px;overflow:hidden;position:relative}
#scr{display:block;width:100%;height:auto;touch-action:none;user-select:none}
#scrMsg{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;color:#8b949e;text-align:center;padding:20px;pointer-events:none}
.bar{display:flex;gap:6px;flex-wrap:wrap;justify-content:center;max-width:520px;margin:8px auto}
.bar button{min-width:52px;padding:10px}
#path{font-size:12px;color:#8b949e;word-break:break-all;margin:4px 0}
.fbar{display:flex;gap:6px;flex-wrap:wrap;margin-bottom:8px}
.fbar button,.fbar label{background:#21262d;color:#e6edf3;padding:8px 12px;border-radius:8px;cursor:pointer;font-size:14px;border:1px solid #30363d}
.item{display:flex;align-items:center;gap:8px;padding:10px 8px;border-bottom:1px solid #21262d}
.item .n{flex:1;word-break:break-all;cursor:pointer} .item .s{color:#8b949e;font-size:12px}
.item a,.item .op{color:#58a6ff;cursor:pointer;font-size:13px;text-decoration:none}
.item .op.del{color:#f85149}
</style></head><body>

<div id="login">
<h1>JRFB MDM</h1><div class="sub">รีโมทเครื่องผ่านเบราว์เซอร์</div>
<input id="pin" type="password" inputmode="numeric" placeholder="PIN" autocomplete="off">
<button onclick="login()" style="width:100%">เชื่อมต่อ</button>
<div id="err"></div>
</div>

<div id="app">
<header>
<span class="nm" id="nm">-</span>
<span class="meta" id="meta"></span>
<button class="tab on" id="tScreen" onclick="tab('screen')">หน้าจอ</button>
<button class="tab" id="tFiles" onclick="tab('files')">ไฟล์</button>
<button class="g" onclick="logout()">ออก</button>
</header>

<div class="view on" id="vScreen">
<div id="scrWrap"><img id="scr" alt=""><div id="scrMsg">กำลังเชื่อมต่อหน้าจอ…</div></div>
<div class="bar">
<button onclick="key('back')">◁</button>
<button onclick="key('home')">○</button>
<button onclick="key('recents')">▢</button>
<button onclick="key('notifications')">🔔</button>
<button onclick="typeText()">⌨ พิมพ์</button>
<button onclick="cmd({t:'text',s:'\b'})">⌫</button>
<button onclick="cmd({t:'lock'})">🔒 ล็อก</button>
<button onclick="cmd({t:'unlock'})">🔓 ปลดล็อก</button>
<button onclick="reboot()">♻ รีบูต</button>
</div>
<div class="sub" style="text-align:center">แตะ=คลิก · ลาก=ปัด · กดค้างแล้วปล่อย=กดค้าง</div>
</div>

<div class="view" id="vFiles">
<div id="path"></div>
<div class="fbar">
<button onclick="up()">⬆ ขึ้น</button>
<button onclick="load(cur)">⟳</button>
<button onclick="mkdir()">＋ โฟลเดอร์</button>
<label>⤴ อัปโหลด<input type="file" id="up" style="display:none" onchange="upload(this)"></label>
</div>
<div id="list"></div>
</div>
</div>

<script>
var tok='',cur='';
function j(u,o){return fetch(u,o).then(function(r){return r.json()})}
function login(){
 var p=document.getElementById('pin').value;
 fetch('/auth',{method:'POST',body:'pin='+encodeURIComponent(p)}).then(function(r){return r.json()}).then(function(d){
  if(d.token){tok=d.token;document.getElementById('login').style.display='none';document.getElementById('app').style.display='block';info();openScreen()}
  else document.getElementById('err').textContent=d.err||'เชื่อมต่อไม่ได้'
 }).catch(function(){document.getElementById('err').textContent='เชื่อมต่อเซิร์ฟเวอร์ไม่ได้'})
}
function logout(){tok='';document.getElementById('scr').src='';location.reload()}
function info(){j('/info?t='+tok).then(function(d){
 document.getElementById('nm').textContent=d.name;
 cur=d.root;
 document.getElementById('meta').textContent=d.model+' · Android '+d.android+' · 🔋'+d.battery+'% · '+d.storage+(d.a11y?'':' · ⚠️ยังไม่เปิด Accessibility');
})}
function tab(t){
 document.getElementById('tScreen').classList.toggle('on',t=='screen');
 document.getElementById('tFiles').classList.toggle('on',t=='files');
 document.getElementById('vScreen').classList.toggle('on',t=='screen');
 document.getElementById('vFiles').classList.toggle('on',t=='files');
 if(t=='screen')openScreen(); else{document.getElementById('scr').src='';load(cur)}
}
/* ---- screen ---- */
function openScreen(){
 var s=document.getElementById('scr');
 s.onload=function(){document.getElementById('scrMsg').style.display='none'};
 s.onerror=function(){document.getElementById('scrMsg').style.display='flex';document.getElementById('scrMsg').textContent='เชื่อมต่อหน้าจอไม่ได้ (เปิด Accessibility บนเครื่องหรือยัง?)'};
 s.src='/stream?t='+tok+'&r='+Date.now();
}
function cmd(o){return fetch('/cmd?t='+tok,{method:'POST',body:JSON.stringify(o)})}
function key(k){cmd({t:'key',k:k})}
function typeText(){var s=prompt('ข้อความที่จะพิมพ์ลงช่องที่โฟกัส');if(s)cmd({t:'text',s:s})}
function reboot(){if(!confirm('รีบูตเครื่องนี้?'))return;
 fetch('/cmd?t='+tok,{method:'POST',body:JSON.stringify({t:'reboot'})}).then(function(r){return r.json()}).then(function(d){
  if(d.ok)alert('กำลังรีบูต… (ถ้าไม่รีบูต เครื่องนี้อาจไม่เปิดเมนูเพาเวอร์ให้กดอัตโนมัติ)'); else alert('รีบูตไม่ได้ — เปิด Accessibility ของ JRFB MDM หรือตั้งเป็น Device Owner');
 }).catch(function(){alert('กำลังรีบูต… (เครื่องตัดการเชื่อมต่อแล้ว)')})}
var dx,dy,dt;
function nx(e){var r=document.getElementById('scr').getBoundingClientRect();return Math.min(1,Math.max(0,(e.clientX-r.left)/r.width))}
function ny(e){var r=document.getElementById('scr').getBoundingClientRect();return Math.min(1,Math.max(0,(e.clientY-r.top)/r.height))}
var scr=document.getElementById('scr');
scr.addEventListener('pointerdown',function(e){dx=nx(e);dy=ny(e);dt=Date.now();e.preventDefault()});
scr.addEventListener('pointerup',function(e){
 var ux=nx(e),uy=ny(e),dur=Date.now()-dt;
 var dist=Math.hypot(ux-dx,uy-dy);
 if(dist<0.02){cmd({t:dur>500?'long':'tap',x:dx,y:dy})}
 else{cmd({t:'swipe',x1:dx,y1:dy,x2:ux,y2:uy,ms:Math.min(3000,Math.max(100,dur))})}
});
/* ---- files ---- */
function load(p){j('/ls?t='+tok+'&path='+encodeURIComponent(p)).then(function(d){
 if(d.err){alert(d.err);return}
 cur=d.path;document.getElementById('path').textContent=d.path;
 var h='';
 d.items.forEach(function(it){
  var child=(d.path.endsWith('/')?d.path:d.path+'/')+it.n;
  var c=encodeURIComponent(child);
  if(it.d){
   h+='<div class="item"><span class="n" onclick="load(\''+esc(child)+'\')">📁 '+esc(it.n)+'</span>'
     +'<span class="op" onclick="ren(\''+esc(child)+'\',\''+esc(it.n)+'\')">แก้ชื่อ</span>'
     +'<span class="op del" onclick="rm(\''+esc(child)+'\')">ลบ</span></div>';
  }else{
   h+='<div class="item"><span class="n">📄 '+esc(it.n)+'</span><span class="s">'+size(it.s)+'</span>'
     +'<a href="/dl?t='+tok+'&path='+c+'">ดาวน์โหลด</a>'
     +'<span class="op" onclick="ren(\''+esc(child)+'\',\''+esc(it.n)+'\')">แก้ชื่อ</span>'
     +'<span class="op del" onclick="rm(\''+esc(child)+'\')">ลบ</span></div>';
  }
 });
 if(!d.items.length)h='<div class="sub" style="padding:12px">(โฟลเดอร์ว่าง)</div>';
 document.getElementById('list').innerHTML=h;
})}
function esc(s){return s.replace(/\\/g,'\\\\').replace(/'/g,"\\'")}
function size(b){if(b<1024)return b+' B';var u=['KB','MB','GB'],i=-1;do{b/=1024;i++}while(b>=1024&&i<2);return b.toFixed(1)+' '+u[i]}
function up(){var p=cur.replace(/\/[^\/]*$/,'');if(p)load(p||'/')}
function mkdir(){var n=prompt('ชื่อโฟลเดอร์ใหม่');if(n)fop({op:'mkdir',path:(cur.endsWith('/')?cur:cur+'/')+n})}
function rm(p){if(confirm('ลบ '+p+' ?\n(กู้คืนไม่ได้)'))fop({op:'rm',path:p})}
function ren(p,n){var nn=prompt('ชื่อใหม่',n);if(nn&&nn!=n)fop({op:'rename',path:p,name:nn})}
function fop(o){fetch('/fop?t='+tok,{method:'POST',body:JSON.stringify(o)}).then(function(r){return r.json()}).then(function(d){if(d.err)alert(d.err);load(cur)})}
function upload(inp){var f=inp.files[0];if(!f)return;
 var dest=(cur.endsWith('/')?cur:cur+'/')+f.name;
 fetch('/ul?t='+tok+'&path='+encodeURIComponent(dest),{method:'POST',body:f}).then(function(){inp.value='';load(cur)})
}
document.getElementById('pin').addEventListener('keydown',function(e){if(e.key=='Enter')login()});
</script>
</body></html>
"""

