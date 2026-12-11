package com.superwaking

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView

private const val QUIET_MS = 30_000L

/**
 * 响铃界面：覆盖锁屏、常亮、吞掉返回键。
 * 输入正确句子后完成响铃任务，启用扫码时还需要扫已绑定的二维码。
 */
class AlarmActivity : Activity() {

    private var done = false

    private var quietActive = false
    private lateinit var store: Store
    private lateinit var input: EditText
    private lateinit var error: TextView
    private var displayedAlarm: Alarm? = null
    private var alarmObserver: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var qrDialog: AlertDialog? = null
    private var promptPage = 0
    private lateinit var promptTitles: Array<String>
    private lateinit var promptBodies: Array<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContentView(R.layout.activity_alarm)

        Diagnostics.log(this, "activity_create")
        store = Store(this)
        input = findViewById(R.id.input)
        error = findViewById(R.id.error)
        promptTitles = resources.getStringArray(R.array.wake_prompt_titles)
        promptBodies = resources.getStringArray(R.array.wake_prompt_bodies)
        promptPage = (savedInstanceState?.getInt("promptPage") ?: 0).coerceIn(promptTitles.indices)
        findViewById<Button>(R.id.btnChoosePrompt).setOnClickListener { showPromptPicker() }
        findViewById<Button>(R.id.promptPrevious).setOnClickListener { selectPromptPage(promptPage - 1) }
        findViewById<Button>(R.id.promptNext).setOnClickListener { selectPromptPage(promptPage + 1) }
        findViewById<Button>(R.id.promptPage).setOnClickListener { showPromptPicker() }
        showPrompt()

        // 打字就安静 30 秒：手在动说明人醒了，没必要继续吵别人。
        // 停手 30 秒、离开界面或熄屏，振动自动回来。
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (s.isNullOrEmpty()) return
                error.text = ""
                quietActive = true
                tellService(AlarmService.ACTION_QUIET, QUIET_MS)
            }
        })

        findViewById<Button>(R.id.btnDone).setOnClickListener {
            if (normalize(input.text.toString()) == normalize(store.sentence)) {
                val expectedQr = store.wakeQrDigest.takeIf { store.wakeQrEnabled }
                if (expectedQr == null) completeAlarm() else scanToComplete(expectedQr)
            } else {
                input.setText("")
                error.text = "句子还不一致，请按上面的内容重输。"
            }
        }
        findViewById<Button>(R.id.btnExitTest).setOnClickListener {
            if (displayedAlarm?.isTest == true) completeAlarm()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("promptPage", promptPage)
        super.onSaveInstanceState(outState)
    }

    private fun showPromptPicker() {
        AlertDialog.Builder(this)
            .setTitle("现在更像哪种情况？")
            .setSingleChoiceItems(promptTitles, promptPage) { dialog, page ->
                dialog.dismiss()
                getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                selectPromptPage(page)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun selectPromptPage(page: Int) {
        promptPage = page.coerceIn(promptTitles.indices)
        showPrompt()
        val scroll = findViewById<ScrollView>(R.id.alarmScroll)
        val card = findViewById<View>(R.id.promptCard)
        scroll.post { scroll.smoothScrollTo(0, card.top) }
    }

    private fun showPrompt() {
        findViewById<TextView>(R.id.promptTitle).text = promptTitles[promptPage]
        findViewById<TextView>(R.id.promptBody).text = promptBodies[promptPage]
        findViewById<Button>(R.id.promptPage).text = "目录 ${promptPage + 1}/${promptTitles.size}"
        findViewById<Button>(R.id.promptPrevious).isEnabled = promptPage > 0
        findViewById<Button>(R.id.promptNext).isEnabled = promptPage < promptTitles.lastIndex
    }

    private fun scanToComplete(expectedQr: String) {
        val alarm = displayedAlarm ?: return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        quietActive = true
        tellService(AlarmService.ACTION_QUIET, QUIET_MS)

        var accepted = false
        qrDialog = QrScanner(
            this,
            "走到二维码前扫描",
            accept = { text ->
                accepted = alarm.sameRing(store.activeAlarm()) && WakeQr.digest(text) == expectedQr
                if (accepted) completeAlarm()
                accepted
            },
            onUnavailable = {
                if (!isFinishing && alarm.sameRing(store.activeAlarm())) {
                    qrDialog = AlertDialog.Builder(this)
                        .setTitle("相机暂时不可用")
                        .setMessage("句子已经验证，可以仅本次用句子完成。")
                        .setPositiveButton("仅本次用句子完成") { _, _ ->
                            if (alarm.sameRing(store.activeAlarm())) completeAlarm()
                        }
                        .setNegativeButton("返回", null)
                        .show()
                }
            },
            message = "振动暂缓 30 秒。走到二维码前，把它放进取景框。",
            onClosed = {
                if (!accepted && alarm.sameRing(store.activeAlarm())) resumeVibration()
            }
        ).show()
    }

    private fun resumeVibration() {
        if (quietActive) {
            quietActive = false
            tellService(AlarmService.ACTION_LOUD, 0L)
        }
    }

    override fun onStart() {
        super.onStart()
        Diagnostics.log(this, "activity_start")
        if (!showActiveAlarm()) return
        alarmObserver = store.observeAlarms {
            input.post { if (alarmObserver != null && !isFinishing) showActiveAlarm() }
        }
        try {
            startService(Intent(this, AlarmService::class.java))
        } catch (e: Exception) {
            Diagnostics.log(this, "activity_start_service_failed ${e.javaClass.simpleName}")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showActiveAlarm()
    }

    private fun showActiveAlarm(): Boolean {
        val alarm = store.activeAlarm()
        if (alarm == null) {
            finish()
            return false
        }
        val previous = displayedAlarm
        if (previous?.sameRing(alarm) != true) {
            qrDialog?.dismiss()
            qrDialog = null
            if (previous != null) {
                promptPage = 0
                showPrompt()
            }
            input.setText("")
            error.text = ""
            resumeVibration()
        }
        displayedAlarm = alarm
        findViewById<TextView>(R.id.ringTitle).text =
            if (alarm.isTest) "测试响铃" else "起床时间到了"
        findViewById<TextView>(R.id.ringTime).apply {
            visibility = if (alarm.isTest) View.GONE else View.VISIBLE
            text = "%02d:%02d".format(alarm.hour, alarm.minute)
        }
        findViewById<TextView>(R.id.count).text = "第 ${alarm.ringCount} 次响铃"
        findViewById<TextView>(R.id.target).text = store.sentence
        findViewById<Button>(R.id.btnDone).text =
            if (store.wakeQrEnabled) "验证句子并扫码" else "完成起床任务"
        val freshContract = !alarm.isTest && store.contract.isNotBlank() &&
            System.currentTimeMillis() - store.contractAt < 36 * 60 * 60 * 1000L
        findViewById<TextView>(R.id.contract).apply {
            visibility = if (freshContract) View.VISIBLE else View.GONE
            text = "起床后：${store.contract}"
        }
        findViewById<Button>(R.id.btnExitTest).visibility =
            if (alarm.isTest) View.VISIBLE else View.GONE
        return true
    }

    override fun onStop() {
        alarmObserver?.let { store.stopObservingAlarms(it) }
        alarmObserver = null
        qrDialog?.dismiss()
        qrDialog = null
        super.onStop()
        Diagnostics.log(this, "activity_stop done=$done")
        // 人离开输入界面就恢复振动，静音只服务于“正在打字”
        if (!done) resumeVibration()
    }

    private fun tellService(action: String, ms: Long) {
        try {
            val i = Intent(this, AlarmService::class.java).setAction(action)
            if (action == AlarmService.ACTION_QUIET) {
                i.putExtra(AlarmService.EXTRA_QUIET_MS, ms)
            }
            startService(i)
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        Diagnostics.log(this, "activity_destroy done=$done")
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 故意什么都不做：返回键不能关闹钟
    }

    private fun completeAlarm() {
        val alarm = store.activeAlarm()
        val displayed = displayedAlarm
        if (alarm == null || displayed?.sameRing(alarm) != true) {
            showActiveAlarm()
            return
        }
        val rings = alarm.ringCount
        Diagnostics.log(this, "dismiss_ok id=${alarm.id} n=$rings")
        AlarmScheduler.cancel(this, alarm.id)
        if (alarm.isTest) {
            store.removeTestAlarm()
        } else {
            store.streak = if (rings <= 1) store.streak + 1 else 0
            alarm.chainActive = false
            alarm.ringCount = 0
            alarm.ringStartedAt = 0L
            val now = System.currentTimeMillis()
            if (alarm.pendingDisableAt in 1L..now) {
                alarm.enabled = false
                alarm.pendingDisableAt = 0
            } else {
                alarm.nextAt = AlarmScheduler.nextTrigger(alarm.hour, alarm.minute, now)
            }
            store.updateAlarm(alarm)
            if (alarm.enabled) AlarmScheduler.schedule(this, alarm)
        }

        if (store.activeAlarm() != null) {
            showActiveAlarm()
            tellService(AlarmService.ACTION_RING_CHANGED, 0L)
            return
        }

        done = true
        getSystemService(NotificationManager::class.java).cancel(AlarmService.NOTIF_ID)
        stopService(Intent(this, AlarmService::class.java))
        if (!alarm.isTest) {
            startActivity(
                Intent(this, DoneActivity::class.java)
                    .putExtra("ringCount", rings)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        finish()
    }

    private fun normalize(s: String): String =
        s.replace(Regex("\\s+"), "").trim()

    private fun Alarm.sameRing(other: Alarm?): Boolean =
        other != null && id == other.id && ringStartedAt == other.ringStartedAt

    companion object {
        fun openIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
