package com.superwaking

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import kotlin.random.Random

private const val QUIET_MS = 30_000L
private const val PROMPT_ROTATION_MS = 18_000L
private const val REQ_QR_PERMISSION = 77

/**
 * 响铃界面：覆盖锁屏、常亮、吞掉返回键。
 * 输入正确句子后完成响铃任务，启用扫码时还需要扫已绑定的二维码。
 */
class AlarmActivity : Activity() {

    private var done = false

    private var quietActive = false
    private var pendingQr: String? = null
    private lateinit var store: Store
    private lateinit var input: EditText
    private lateinit var error: TextView
    private var displayedAlarm: Alarm? = null
    private var alarmObserver: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var activeDialog: AlertDialog? = null
    private var promptPage = 0
    private lateinit var prompts: List<WakePrompt>
    private var promptPaused = false
    private var promptFrozen = false
    private val remainingPrompts = mutableListOf<Int>()
    private val promptHandler = Handler(Looper.getMainLooper())
    private val rotatePrompt = Runnable { advancePrompt() }

    /** 响铃最初的静默窗口倒计时 */
    private val graceHandler = Handler(Looper.getMainLooper())
    private val graceTick = object : Runnable {
        override fun run() {
            val alarm = store.activeAlarm() ?: return
            if (displayedAlarm?.sameRing(alarm) != true) return
            if (updateGraceUi(alarm)) graceHandler.postDelayed(this, 500L)
        }
    }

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
        prompts = WakePrompt.load(resources)
        val current = store.activeAlarm()
        if (savedInstanceState != null && current != null &&
            current.id == savedInstanceState.getInt("promptAlarmId", -1) &&
            current.ringStartedAt == savedInstanceState.getLong("promptRingAt")
        ) {
            promptPage = savedInstanceState.getInt("promptPage").coerceIn(prompts.indices)
            promptPaused = savedInstanceState.getBoolean("promptPaused")
            promptFrozen = savedInstanceState.getBoolean("promptFrozen")
            savedInstanceState.getIntArray("remainingPrompts")?.forEach {
                if (it in prompts.indices && it != promptPage) remainingPrompts.add(it)
            }
        } else {
            promptPage = Random.nextInt(prompts.size)
        }
        findViewById<Button>(R.id.btnChoosePrompt).setOnClickListener { showPromptPicker() }
        findViewById<Button>(R.id.promptPrevious).setOnClickListener { selectPromptPage(promptPage - 1) }
        findViewById<Button>(R.id.promptNext).setOnClickListener { selectPromptPage(promptPage + 1) }
        findViewById<Button>(R.id.promptPage).setOnClickListener { showPromptPicker() }
        findViewById<Button>(R.id.promptRotation).setOnClickListener {
            promptPaused = !promptPaused
            showPrompt()
            schedulePromptRotation()
        }
        showPrompt()

        // 打字就安静 30 秒：手在动说明人醒了，没必要继续吵别人。
        // 停手 30 秒、离开界面或熄屏，振动自动回来。
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                schedulePromptRotation()
                if (s.isNullOrEmpty()) return
                error.text = ""
                quietActive = true
                tellService(AlarmService.ACTION_QUIET, QUIET_MS)
            }
        })

        findViewById<Button>(R.id.btnDone).setOnClickListener {
            if (normalize(input.text.toString()) == normalize(currentSentence())) {
                val next = store.activeAlarm()
                if (displayedAlarm?.sameRing(next) != true) {
                    showActiveAlarm()
                    return@setOnClickListener
                }
                promptFrozen = true
                showPrompt()
                schedulePromptRotation()
                val expectedQr = qrActive()
                if (expectedQr == null) completeAlarm() else scanToComplete(expectedQr)
            } else {
                // 不清空已输入内容：保留文字、把光标放到不一致处，让用户改而不是重打
                val typed = normalize(input.text.toString())
                val wanted = normalize(currentSentence())
                if (typed.isEmpty()) {
                    error.text = "请按上面的内容输入句子。"
                } else {
                    val n = minOf(typed.length, wanted.length)
                    var i = 0
                    while (i < n && typed[i] == wanted[i]) i++
                    input.setSelection(i.coerceIn(0, input.length()))
                    error.text = if (i == typed.length && typed.length < wanted.length) {
                        "已输入 ${typed.length}/${wanted.length} 字，继续"
                    } else {
                        "从第 ${i + 1} 个字开始不一致，改一下再试。"
                    }
                }
            }
        }
        findViewById<Button>(R.id.btnExitTest).setOnClickListener {
            if (displayedAlarm?.isTest == true) completeAlarm(showTestCompletion = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt("promptPage", promptPage)
        outState.putBoolean("promptPaused", promptPaused)
        outState.putBoolean("promptFrozen", promptFrozen)
        outState.putIntArray("remainingPrompts", remainingPrompts.toIntArray())
        displayedAlarm?.let {
            outState.putInt("promptAlarmId", it.id)
            outState.putLong("promptRingAt", it.ringStartedAt)
        }
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        schedulePromptRotation()
    }

    private fun schedulePromptRotation() {
        promptHandler.removeCallbacks(rotatePrompt)
        if (alarmObserver != null && prompts.size > 1 && hasWindowFocus() &&
            !promptPaused && !promptFrozen && input.text.isEmpty()
        ) {
            promptHandler.postDelayed(rotatePrompt, PROMPT_ROTATION_MS)
        }
    }

    private fun advancePrompt() {
        if (remainingPrompts.isEmpty()) {
            remainingPrompts.addAll(prompts.indices.filter { it != promptPage }.shuffled())
        }
        promptPage = remainingPrompts.removeAt(remainingPrompts.lastIndex)
        showPrompt()
        schedulePromptRotation()
    }

    private fun showPromptPicker() {
        activeDialog = AlertDialog.Builder(this)
            .setTitle("现在更像哪种情况？")
            .setSingleChoiceItems(prompts.map { it.title }.toTypedArray(), promptPage) { dialog, page ->
                dialog.dismiss()
                getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(input.windowToken, 0)
                selectPromptPage(page)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun selectPromptPage(page: Int) {
        promptPaused = true
        promptPage = page.coerceIn(prompts.indices)
        remainingPrompts.remove(promptPage)
        showPrompt()
        schedulePromptRotation()
        scrollToPrompt()
    }

    private fun scrollToPrompt() {
        val scroll = findViewById<ScrollView>(R.id.alarmScroll)
        val card = findViewById<View>(R.id.promptCard)
        scroll.post { scroll.smoothScrollTo(0, card.top) }
    }

    private fun showPrompt() {
        val prompt = prompts[promptPage]
        val needsQr = qrActive() != null
        findViewById<TextView>(R.id.taskInstruction).text =
            if (needsQr) "输入这句话，再扫已绑定的二维码" else "输入这句话，完成后停止响铃"
        findViewById<Button>(R.id.btnDone).text =
            if (needsQr) "验证句子并扫码" else "完成起床任务"
        findViewById<TextView>(R.id.promptLead).text = prompt.action
        findViewById<TextView>(R.id.promptTitle).text = prompt.title
        findViewById<TextView>(R.id.promptAction).text = prompt.action
        findViewById<TextView>(R.id.promptBody).text = prompt.body
        findViewById<Button>(R.id.promptPage).text = "目录 ${promptPage + 1}/${prompts.size}"
        findViewById<Button>(R.id.promptPrevious).isEnabled = promptPage > 0
        findViewById<Button>(R.id.promptNext).isEnabled = promptPage < prompts.lastIndex
        findViewById<Button>(R.id.promptRotation).apply {
            text = when {
                promptFrozen -> "已停止自动切换"
                promptPaused -> "恢复随机切换"
                else -> "暂停随机切换"
            }
            isEnabled = !promptFrozen
        }
    }

    private fun scanToComplete(expectedQr: String) {
        val alarm = displayedAlarm ?: return
        val action = prompts[promptPage].action
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(input.windowToken, 0)
        quietActive = true
        tellService(AlarmService.ACTION_QUIET, QUIET_MS)

        var accepted = false
        activeDialog = QrScanner(
            this,
            "走到二维码前扫描",
            accept = { text ->
                accepted = alarm.sameRing(store.activeAlarm()) && WakeQr.digest(text) == expectedQr
                if (accepted) completeAlarm()
                accepted
            },
            onUnavailable = {
                if (!isFinishing && alarm.sameRing(store.activeAlarm())) {
                    if (checkSelfPermission(Manifest.permission.CAMERA) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        // 权限被收回不是“相机坏了”：不能降级成只用句子，否则二维码形同虚设
                        showCameraPermissionDialog(action, expectedQr)
                    } else {
                        // 权限在、相机确实打不开，才给一次性的句子退路
                        Diagnostics.log(this, "qr_fallback_sentence id=${alarm.id}")
                        activeDialog = AlertDialog.Builder(this)
                            .setTitle("相机暂时不可用")
                            .setMessage("$action\n\n句子已经验证，可以仅本次用句子完成。")
                            .setPositiveButton("仅本次用句子完成") { _, _ ->
                                if (alarm.sameRing(store.activeAlarm())) completeAlarm()
                            }
                            .setNegativeButton("返回", null)
                            .show()
                    }
                }
            },
            message = "$action\n\n振动暂缓 30 秒，请对准绑定的二维码。",
            mismatchMessage = "$action\n\n请对准已绑定的那张二维码。",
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

    /** 扫码启用但相机权限缺失：先请求授权，拒绝则引导去系统设置，不提供句子降级 */
    private fun showCameraPermissionDialog(action: String, expectedQr: String) {
        activeDialog = AlertDialog.Builder(this)
            .setTitle("需要相机权限")
            .setMessage("扫码起床已启用，今天必须授予相机权限并扫码才能完成。\n\n$action")
            .setPositiveButton("授权") { _, _ ->
                pendingQr = expectedQr
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_QR_PERMISSION)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_QR_PERMISSION) return
        val qr = pendingQr ?: return
        pendingQr = null
        val alarm = store.activeAlarm()
        if (alarm == null || displayedAlarm?.sameRing(alarm) != true) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            scanToComplete(qr)
        } else {
            Diagnostics.log(this, "qr_permission_denied")
            activeDialog = AlertDialog.Builder(this)
                .setTitle("没有相机权限")
                .setMessage("扫码起床已启用，需要相机权限才能完成今天这次。\n\n请到系统设置里允许本应用使用相机，回来后点「验证句子并扫码」。")
                .setPositiveButton("去设置") { _, _ ->
                    try {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (_: Exception) {
                    }
                }
                .setNegativeButton("返回", null)
                .show()
        }
    }

    override fun onStart() {
        super.onStart()
        Diagnostics.log(this, "activity_start")
        if (!showActiveAlarm()) return
        alarmObserver = store.observeAlarms {
            input.post { if (alarmObserver != null && !isFinishing) showActiveAlarm() }
        }
        schedulePromptRotation()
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
            activeDialog?.dismiss()
            activeDialog = null
            if (previous != null) {
                promptPage = Random.nextInt(prompts.size)
                promptPaused = false
                promptFrozen = false
                remainingPrompts.clear()
                showPrompt()
            }
            input.setText("")
            error.text = ""
            resumeVibration()
            schedulePromptRotation()
        }
        displayedAlarm = alarm
        findViewById<TextView>(R.id.ringTitle).text =
            if (alarm.isTest) "测试响铃" else "起床时间到了"
        findViewById<TextView>(R.id.ringTime).apply {
            visibility = if (alarm.isTest) View.GONE else View.VISIBLE
            text = "%02d:%02d".format(alarm.hour, alarm.minute)
        }
        findViewById<TextView>(R.id.count).text = "第 ${alarm.ringCount} 次响铃"
        findViewById<TextView>(R.id.target).text = currentSentence()
        val freshContract = !alarm.isTest && store.contract.isNotBlank() &&
            System.currentTimeMillis() - store.contractAt < 36 * 60 * 60 * 1000L
        findViewById<TextView>(R.id.contract).apply {
            visibility = if (freshContract) View.VISIBLE else View.GONE
            text = "起床后：${store.contract}"
        }
        findViewById<Button>(R.id.btnExitTest).visibility =
            if (alarm.isTest) View.VISIBLE else View.GONE
        graceHandler.removeCallbacks(graceTick)
        if (updateGraceUi(alarm)) graceHandler.postDelayed(graceTick, 500L)
        return true
    }

    /**
     * 静默窗口：只亮屏显示提示，禁输入、禁完成，等用户先起身走出去。
     * 返回是否仍在窗口内。
     */
    private fun updateGraceUi(alarm: Alarm): Boolean {
        val left = alarm.graceUntilAt - System.currentTimeMillis()
        val hint = findViewById<TextView>(R.id.graceHint)
        val doneBtn = findViewById<Button>(R.id.btnDone)
        if (left > 0) {
            val sec = ((left + 999) / 1000).toInt()
            hint.visibility = View.VISIBLE
            hint.text = "先起身走出去，${sec} 秒后才开始振动。\n现在不能输入。"
            input.isEnabled = false
            doneBtn.isEnabled = false
            return true
        }
        if (hint.visibility == View.VISIBLE) {
            hint.visibility = View.GONE
            Diagnostics.log(this, "grace_end")
        }
        input.isEnabled = true
        doneBtn.isEnabled = true
        return false
    }

    override fun onStop() {
        alarmObserver?.let { store.stopObservingAlarms(it) }
        alarmObserver = null
        promptHandler.removeCallbacks(rotatePrompt)
        graceHandler.removeCallbacks(graceTick)
        activeDialog?.dismiss()
        activeDialog = null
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

    private fun completeAlarm(showTestCompletion: Boolean = true) {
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
            alarm.graceUntilAt = 0L
            val now = System.currentTimeMillis()
            alarm.pendingDisableAt = 0
            alarm.nextAt = AlarmScheduler.nextTrigger(alarm.hour, alarm.minute, now)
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
        if (!alarm.isTest || showTestCompletion) {
            startActivity(DoneActivity.openIntent(this, rings, prompts[promptPage], alarm.isTest))
        }
        finish()
    }

    private fun normalize(s: String): String =
        s.replace(Regex("\\s+"), "").trim()

    /** 当前显示的闹钟自己的句子；取不到时退回全局默认 */
    private fun currentSentence(): String {
        val a = displayedAlarm ?: store.activeAlarm()
        return a?.sentence?.takeIf { it.isNotBlank() } ?: store.sentence
    }

    /** 当前闹钟启用的二维码摘要；没绑定或没启用返回 null */
    private fun qrActive(): String? {
        val a = displayedAlarm ?: store.activeAlarm()
        return if (a != null && a.qrEnabled) a.qrDigest else null
    }

    private fun Alarm.sameRing(other: Alarm?): Boolean =
        other != null && id == other.id && ringStartedAt == other.ringStartedAt

    companion object {
        fun openIntent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
