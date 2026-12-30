package com.superwaking

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

private const val CFG_TWELVE_HOURS = 12 * 60 * 60 * 1000L
private const val CFG_REQ_CAMERA = 88

/** 单个闹钟的独立配置：时间、结束句子、静默窗口、声音升级、绑定二维码。 */
class AlarmConfigActivity : Activity() {

    companion object {
        const val EXTRA_ID = "alarm_id"
    }

    private lateinit var store: Store
    private var alarmId = -1
    private var hour = 7
    private var minute = 0
    private var qrDigest: String? = null
    private var qrEnabled = false

    private lateinit var timeBtn: Button
    private lateinit var sentenceField: EditText
    private lateinit var graceField: EditText
    private lateinit var soundBox: CheckBox
    private lateinit var afterField: EditText
    private lateinit var rampField: EditText
    private lateinit var qrStatus: TextView
    private lateinit var qrBox: CheckBox
    private lateinit var bindBtn: Button
    private var scannerDialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_alarm_config)

        store = Store(this)
        alarmId = intent.getIntExtra(EXTRA_ID, -1)
        val alarm = store.findAlarm(alarmId)
        if (alarm == null || alarm.isTest) {
            finish()
            return
        }
        if (alarm.chainActive) {
            toast("正在响铃，先完成这次响铃再改配置")
            finish()
            return
        }

        hour = alarm.hour
        minute = alarm.minute
        qrDigest = alarm.qrDigest
        qrEnabled = alarm.qrEnabled && qrDigest != null

        timeBtn = findViewById(R.id.cfgTime)
        sentenceField = findViewById(R.id.cfgSentence)
        graceField = findViewById(R.id.cfgGrace)
        soundBox = findViewById(R.id.cfgSoundEnabled)
        afterField = findViewById(R.id.cfgSoundAfter)
        rampField = findViewById(R.id.cfgSoundRamp)
        qrStatus = findViewById(R.id.cfgQrStatus)
        qrBox = findViewById(R.id.cfgQrEnabled)
        bindBtn = findViewById(R.id.cfgBindQr)

        sentenceField.setText(alarm.sentence)
        graceField.setText(alarm.graceSeconds.toString())
        soundBox.isChecked = alarm.soundEnabled
        afterField.setText(alarm.soundAfterMin.toString())
        rampField.setText(alarm.soundRampMin.toString())

        renderTime()
        renderQr()

        timeBtn.setOnClickListener {
            TimePickerDialog(this, { _, h, m ->
                hour = h
                minute = m
                renderTime()
            }, hour, minute, true).show()
        }
        qrBox.setOnCheckedChangeListener { _, checked ->
            if (checked && qrDigest == null) {
                qrBox.isChecked = false
                toast("先绑定二维码")
            } else {
                qrEnabled = checked
                renderQr()
            }
        }
        bindBtn.setOnClickListener { startBind() }
        findViewById<Button>(R.id.cfgSave).setOnClickListener { save() }
    }

    override fun onStop() {
        scannerDialog?.dismiss()
        scannerDialog = null
        super.onStop()
    }

    private fun renderTime() {
        timeBtn.text = "响铃时间 ${"%02d:%02d".format(hour, minute)}"
    }

    private fun renderQr() {
        qrBox.isEnabled = qrDigest != null
        qrBox.isChecked = qrEnabled && qrDigest != null
        qrStatus.text = when {
            qrDigest == null -> "未绑定。绑定后可要求这个闹钟响铃时扫码；其他闹钟不受影响。"
            qrEnabled -> "已绑定并启用：这个闹钟响铃时需要扫这张码。"
            else -> "已绑定，但未启用。"
        }
        bindBtn.text = if (qrDigest != null) "更换二维码" else "绑定二维码"
    }

    private fun startBind() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            openScanner()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CFG_REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CFG_REQ_CAMERA) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) openScanner()
            else toast("允许使用相机后才能绑定二维码")
        }
    }

    private fun openScanner() {
        scannerDialog?.dismiss()
        scannerDialog = QrScanner(
            this,
            "绑定这个闹钟的二维码",
            accept = { text ->
                qrDigest = WakeQr.digest(text)
                qrEnabled = true
                renderQr()
                toast("二维码已绑定到本闹钟")
                true
            },
            onUnavailable = { toast("相机暂时不可用，请稍后重试") }
        ).show()
    }

    private fun save() {
        val alarm = store.findAlarm(alarmId) ?: return
        if (alarm.chainActive) {
            toast("正在响铃，先完成这次响铃")
            return
        }
        val newSentence = sentenceField.text.toString().trim()
        if (newSentence.length < 4) {
            toast("句子太短，至少 4 个字")
            return
        }
        val newGrace = graceField.text.toString().toIntOrNull()?.coerceIn(0, 120) ?: 45
        val newSound = soundBox.isChecked
        val newAfter = afterField.text.toString().toIntOrNull()?.coerceIn(1, 60) ?: 5
        val newRamp = rampField.text.toString().toIntOrNull()?.coerceIn(0, 15) ?: 3
        val finalQrOn = qrEnabled && qrDigest != null

        val now = System.currentTimeMillis()
        val newNext = AlarmScheduler.nextTrigger(hour, minute, now)
        val nearRing = alarm.enabled && alarm.nextAt - now in 1L..CFG_TWELVE_HOURS

        // 放宽约束的修改：临近响铃时要用长口令确认；加强约束直接生效
        val pushedLater = alarm.enabled && alarm.nextAt > 0 && newNext > alarm.nextAt
        val sentenceChanged = newSentence != alarm.sentence
        val qrTurnedOff = alarm.qrEnabled && alarm.qrDigest != null && !finalQrOn
        val graceUp = newGrace > alarm.graceSeconds
        val soundDown = alarm.soundEnabled &&
            (!newSound || newAfter > alarm.soundAfterMin || newRamp > alarm.soundRampMin)
        val weakened = pushedLater || sentenceChanged || qrTurnedOff || graceUp || soundDown

        val apply = {
            alarm.hour = hour
            alarm.minute = minute
            alarm.nextAt = newNext
            alarm.sentence = newSentence
            alarm.graceSeconds = newGrace
            alarm.soundEnabled = newSound
            alarm.soundAfterMin = newAfter
            alarm.soundRampMin = newRamp
            alarm.qrDigest = qrDigest
            alarm.qrEnabled = finalQrOn
            store.updateAlarm(alarm)
            AlarmScheduler.cancel(this, alarm.id)
            if (alarm.enabled) AlarmScheduler.schedule(this, alarm)
            Diagnostics.log(
                this,
                "alarm_config id=${alarm.id} ${hour}:${minute} grace=$newGrace " +
                    "sound=$newSound/$newAfter/$newRamp qr=$finalQrOn weakened=$weakened"
            )
            toast("已保存")
            finish()
        }

        if (weakened && nearRing) {
            Passphrase.require(
                this,
                "修改闹钟配置",
                "12 小时内就要响铃，这次修改会放宽约束。输入长口令确认："
            ) { apply() }
        } else {
            apply()
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
