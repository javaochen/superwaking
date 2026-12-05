package com.superwaking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机 / 改时间 / 改时区后重排所有闹钟，否则重启一次就失效。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val store = Store(context)
        val now = System.currentTimeMillis()
        val timeChanged = intent.action == Intent.ACTION_TIME_CHANGED ||
            intent.action == Intent.ACTION_TIMEZONE_CHANGED
        val alarms = store.alarms().filter { timeChanged || !it.isTest }

        alarms.forEach { alarm ->
            if (!alarm.enabled) return@forEach
            val triggerAt = when {
                (alarm.isTest || alarm.chainActive) && alarm.nextAt > now -> alarm.nextAt
                alarm.isTest -> now + 1000L
                alarm.chainActive -> now + 1000L
                else -> AlarmScheduler.nextTrigger(alarm.hour, alarm.minute, now)
            }
            alarm.nextAt = triggerAt
            AlarmScheduler.schedule(context, alarm)
        }
        store.saveAlarms(alarms)

        if (store.contractReminder) AlarmScheduler.scheduleContract(context)
    }
}
