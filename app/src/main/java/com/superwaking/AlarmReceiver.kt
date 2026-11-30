package com.superwaking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** 闹钟触发：拉起前台服务，并立刻排下一次“链条”。 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmScheduler.ACTION_RING) return

        val id = intent.getIntExtra(AlarmScheduler.EXTRA_ALARM_ID, -1)
        if (id < 0) return

        val store = Store(context)
        val alarm = store.findAlarm(id) ?: return
        if (!alarm.enabled) return

        val now = System.currentTimeMillis()

        // 预约关闭到点：此时才真正关闭，之前一律照常响
        if (alarm.pendingDisableAt > 0 && now >= alarm.pendingDisableAt) {
            alarm.enabled = false
            alarm.pendingDisableAt = 0
            alarm.chainActive = false
            store.updateAlarm(alarm)
            AlarmScheduler.cancel(context, id)
            Diagnostics.log(context, "scheduled_disable_applied id=$id")
            return
        }

        store.ringCount += 1
        Diagnostics.log(context, "alarm_fire id=$id n=${store.ringCount}")

        alarm.chainActive = true
        alarm.nextAt = now + AlarmScheduler.CHAIN_GAP_MS
        store.updateAlarm(alarm)
        store.activeAlarmId = id
        AlarmScheduler.schedule(context, alarm)

        val app = context.applicationContext
        val svc = Intent(app, AlarmService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            app.startForegroundService(svc)
        } else {
            app.startService(svc)
        }
    }
}
