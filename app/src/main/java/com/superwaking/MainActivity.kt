package com.superwaking

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val TWELVE_HOURS = 12 * 60 * 60 * 1000L

class MainActivity : Activity() {

    private lateinit var store: Store
    private lateinit var status: TextView
    private lateinit var perms: TextView
    private lateinit var sentence: EditText
    private lateinit var closeParagraph: EditText
    private lateinit var contractField: EditText
    private lateinit var alarmList: LinearLayout
    private val uiHandler = Handler(Looper.getMainLooper())
    private var qrDialog: AlertDialog? = null
    private var promptReader: WakePromptReader? = null
    private var alarmObserver: SharedPreferences.OnSharedPreferenceChangeListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = Store(this)
        status = findViewById(R.id.status)
        perms = findViewById(R.id.perms)
        sentence = findViewById(R.id.sentence)
        closeParagraph = findViewById(R.id.closeParagraph)
        contractField = findViewById(R.id.contract)
        alarmList = findViewById(R.id.alarmList)

        sentence.setText(store.sentence)
        closeParagraph.setText(store.closeParagraph)
        contractField.setText(store.contract)

        findViewById<Button>(R.id.btnAdd).setOnClickListener { addAlarm() }
        findViewById<Button>(R.id.btnSave).setOnClickListener { saveSettings() }
        findViewById<Button>(R.id.btnTest).setOnClickListener { testVibration() }
        findViewById<Button>(R.id.btnNow).setOnClickListener { testRing() }
        findViewById<Button>(R.id.btnSoundTest).setOnClickListener { testSound() }
        findViewById<Button>(R.id.btnPerms).setOnClickListener { permissionsFlow() }
        findViewById<Button>(R.id.btnBrowsePrompts).setOnClickListener {
            promptReader?.close()
            promptReader = WakePromptReader(this).also { it.open() }
        }
        findViewById<Button>(R.id.btnBindQr).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                bindWakeQr()
            } else {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), WakeQr.CAMERA_REQUEST)
            }
        }
        findViewById<CheckBox>(R.id.qrEnabled).setOnClickListener { view ->
            store.wakeQrEnabled = (view as CheckBox).isChecked
            refreshQrSettings()
        }
        findViewById<CheckBox>(R.id.soundEnabled).isChecked = store.soundEnabled
        findViewById<EditText>(R.id.soundMinutes).setText(store.soundAfterMin.toString())
        findViewById<EditText>(R.id.graceSeconds).setText(store.graceSeconds.toString())
        findViewById<EditText>(R.id.soundRampMin).setText(store.soundRampMin.toString())

        findViewById<Button>(R.id.btnUpdate).apply {
            text = "检查更新（当前 ${BuildConfig.VERSION_NAME}）"
            setOnClickListener { Updater.check(this@MainActivity, silent = false) }
        }
    }

    override fun onResume() {
        super.onResume()
        if (openActiveAlarm()) return
        alarmObserver = store.observeAlarms {
            uiHandler.post { if (alarmObserver != null) openActiveAlarm() }
        }
        refresh()
        autoCheckUpdate()
        if (store.contractReminder) AlarmScheduler.scheduleContract(this)

        if (intent?.getBooleanExtra("open_contract", false) == true) {
            intent.removeExtra("open_contract")
            contractField.requestFocus()
            toast("写下明天起床后要做的第一件事，然后点「保存设置」")
        }
    }

    override fun onPause() {
        alarmObserver?.let { store.stopObservingAlarms(it) }
        alarmObserver = null
        val text = contractField.text.toString().trim()
        if (text != store.contract) {
            store.contract = text
            store.contractAt = System.currentTimeMillis()
        }
        super.onPause()
    }

    override fun onStop() {
        promptReader?.close()
        promptReader = null
        qrDialog?.dismiss()
        qrDialog = null
        super.onStop()
    }

    private fun openActiveAlarm(): Boolean {
        if (store.activeAlarm() == null) return false
        startActivity(AlarmActivity.openIntent(this))
        return true
    }

    private fun autoCheckUpdate() {
        val now = System.currentTimeMillis()
        if (now - store.lastCheck < 24 * 60 * 60 * 1000L) return
        store.lastCheck = now
        Updater.check(this, silent = true)
    }

    // ---------------- 闹钟列表 ----------------

    private fun addAlarm() {
        val cal = Calendar.getInstance()
        TimePickerDialog(
            this,
            { _, h, m ->
                val alarm = Alarm(
                    id = store.newAlarmId(),
                    hour = h,
                    minute = m,
                    enabled = true
                )
                alarm.nextAt = AlarmScheduler.nextTrigger(h, m)
                AlarmScheduler.schedule(this, alarm)
                store.updateAlarm(alarm)
                Diagnostics.log(this, "alarm_added id=${alarm.id} $h:$m")
                toast("已添加 ${"%02d:%02d".format(h, m)}")
                refresh()
            },
            cal.get(Calendar.HOUR_OF_DAY),
            cal.get(Calendar.MINUTE),
            true
        ).show()
    }

    private fun refresh() {
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val alarms = store.alarms().filterNot { it.isTest }

        status.text = if (alarms.isEmpty()) {
            "还没有闹钟"
        } else {
            val on = alarms.count { it.enabled }
            "${alarms.size} 个闹钟 · $on 个已启用"
        }

        alarmList.removeAllViews()
        alarms.forEach { a ->
            val row = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setBackgroundResource(R.drawable.wake_card)
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(10), dp(10), dp(10))
            }
            val label = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                orientation = LinearLayout.VERTICAL
                setPaddingRelative(0, 0, dp(8), 0)
            }
            label.addView(TextView(this).apply {
                text = "%02d:%02d".format(a.hour, a.minute)
                textSize = 26f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                fontFeatureSettings = "tnum"
                setTextColor(getColor(R.color.wake_ink))
            })
            label.addView(TextView(this).apply {
                textSize = 13f
                setTextColor(getColor(R.color.wake_muted))
                text = when {
                    !a.enabled -> "已关闭"
                    a.chainActive -> "正在响铃"
                    else -> "下次 ${fmt.format(Date(a.nextAt))}"
                }
            })
            val edit = Button(this, null, 0, R.style.WakeButton).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                text = "改时"
                isEnabled = !a.chainActive
                setOnClickListener { editAlarm(a.id) }
            }
            val btn = Button(this, null, 0, R.style.WakeButton).apply {
                text = when {
                    !a.enabled -> "重新启用"
                    else -> "关闭"
                }
                setOnClickListener {
                    if (!a.enabled) enableAlarm(a.id) else requestDisableToggle(a.id)
                }
            }
            row.addView(label)
            row.addView(edit)
            row.addView(btn)
            alarmList.addView(row)
        }

        findViewById<Button>(R.id.btnNow).isEnabled = store.findAlarm(Alarm.TEST_ID) == null
        refreshQrSettings()
        refreshPermissions()
        findViewById<TextView>(R.id.diag).text = Diagnostics.tail(this, 12)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun refreshQrSettings() {
        val bound = store.wakeQrDigest != null
        findViewById<CheckBox>(R.id.qrEnabled).apply {
            isEnabled = bound
            isChecked = store.wakeQrEnabled
        }
        findViewById<TextView>(R.id.qrStatus).text = if (bound) {
            if (store.wakeQrEnabled) "已启用。响铃时需扫描已绑定的二维码。" else "已绑定，扫码未启用。"
        } else {
            "可选。先选一张放在床边够不着的位置，再用相机绑定。"
        }
        findViewById<Button>(R.id.btnBindQr).text = if (bound) "更换二维码" else "绑定二维码"
    }

    private fun bindWakeQr() {
        if (openActiveAlarm()) return
        qrDialog?.dismiss()
        qrDialog = QrScanner(
            this,
            "绑定起床二维码",
            accept = { text ->
                store.wakeQrDigest = WakeQr.digest(text)
                refreshQrSettings()
                toast("二维码已绑定")
                true
            },
            onUnavailable = { toast("相机暂时不可用，请稍后重试") }
        ).show()
    }

    /**
     * 改时间：提前 = 加强，直接生效；推后 = 放宽，需要口令。
     * 响铃进行中禁止修改，否则等于不用输句子就掐断链条。
     */
    private fun editAlarm(id: Int) {
        val alarm = store.findAlarm(id) ?: return
        if (alarm.chainActive) {
            toast("先完成这次响铃，再改时间")
            return
        }
        TimePickerDialog(
            this,
            { _, h, m ->
                applyAlarmTime(id, h, m)
            },
            alarm.hour,
            alarm.minute,
            true
        ).show()
    }

    private fun applyAlarmTime(id: Int, hour: Int, minute: Int, verified: Boolean = false) {
        val alarm = store.findAlarm(id) ?: return
        val now = System.currentTimeMillis()
        if (alarm.chainActive || alarm.enabled && alarm.nextAt in 1L..now) {
            toast("先完成这次响铃，再改时间")
            return
        }
        val next = AlarmScheduler.nextTrigger(hour, minute, now)
        val pushedLater = alarm.enabled && alarm.nextAt > 0 && next > alarm.nextAt
        if (pushedLater && !verified) {
            requireParagraph("推迟闹钟", "输入长口令来确认把闹钟往后改。") {
                applyAlarmTime(id, hour, minute, verified = true)
            }
            return
        }
        alarm.hour = hour
        alarm.minute = minute
        alarm.nextAt = next
        store.updateAlarm(alarm)
        if (alarm.enabled) AlarmScheduler.schedule(this, alarm)
        Diagnostics.log(this, "alarm_edit id=$id $hour:$minute later=$pushedLater")
        toast("已改为 ${"%02d:%02d".format(hour, minute)}")
        refresh()
    }

    /** 重新启用是加强约束，不需要口令。 */
    private fun enableAlarm(id: Int) {
        val alarm = store.findAlarm(id) ?: return
        alarm.enabled = true
        alarm.pendingDisableAt = 0
        alarm.chainActive = false
        alarm.nextAt = AlarmScheduler.nextTrigger(alarm.hour, alarm.minute)
        store.updateAlarm(alarm)
        AlarmScheduler.schedule(this, alarm)
        Diagnostics.log(this, "alarm_enabled id=$id")
        toast("已启用 ${"%02d:%02d".format(alarm.hour, alarm.minute)}")
        refresh()
    }

    /**
     * 关闭闹钟：立即生效，但必须逐字输入一段约 60 字的长口令。
     * 半睡状态几乎不可能完成，清醒时的紧急情况则能马上关掉。
     */
    private fun requestDisableToggle(id: Int) {
        val alarm = store.findAlarm(id) ?: return
        if (!alarm.enabled) {
            toast("这个闹钟已经关闭")
            return
        }
        requireParagraph(
            "关闭 ${"%02d:%02d".format(alarm.hour, alarm.minute)} 的闹钟",
            "关闭会立即生效。输入下面的长口令来确认："
        ) {
            val latest = store.findAlarm(id) ?: return@requireParagraph
            latest.enabled = false
            latest.pendingDisableAt = 0
            latest.chainActive = false
            store.updateAlarm(latest)
            AlarmScheduler.cancel(this, id)
            Diagnostics.log(this, "alarm_disabled id=$id")
            toast("已关闭")
            refresh()
        }
    }

    // ---------------- 设置 ----------------

    private fun saveSettings() {
        val text = sentence.text.toString().trim()
        if (text.length < 4) {
            toast("句子太短，至少 4 个字")
            return
        }
        val paragraph = closeParagraph.text.toString().trim()
        if (paragraph.length < 20) {
            toast("长口令太短，至少 20 个字")
            return
        }
        val changed = text != store.sentence || paragraph != store.closeParagraph
        if (changed && anyAlarmSoon()) {
            requireParagraph(
                "修改承诺",
                "12 小时内还有闹钟要响。修改句子或长口令，要先输入当前长口令。"
            ) { applySettings(text, paragraph) }
        } else {
            applySettings(text, paragraph)
        }
    }

    private fun anyAlarmSoon(): Boolean {
        val now = System.currentTimeMillis()
        return store.alarms().any {
            !it.isTest && it.enabled && (it.chainActive || it.nextAt - now <= TWELVE_HOURS)
        }
    }

    private fun applySettings(text: String, paragraph: String) {
        store.sentence = text
        store.closeParagraph = paragraph
        val contract = contractField.text.toString().trim()
        if (contract != store.contract) {
            store.contract = contract
            store.contractAt = System.currentTimeMillis()
        }
        store.soundEnabled = findViewById<CheckBox>(R.id.soundEnabled).isChecked
        store.soundAfterMin = findViewById<EditText>(R.id.soundMinutes)
            .text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 5
        store.graceSeconds = findViewById<EditText>(R.id.graceSeconds)
            .text.toString().toIntOrNull()?.coerceIn(0, 120) ?: 45
        store.soundRampMin = findViewById<EditText>(R.id.soundRampMin)
            .text.toString().toIntOrNull()?.coerceIn(0, 15) ?: 3
        if (store.contractReminder) AlarmScheduler.scheduleContract(this)
        toast("已保存")
        refresh()
    }

    /** 所有“放宽约束”的动作统一走这里：逐字输入当前长口令，立即生效。 */
    private fun requireParagraph(title: String, message: String, onOk: () -> Unit) {
        val target = store.closeParagraph
        val input = EditText(this).apply {
            hint = "逐字输入上面的长口令"
            isLongClickable = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 6
        }
        val err = TextView(this).apply {
            setTextColor(0xFFD32F2F.toInt())
            textSize = 13f
            setPadding(dp(4), dp(6), dp(4), 0)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
            addView(err)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage("$message\n\n$target")
            .setView(box)
            .setPositiveButton("确认", null)
            .setNegativeButton("算了", null)
            .create()
        dialog.setOnShowListener {
            // 输错不关窗、不清空，保留已输入内容并指出第一个不一致的位置
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val typed = norm(input.text.toString())
                val wanted = norm(target)
                if (typed == wanted) {
                    dialog.dismiss()
                    onOk()
                } else {
                    val at = firstDiff(typed, wanted)
                    if (typed.isNotEmpty()) input.setSelection(at.coerceIn(0, input.length()))
                    err.text = mismatchHint(typed, wanted, at)
                }
            }
        }
        dialog.show()
    }

    private fun firstDiff(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    private fun mismatchHint(typed: String, target: String, at: Int): String = when {
        typed.isEmpty() -> "还没有输入"
        at == typed.length && typed.length < target.length ->
            "已输入 ${typed.length}/${target.length} 字，继续"
        at == target.length && typed.length > target.length ->
            "已输入 ${typed.length} 字，比口令多 ${typed.length - target.length} 字"
        else -> "从第 ${at + 1} 个字开始不一致（已输入 ${typed.length}/${target.length} 字）"
    }

    private fun norm(s: String) = s.replace(Regex("\\s+"), "").trim()

    // ---------------- 测试 ----------------

    private fun testVibration() {
        val v = getSystemService(Vibrator::class.java)
        if (v == null || !v.hasVibrator()) {
            toast("本机没有可用的振动器")
            return
        }
        val timings = longArrayOf(0, 1000, 500, 1000, 500, 1000, 500, 1000, 500, 2000)
        v.vibrate(VibrationEffectCompat.make(timings, v.hasAmplitudeControl()))
        toast("振动 8 秒；此时可按音量键试试是否有效")
    }

    private fun testSound() {
        SoundAlert.play(this)
        toast("用闹钟音量播放 10 秒；听不到就去查系统「闹钟音量」")
        uiHandler.postDelayed({ SoundAlert.stop() }, 10_000L)
    }

    /** 通过系统排程测试锁屏响铃。 */
    private fun testRing() {
        if (store.findAlarm(Alarm.TEST_ID) != null) return
        val alarm = Alarm(
            Alarm.TEST_ID,
            hour = 0,
            minute = 0,
            nextAt = System.currentTimeMillis() + 5_000L
        )
        store.updateAlarm(alarm)
        AlarmScheduler.schedule(this, alarm)
        toast("约 5 秒后测试响铃，现在可以锁屏")
        refresh()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------- 权限 ----------------

    private fun permissionsFlow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !AlarmScheduler.canScheduleExact(this)) {
            openSafely(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val nm = getSystemService(NotificationManager::class.java)
            if (!nm.canUseFullScreenIntent()) {
                openSafely(
                    Intent(
                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:$packageName")
                    )
                )
                return
            }
        }
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            openSafely(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        openSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        toast("系统级权限都开了；这里再手动确认「自启动」「后台活动」")
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == WakeQr.CAMERA_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) bindWakeQr()
            else toast("允许使用相机后才能绑定二维码")
            return
        }
        refresh()
    }

    private fun refreshPermissions() {
        val nm = getSystemService(NotificationManager::class.java)
        val exact = AlarmScheduler.canScheduleExact(this)
        val fsi = if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val battery = getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(packageName)
        val vibOn = Settings.System.getInt(contentResolver, Settings.System.VIBRATE_ON, 1) == 1

        perms.text = buildString {
            appendLine("精确闹钟：${mark(exact)}")
            appendLine("全屏通知：${mark(fsi)}")
            appendLine("通知权限：${mark(notif)}")
            appendLine("电池优化：${if (battery) "已忽略 ✓" else "受限 ✗"}")
            appendLine("系统振动开关：${mark(vibOn)}")
            val (av, amax) = SoundAlert.alarmVolume(this@MainActivity)
            appendLine("闹钟音量：$av/$amax")
        }
    }

    private fun mark(ok: Boolean) = if (ok) "✓" else "✗ 需处理"

    private fun openSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            toast("打不开对应设置页，请手动到系统设置里找")
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}

/** 振幅控制只在部分机型可用，做个兼容壳。 */
object VibrationEffectCompat {
    // repeat = -1：只播放一遍。0 会无限循环，测试振动就成了停不下来
    fun make(timings: LongArray, amplitude: Boolean): android.os.VibrationEffect =
        if (amplitude) {
            android.os.VibrationEffect.createWaveform(
                timings,
                intArrayOf(0, 255, 0, 255, 0, 255, 0, 255, 0, 255),
                -1
            )
        } else {
            android.os.VibrationEffect.createWaveform(timings, -1)
        }
}
