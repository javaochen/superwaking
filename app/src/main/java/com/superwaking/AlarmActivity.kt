package com.superwaking

import android.app.Activity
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
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

private const val QUIET_MS = 30_000L

/**
 * 响铃界面：覆盖锁屏、常亮、吞掉返回键。
 * 只有逐字输入正确句子才会停止振动并排下一次。
 */
class AlarmActivity : Activity() {

    private var done = false

    private var quietActive = false
    private lateinit var store: Store
    private lateinit var input: EditText
    private lateinit var error: TextView
    private var displayedAlarm: Alarm? = null
    private var alarmObserver: SharedPreferences.OnSharedPreferenceChangeListener? = null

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
                completeAlarm()
            } else {
                input.setText("")
                error.text = "句子还不一致，请按上面的内容重输。"
            }
        }
        findViewById<Button>(R.id.btnExitTest).setOnClickListener {
            if (displayedAlarm?.isTest == true) completeAlarm()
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
        if (previous?.id != alarm.id || previous.ringStartedAt != alarm.ringStartedAt) {
            input.setText("")
            error.text = ""
            if (quietActive) {
                quietActive = false
                tellService(AlarmService.ACTION_LOUD, 0L)
            }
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
        super.onStop()
        Diagnostics.log(this, "activity_stop done=$done")
        // 人离开输入界面就恢复振动，静音只服务于“正在打字”
        if (!done && quietActive) {
            quietActive = false
            tellService(AlarmService.ACTION_LOUD, 0L)
        }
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
        if (alarm == null || displayed?.id != alarm.id ||
            displayed.ringStartedAt != alarm.ringStartedAt
        ) {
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

    companion object {
        fun openIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
