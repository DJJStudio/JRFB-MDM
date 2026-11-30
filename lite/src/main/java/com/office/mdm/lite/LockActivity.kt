package com.office.mdm.lite

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** หน้าใส่รหัสผ่านก่อนเปิดแอปที่ถูกล็อก (เต็มจอ ทับแอปที่ล็อก) */
class LockActivity : Activity() {

    private var pkg: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pkg = intent.getStringExtra("pkg") ?: ""

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0D1117"))
            setPadding(px(32), px(32), px(32), px(32))
        }
        val appName = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) { pkg }

        root.addView(TextView(this).apply {
            text = "🔒"
            textSize = 42f
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "$appName ถูกล็อก\nใส่รหัสผ่านเพื่อเปิด"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(0, px(12), 0, px(16))
        })
        val et = EditText(this).apply {
            hint = "รหัสผ่าน"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(et, LinearLayout.LayoutParams(px(240), ViewGroup.LayoutParams.WRAP_CONTENT))
        val msg = TextView(this).apply { setTextColor(Color.parseColor("#F85149")); textSize = 13f }
        root.addView(msg)
        root.addView(Button(this).apply {
            text = "ปลดล็อก"
            setOnClickListener {
                if (Prefs.checkPassword(this@LockActivity, et.text.toString())) {
                    LockService.unlocked.add(pkg)
                    done()
                } else {
                    msg.text = "รหัสผ่านไม่ถูกต้อง"
                    et.setText("")
                }
            }
        })
        root.addView(Button(this).apply {
            text = "ยกเลิก (กลับหน้าหลัก)"
            setOnClickListener { goHome(); done() }
        })
        setContentView(root)
    }

    private fun done() {
        LockService.lockShowing = false
        finish()
    }

    private fun goHome() {
        val i = android.content.Intent(android.content.Intent.ACTION_MAIN)
        i.addCategory(android.content.Intent.CATEGORY_HOME)
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    @Deprecated("back = กลับหน้าหลัก")
    override fun onBackPressed() {
        goHome()
        done()
    }

    override fun onDestroy() {
        LockService.lockShowing = false
        super.onDestroy()
    }
}
