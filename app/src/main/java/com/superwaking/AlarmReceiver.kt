package com.superwaking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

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
        if (alarm.nextAt > now) return
        val service = Intent(context, AlarmService::class.java)
        if (alarm.isTest && (alarm.ringCount >= 3 || store.activeAlarm()?.isTest == false)) {
            store.removeTestAlarm()
            if (store.activeAlarm() == null) context.stopService(service)
            return
        }

        // 旧版本遗留的预约关闭：到点后直接清掉标记，不再延迟生效。
        if (alarm.pendingDisableAt > 0) {
            alarm.pendingDisableAt = 0
            store.updateAlarm(alarm)
        }

        if (!alarm.isTest && store.findAlarm(Alarm.TEST_ID) != null) {
            AlarmScheduler.cancel(context, Alarm.TEST_ID)
            store.removeTestAlarm()
        }
        if (!alarm.chainActive) {
            alarm.ringStartedAt = now
            val grace = store.graceSeconds.coerceIn(0, 120)
            alarm.graceUntilAt = if (grace > 0) now + grace * 1000L else 0L
        }
        alarm.ringCount += 1
        alarm.chainActive = true
        alarm.nextAt = now + AlarmScheduler.CHAIN_GAP_MS
        store.updateAlarm(alarm)
        AlarmScheduler.schedule(context, alarm)
        Diagnostics.log(context, "alarm_fire id=$id n=${alarm.ringCount}")

        val svc = service.setAction(AlarmService.ACTION_RING)
        try {
            context.startForegroundService(svc)
        } catch (e: IllegalStateException) {
            Diagnostics.log(context, "service_start_failed id=$id ${e.javaClass.simpleName}")
        } catch (e: SecurityException) {
            Diagnostics.log(context, "service_start_failed id=$id ${e.javaClass.simpleName}")
        }
    }
}
