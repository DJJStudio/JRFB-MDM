package com.office.mdm

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.MessageDigest

/**
 * โปรโตคอลระหว่าง Admin <-> Agent (TCP)
 * แต่ละเฟรม: [type 1 byte][length 4 bytes][payload]
 */
object T {
    const val JSON = 1   // คำสั่ง/ผลลัพธ์แบบ JSON
    const val JPEG = 2   // ภาพหน้าจอ
    const val BIN = 3    // ข้อมูลไฟล์ (ดาวน์โหลด/อัปโหลด)
}

const val MDM_PORT = 8765
const val NSD_TYPE = "_officemdm._tcp"
const val CHUNK = 64 * 1024
private const val MAX_FRAME = 32 * 1024 * 1024

class Conn(val socket: Socket) : Closeable {
    private val inp = DataInputStream(BufferedInputStream(socket.getInputStream(), 65536))
    private val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65536))
    private val wlock = Any()

    @Volatile
    var closed = false
        private set

    init {
        socket.tcpNoDelay = true
    }

    fun send(type: Int, data: ByteArray, off: Int = 0, len: Int = data.size) {
        synchronized(wlock) {
            out.writeByte(type)
            out.writeInt(len)
            out.write(data, off, len)
            out.flush()
        }
    }

    fun json(o: JSONObject) = send(T.JSON, o.toString().toByteArray(Charsets.UTF_8))
    fun json(t: String, vararg kv: Pair<String, Any?>) = json(obj(t, *kv))

    fun read(): Pair<Int, ByteArray> {
        val t = inp.readUnsignedByte()
        val n = inp.readInt()
        if (n < 0 || n > MAX_FRAME) throw IOException("bad frame size $n")
        val b = ByteArray(n)
        inp.readFully(b)
        return t to b
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }
}

fun obj(t: String, vararg kv: Pair<String, Any?>): JSONObject =
    JSONObject().apply {
        put("t", t)
        kv.forEach { (k, v) -> put(k, v) }
    }

fun ByteArray.toJson() = JSONObject(String(this, Charsets.UTF_8))

fun sha256(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
