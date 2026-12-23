package com.superwaking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * 响铃期间的前台服务：
 * 1. 用 Vibrator 直接驱动马达（不依赖通知渠道/铃声音量，音量键无效）
 * 2. 短振动脉冲循环，每 3.2 秒重新发起 —— 避免系统在窗口不可见时取消长振动
 * 3. 熄屏瞬间重发振动 + 重发全屏通知（会把屏幕重新点亮）
 * 4. 常驻全屏 Intent 通知 + PARTIAL_WAKE_LOCK
 */
class AlarmService : Service() {

    private var vibrator: Vibrator? = null
    private var wake: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())

    /** 独立 Handler：不参与 bringToFront 的批量清理，保证升级计时不被重置 */
    private val escHandler = Handler(Looper.getMainLooper())
    private var effect: VibrationEffect? = null

    /** 静音截止时间以开机后的单调时钟计算，避免系统时间调整影响倒计时。 */
    private var quietUntil = 0L

    /** 响铃刚开始的“静默窗口”截止时间（单调时钟）：期内只亮屏、不振动、不能输入 */
    private var graceUntilElapsed = 0L
    private var soundScheduled = false
    private var notificationAlarmId: Int? = null

    private val burst = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val blockedUntil = maxOf(quietUntil, graceUntilElapsed)
            if (now < blockedUntil) {
                handler.postDelayed(this, (blockedUntil - now).coerceAtMost(5_000L))
                return
            }
            val v = vibrator ?: return
            val e = effect ?: return
            try {
                v.vibrate(e, alarmAttrs())
            } catch (ex: Exception) {
                Diagnostics.log(this@AlarmService, "vibrate_error ${ex.javaClass.simpleName}")
            }
            handler.postDelayed(this, BURST_GAP_MS)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SCREEN_OFF) return
            Diagnostics.log(this@AlarmService, "screen_off -> re-vibrate")
            // 熄屏说明人已经离开输入界面，静音一律作废；静默窗口也视为“又躺下了”，立即结束
            quietUntil = 0L
            graceUntilElapsed = 0L
            SoundAlert.unduck()
            val store = Store(this@AlarmService)
            store.activeAlarm()?.let { a ->
                if (a.graceUntilAt > 0L) {
                    a.graceUntilAt = 0L
                    store.updateAlarm(a)
                }
            }
            handler.removeCallbacks(burst)
            burst.run()
            repostNotification()
            launchUi()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Diagnostics.log(this, "service_create pid=${android.os.Process.myPid()}")
        createChannel()
        val active = Store(this).activeAlarm()
        notificationAlarmId = active?.id
        startForeground(NOTIF_ID, buildNotification())
        if (notificationAlarmId == null) return
        prepareVibration()
        graceUntilElapsed = graceDeadlineElapsed(active)
        burst.run()

        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "superwaking:ring")
            .apply {
                setReferenceCounted(false)
                acquire(30 * 60 * 1000L)
            }

        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Diagnostics.log(this, "service_cmd action=${intent?.action ?: "null"} startId=$startId")
        val store = Store(this)
        val alarm = store.activeAlarm()
        if (alarm == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RING || intent?.action == ACTION_RING_CHANGED) {
            graceUntilElapsed = graceDeadlineElapsed(alarm)
        }
        if (!alarm.isTest && store.soundEnabled && !soundScheduled) {
            soundScheduled = true
            val minutes = store.soundAfterMin.coerceIn(1, 60)
            val deadline = alarm.ringStartedAt + minutes * 60_000L
            escHandler.postDelayed({ escalateToSound() },
                (deadline - System.currentTimeMillis()).coerceAtLeast(0L))
            Diagnostics.log(this, "sound_scheduled_in_${minutes}min")
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_QUIET -> {
                val ms = intent.getLongExtra(EXTRA_QUIET_MS, 0L).coerceIn(1_000L, 30_000L)
                quietUntil = SystemClock.elapsedRealtime() + ms
                vibrator?.cancel()
                handler.removeCallbacks(burst)
                burst.run()
                SoundAlert.duck()
                return START_STICKY
            }
            ACTION_LOUD -> {
                quietUntil = 0L
                handler.removeCallbacks(burst)
                burst.run()
                SoundAlert.unduck()
                return START_STICKY
            }
            ACTION_RING -> {
                if (notificationAlarmId != alarm.id) {
                    quietUntil = 0L
                    updateNotification(alarm.id)
                }
                bringToFront()
            }
            ACTION_RING_CHANGED -> updateNotification(alarm.id)
            null -> if (intent == null) bringToFront()
        }
        return START_STICKY
    }

    private fun escalateToSound() {
        val store = Store(this)
        if (!store.soundEnabled || store.activeAlarm()?.isTest != false) return
        Diagnostics.log(this, "escalate_sound ramp=${store.soundRampMin}min")
        SoundAlert.play(this, store.soundRampMin * 60)
    }

    override fun onDestroy() {
        Diagnostics.log(this, "service_destroy")
        escHandler.removeCallbacksAndMessages(null)
        SoundAlert.stop()
        handler.removeCallbacksAndMessages(null)
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        vibrator?.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 把墙钟的静默截止时间换算成单调时钟；没有窗口或已过期返回 0 */
    private fun graceDeadlineElapsed(alarm: Alarm?): Long {
        val until = alarm?.graceUntilAt ?: 0L
        if (until <= 0L) return 0L
        val remain = until - System.currentTimeMillis()
        return if (remain > 0) SystemClock.elapsedRealtime() + remain else 0L
    }

    private fun alarmAttrs() = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .build()

    private fun prepareVibration() {
        val v = getSystemService(Vibrator::class.java) ?: return
        if (!v.hasVibrator()) {
            Diagnostics.log(this, "no_vibrator")
            return
        }
        vibrator = v
        val timings = longArrayOf(0, 600, 350, 600, 350, 1100)
        effect = if (v.hasAmplitudeControl()) {
            VibrationEffect.createWaveform(timings, intArrayOf(0, 255, 0, 255, 0, 255), -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
        Diagnostics.log(this, "vibrator_ready amp=${v.hasAmplitudeControl()}")
    }

    private fun bringToFront() {
        handler.removeCallbacksAndMessages(null)
        launchUi()
        handler.postDelayed({ launchUi() }, 3000L)
        // 注意：removeCallbacksAndMessages 会清掉 burst，这里补回来
        burst.run()
    }

    private fun repostNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.cancel(NOTIF_ID)
            nm.notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun updateNotification(alarmId: Int) {
        notificationAlarmId = alarmId
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } catch (e: SecurityException) {
            Diagnostics.log(this, "notification_update_failed ${e.javaClass.simpleName}")
        }
    }

    private fun launchUi() {
        try {
            startActivity(
                AlarmActivity.openIntent(this)
            )
        } catch (_: Exception) {
            Diagnostics.log(this, "launch_ui_failed")
        }
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH)
            ch.setSound(null, null)
            ch.enableVibration(false)
            ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            2002,
            AlarmActivity.openIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarm = Store(this).activeAlarm()
        val title = when {
            alarm == null -> "起床闹钟"
            alarm.isTest -> "测试响铃"
            else -> "%02d:%02d  起床时间到了".format(alarm.hour, alarm.minute)
        }
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText("点这里打开响铃页，输入句子停止响铃")
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val NOTIF_ID = 9001
        const val CHANNEL_ID = "alarm_ring"
        const val ACTION_RING = "com.superwaking.action.SERVICE_RING"
        const val ACTION_RING_CHANGED = "com.superwaking.action.RING_CHANGED"
        const val ACTION_STOP = "com.superwaking.action.STOP"
        const val ACTION_QUIET = "com.superwaking.action.QUIET"
        const val ACTION_LOUD = "com.superwaking.action.LOUD"
        const val EXTRA_QUIET_MS = "quiet_ms"

        /** 一次脉冲 3.0 秒，间隔 3.2 秒后重发 */
        private const val BURST_GAP_MS = 3200L
    }
}
