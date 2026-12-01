package com.office.mdm.lite

import android.content.Context
import java.security.MessageDigest

/** เก็บค่าตั้งค่าของ Lite (รหัสผ่าน + รายชื่อแอปที่ล็อก) */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("mdmlite", Context.MODE_PRIVATE)

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    fun pwHash(c: Context): String = p(c).getString("pw", "") ?: ""
    fun setPassword(c: Context, pw: String) = p(c).edit().putString("pw", if (pw.isEmpty()) "" else sha256(pw)).apply()
    fun checkPassword(c: Context, pw: String) = pwHash(c).isNotEmpty() && sha256(pw) == pwHash(c)
    fun hasPassword(c: Context) = pwHash(c).isNotEmpty()

    fun lockedApps(c: Context): Set<String> =
        p(c).getStringSet("locked", emptySet())?.toSet() ?: emptySet()

    fun setLockedApps(c: Context, pkgs: Set<String>) =
        p(c).edit().putStringSet("locked", pkgs).apply()

    // เวอร์ชัน (tag) ที่ผู้ใช้กด "ภายหลัง" ไว้ — จะไม่เด้งซ้ำจนกว่าจะมีเวอร์ชันใหม่กว่านี้
    fun skippedVersion(c: Context): String = p(c).getString("skipver", "") ?: ""
    fun setSkippedVersion(c: Context, v: String) = p(c).edit().putString("skipver", v).apply()
}
