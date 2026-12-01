package com.office.mdm.agent

import android.content.Context
import android.net.Uri
import android.os.IBinder
import android.os.Parcel
import android.util.Log
import com.idata.coreapi.provider.BinderParcelable

/**
 * ตัวเรียก iData CoreService (มีเฉพาะเครื่อง iData เช่น K8) — คุมระบบได้โดยไม่ต้องเป็น Device Owner
 * ขอ binder ผ่าน content://idatacoreapi (ของ com.idata.mdmpro) แล้วเรียกตามรหัสคำสั่งของ IIDataCoreService
 * เครื่องที่ไม่ใช่ iData: available() = false และทุกคำสั่งไม่ทำอะไร
 */
object IDataCore {
    private const val TAG = "IDataCore"
    private const val DESC = "com.idata.coreservice.IIDataCoreService"

    // รหัสคำสั่ง (TRANSACTION_*) ของ IIDataCoreService
    private const val SET_HOME_KEY_DISABLED = 1
    private const val IS_HOME_KEY_DISABLED = 2
    private const val SET_RECENT_KEY_DISABLED = 3
    private const val IS_RECENT_KEY_DISABLED = 4
    private const val SET_STATUS_BAR_DISABLED = 7
    private const val IS_STATUS_BAR_DISABLED = 8
    private const val SET_DEFAULT_LAUNCHER = 9
    private const val CLEAR_DEFAULT_LAUNCHER = 10

    @Volatile private var cached: IBinder? = null

    private fun binder(ctx: Context): IBinder? {
        cached?.let { if (it.isBinderAlive) return it }
        return try {
            val c = ctx.contentResolver.query(
                Uri.parse("content://idatacoreapi"), null, null, arrayOf("iDataCoreBinderApi"), null
            )
            val ex = c?.extras
            c?.close()
            ex?.classLoader = BinderParcelable::class.java.classLoader
            @Suppress("DEPRECATION")
            val b = (ex?.getParcelable<android.os.Parcelable>("binder") as? BinderParcelable)?.mBinder
            cached = b
            b
        } catch (t: Throwable) {
            Log.i(TAG, "iData CoreService ไม่พร้อม: $t")
            null
        }
    }

    fun available(ctx: Context): Boolean =
        runCatching { binder(ctx)?.interfaceDescriptor == DESC }.getOrDefault(false)

    /** เรียกคำสั่ง; write = เขียนพารามิเตอร์, read = อ่านผลลัพธ์ (ข้ามได้ถ้าไม่มีค่าคืน) */
    private fun <T> call(ctx: Context, code: Int, def: T, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        val b = binder(ctx) ?: return def
        val d = Parcel.obtain(); val r = Parcel.obtain()
        return try {
            d.writeInterfaceToken(DESC)
            write(d)
            b.transact(code, d, r, 0)
            r.readException()
            read(r)
        } catch (t: Throwable) {
            Log.w(TAG, "call $code ล้มเหลว: $t")
            def
        } finally { d.recycle(); r.recycle() }
    }

    private fun getBool(ctx: Context, code: Int): Boolean? =
        call<Boolean?>(ctx, code, null, {}) { it.readInt() != 0 }

    private fun setBool(ctx: Context, code: Int, v: Boolean, hasResult: Boolean): Boolean =
        call(ctx, code, false, { it.writeInt(if (v) 1 else 0) }) { if (hasResult) it.readInt() != 0 else true }

    fun isStatusBarDisabled(ctx: Context) = getBool(ctx, IS_STATUS_BAR_DISABLED)
    fun setStatusBarDisabled(ctx: Context, v: Boolean) = setBool(ctx, SET_STATUS_BAR_DISABLED, v, false)
    fun isRecentKeyDisabled(ctx: Context) = getBool(ctx, IS_RECENT_KEY_DISABLED)
    fun setRecentKeyDisabled(ctx: Context, v: Boolean) = setBool(ctx, SET_RECENT_KEY_DISABLED, v, true)
    fun isHomeKeyDisabled(ctx: Context) = getBool(ctx, IS_HOME_KEY_DISABLED)
    fun setHomeKeyDisabled(ctx: Context, v: Boolean) = setBool(ctx, SET_HOME_KEY_DISABLED, v, true)

    fun setDefaultLauncher(ctx: Context, pkg: String, cls: String): Boolean =
        call(ctx, SET_DEFAULT_LAUNCHER, false, { it.writeString(pkg); it.writeString(cls) }) { it.readInt() != 0 }

    fun clearDefaultLauncher(ctx: Context, pkg: String): Boolean =
        call(ctx, CLEAR_DEFAULT_LAUNCHER, false, { it.writeString(pkg) }) { it.readInt() != 0 }
}
