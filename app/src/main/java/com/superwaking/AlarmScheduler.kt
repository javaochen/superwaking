package com.superwaking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object AlarmScheduler {

    const val ACTION_RING = "com.superwaking.action.RING"
    const val EXTRA_ALARM_ID = "alarm_id"

    /** 未完成任务时，每隔这么久再响一次 */
    const val CHAIN_GAP_MS = 2 * 60 * 1000L

    private const val REQ_BASE = 1000

    fun nextTrigger(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    private fun pendingIntent(context: Context, alarmId: Int): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java)
            .setAction(ACTION_RING)
            .putExtra(EXTRA_ALARM_ID, alarmId)
        return PendingIntent.getBroadcast(
            context,
            REQ_BASE + alarmId,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    fun schedule(context: Context, alarm: Alarm) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(context, alarm.id)
        try {
            // setAlarmClock：系统状态栏显示闹钟图标，优先级最高，且给应用临时后台豁免
            am.setAlarmClock(AlarmManager.AlarmClockInfo(alarm.nextAt, pi), pi)
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, alarm.nextAt, pi)
        }
    }

    fun cancel(context: Context, alarmId: Int) {
        context.getSystemService(AlarmManager::class.java)
            .cancel(pendingIntent(context, alarmId))
    }

    // ---- 每晚 22:30 的“睡前契约”提醒，与闹钟相互独立 ----

    const val ACTION_CONTRACT = "com.superwaking.action.CONTRACT"
    private const val REQ_CONTRACT = 2001
    private const val CONTRACT_HOUR = 22
    private const val CONTRACT_MINUTE = 30

    fun nextContract(now: Long = System.currentTimeMillis()): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, CONTRACT_HOUR)
            set(Calendar.MINUTE, CONTRACT_MINUTE)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    private fun contractIntent(context: Context): PendingIntent {
        val i = Intent(context, ContractReceiver::class.java).setAction(ACTION_CONTRACT)
        return PendingIntent.getBroadcast(
            context, REQ_CONTRACT, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleContract(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val at = nextContract()
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, contractIntent(context))
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, contractIntent(context))
        }
    }

    fun cancelContract(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(contractIntent(context))
    }
}
