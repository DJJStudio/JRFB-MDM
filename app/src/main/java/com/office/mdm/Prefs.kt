package com.office.mdm

import android.content.Context
import android.os.Build

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("mdm", Context.MODE_PRIVATE)

    fun role(c: Context): String? = p(c).getString("role", null)
    fun setRole(c: Context, r: String?) = p(c).edit().putString("role", r).apply()

    fun deviceName(c: Context): String = p(c).getString("name", null) ?: Build.MODEL
    fun setDeviceName(c: Context, n: String) = p(c).edit().putString("name", n).apply()

    /** Agent เก็บเฉพาะ hash ของ PIN */
    fun pinHash(c: Context): String = p(c).getString("pin_hash", "") ?: ""
    fun setPin(c: Context, pin: String) = p(c).edit().putString("pin_hash", sha256(pin)).apply()
    fun checkPin(c: Context, pin: String) = pinHash(c).isNotEmpty() && sha256(pin) == pinHash(c)
    /** ตั้ง hash ตรง ๆ (คัดลอกการตั้งค่าจากเครื่องอื่น) */
    fun setPinHash(c: Context, h: String) = p(c).edit().putString("pin_hash", h).apply()
    fun setRecoveryHash(c: Context, h: String) = p(c).edit().putString("recovery_hash", h).apply()

    /** รหัสกู้คืนของ IT (เก็บเฉพาะ hash) — ใช้รีเซ็ตรหัสผ่านเมื่อลืม พนักงานไม่รู้รหัสนี้ */
    fun recoveryHash(c: Context): String = p(c).getString("recovery_hash", "") ?: ""
    fun setRecovery(c: Context, key: String) = p(c).edit().putString("recovery_hash", sha256(key)).apply()
    fun checkRecovery(c: Context, key: String) = recoveryHash(c).isNotEmpty() && sha256(key) == recoveryHash(c)

    fun agentEnabled(c: Context) = p(c).getBoolean("agent_on", false)
    fun setAgentEnabled(c: Context, on: Boolean) = p(c).edit().putBoolean("agent_on", on).apply()

    /** แอปที่ถูกล็อก (ต้องใส่รหัสก่อนเปิด) */
    fun lockedApps(c: Context): Set<String> =
        p(c).getStringSet("locked_apps", emptySet())?.toSet() ?: emptySet()

    fun setLockedApps(c: Context, pkgs: Set<String>) =
        p(c).edit().putStringSet("locked_apps", pkgs).apply()

    // ---- โหมด Kiosk ----
    fun kioskOn(c: Context) = p(c).getBoolean("kiosk_on", false)
    fun setKioskOn(c: Context, on: Boolean) = p(c).edit().putBoolean("kiosk_on", on).apply()
    /** IT ปลดล็อกชั่วคราว (เข้าตั้งค่า/แอปอื่นได้) — กลับมาล็อกเองเมื่อปิดจอ */
    fun kioskSuspended(c: Context) = p(c).getBoolean("kiosk_suspended", false)
    fun setKioskSuspended(c: Context, v: Boolean) = p(c).edit().putBoolean("kiosk_suspended", v).apply()
    /** แอปที่อนุญาตให้เปิดได้ในโหมด Kiosk */
    fun kioskApps(c: Context): Set<String> = p(c).getStringSet("kiosk_apps", emptySet())?.toSet() ?: emptySet()
    fun setKioskApps(c: Context, pkgs: Set<String>) = p(c).edit().putStringSet("kiosk_apps", pkgs).apply()
    /** ค่าระบบเดิมก่อนเปิด Kiosk (ไว้คืนตอนปิด) */
    fun kioskSnapshot(c: Context): String = p(c).getString("kiosk_snapshot", "") ?: ""
    fun setKioskSnapshot(c: Context, s: String) = p(c).edit().putString("kiosk_snapshot", s).apply()

    /** Admin จำ PIN ล่าสุดของแต่ละเครื่อง */
    fun savedPin(c: Context, host: String): String = p(c).getString("pin_$host", "") ?: ""
    fun savePin(c: Context, host: String, pin: String) = p(c).edit().putString("pin_$host", pin).apply()

    fun lastHosts(c: Context): List<String> =
        (p(c).getString("hosts", "") ?: "").split(",").filter { it.isNotBlank() }

    fun addHost(c: Context, host: String) {
        val l = (listOf(host) + lastHosts(c).filter { it != host }).take(10)
        p(c).edit().putString("hosts", l.joinToString(",")).apply()
    }

    /** Admin: เครื่องที่เคยเจอ (key -> {name, host, port, web}) — โชว์ค้างไว้แม้ตอนนี้เครื่องหลับ */
    fun knownDevices(c: Context): org.json.JSONObject =
        runCatching { org.json.JSONObject(p(c).getString("known_devs", "{}") ?: "{}") }.getOrDefault(org.json.JSONObject())

    fun setKnownDevices(c: Context, o: org.json.JSONObject) =
        p(c).edit().putString("known_devs", o.toString()).apply()

    /** Admin: การตั้งค่าที่คัดลอกไว้จากเครื่องต้นแบบ (ไว้วางใส่เครื่องอื่น) */
    fun configClip(c: Context): org.json.JSONObject? =
        runCatching { org.json.JSONObject(p(c).getString("cfg_clip", "") ?: "") }.getOrNull()

    fun setConfigClip(c: Context, o: org.json.JSONObject) =
        p(c).edit().putString("cfg_clip", o.toString()).apply()
}
