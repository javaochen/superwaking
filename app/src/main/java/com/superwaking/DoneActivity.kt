package com.superwaking

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 输对句子后的 10 秒：不给立刻回去躺下的机会。
 * 前 10 秒按钮不可用，返回键无效；屏幕常亮。
 */
class DoneActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var action: Button
    private var readyAt = 0L
    private var promptReader: WakePromptReader? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_done)
        action = findViewById(R.id.action)
        action.setOnClickListener { finish() }
        findViewById<Button>(R.id.btnReadMorePrompts).setOnClickListener {
            promptReader?.close()
            promptReader = WakePromptReader(this).also { it.open(intent.getStringExtra("promptTitle")) }
        }
        showCompletion(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        promptReader?.close()
        setIntent(intent)
        showCompletion(intent)
    }

    private fun showCompletion(intent: Intent) {
        val store = Store(this)
        val isTest = intent.getBooleanExtra("isTest", false)
        findViewById<TextView>(R.id.date).text =
            SimpleDateFormat("M 月 d 日 EEEE", Locale.CHINA).format(Date())

        val promptAction = intent.getStringExtra("promptAction")
        findViewById<TextView>(R.id.doneHeading).text =
            promptAction ?: "现在起身，\n立即出去走走"
        findViewById<View>(R.id.donePromptCard).visibility =
            if (promptAction == null) View.GONE else View.VISIBLE
        findViewById<TextView>(R.id.donePromptTitle).text = intent.getStringExtra("promptTitle")
        findViewById<TextView>(R.id.donePromptBody).text = intent.getStringExtra("promptBody")

        val freshContract = !isTest && store.contract.isNotBlank() &&
            System.currentTimeMillis() - store.contractAt < 36 * 60 * 60 * 1000L
        findViewById<TextView>(R.id.contract).apply {
            visibility = if (freshContract) View.VISIBLE else View.GONE
            text = "昨晚写下的第一步：${store.contract}"
        }

        val n = intent.getIntExtra("ringCount", 1)
        findViewById<TextView>(R.id.stats).text = if (isTest) "测试完成" else buildString {
            if (n <= 1) append("首次响铃就完成了。") else append("这次响了 $n 轮。")
            if (store.streak > 1) append("\n连续 ${store.streak} 次在第一轮完成。")
        }

        handler.removeCallbacksAndMessages(null)
        action.isEnabled = false

        readyAt = SystemClock.elapsedRealtime() + 10_000L
        Diagnostics.log(this, "done_screen n=$n")
        tick()
    }

    private fun tick() {
        val left = (readyAt - SystemClock.elapsedRealtime() + 999) / 1000
        if (left > 0) {
            action.text = "${left} 秒后可结束"
            handler.postDelayed({ tick() }, 250L)
        } else {
            action.text = "我已经站起来了"
            action.isEnabled = true
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 10 秒内不给退
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onStop() {
        promptReader?.close()
        promptReader = null
        super.onStop()
    }

    companion object {
        internal fun openIntent(context: Context, rings: Int, prompt: WakePrompt, isTest: Boolean): Intent =
            Intent(context, DoneActivity::class.java)
                .putExtra("ringCount", rings)
                .putExtra("isTest", isTest)
                .putExtra("promptTitle", prompt.title)
                .putExtra("promptAction", prompt.action)
                .putExtra("promptBody", prompt.body)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
