package com.superwaking

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 极简状态存储：不引 DataStore/Room，避免依赖与初始化成本。 */
class Store(context: Context) {
    private val appContext: Context = context.applicationContext
    private val sp = appContext.getSharedPreferences("superwaking", Context.MODE_PRIVATE)

    // ---------------- 全局设置 ----------------

    var sentence: String
        get() = sp.getString("sentence", "") ?: ""
        set(v) = sp.edit().putString("sentence", v).apply()

    /** 睡前写的“明天起床后第一件事” */
    var contract: String
        get() = sp.getString("contract", "") ?: ""
        set(v) = sp.edit().putString("contract", v).apply()

    var contractAt: Long
        get() = sp.getLong("contractAt", 0L)
        set(v) = sp.edit().putLong("contractAt", v).apply()

    /** 连续“第一次响铃就完成”的天数 */
    var streak: Int
        get() = sp.getInt("streak", 0)
        set(v) = sp.edit().putInt("streak", v).apply()

    var contractReminder: Boolean
        get() = sp.getBoolean("contractReminder", true)
        set(v) = sp.edit().putBoolean("contractReminder", v).apply()

    /** 是否允许“响太久就出声”升级 */
    var soundEnabled: Boolean
        get() = sp.getBoolean("soundEnabled", true)
        set(v) = sp.edit().putBoolean("soundEnabled", v).apply()

    /** 响铃多少分钟后开始出声 */
    var soundAfterMin: Int
        get() = sp.getInt("soundAfterMin", 5)
        set(v) = sp.edit().putInt("soundAfterMin", v).apply()

    /** 本次响铃已经是第几次（跨闹钟共享，用于界面与连续天数） */
    var ringCount: Int
        get() = sp.getInt("ringCount", 0)
        set(v) = sp.edit().putInt("ringCount", v).apply()

    /** 当前正在响的闹钟 id；响铃界面据此知道该重排哪一个 */
    var activeAlarmId: Int
        get() = sp.getInt("activeAlarmId", -1)
        set(v) = sp.edit().putInt("activeAlarmId", v).apply()

    /** 上次检查更新的时间戳，用于 24 小时节流 */
    var lastCheck: Long
        get() = sp.getLong("lastCheck", 0L)
        set(v) = sp.edit().putLong("lastCheck", v).apply()

    // ---------------- 闹钟列表 ----------------

    fun alarms(): MutableList<Alarm> {
        val raw = sp.getString("alarms", null)
        if (raw.isNullOrBlank()) return migrateLegacy()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Alarm>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                list.add(
                    Alarm(
                        id = o.getInt("id"),
                        hour = o.getInt("h"),
                        minute = o.getInt("m"),
                        enabled = o.optBoolean("on", true),
                        pendingDisableAt = o.optLong("offAt", 0L),
                        chainActive = o.optBoolean("chain", false),
                        nextAt = o.optLong("next", 0L)
                    )
                )
            }
            list
        } catch (e: Exception) {
            Diagnostics.log(appContext, "alarms_parse_failed")
            mutableListOf()
        }
    }

    fun saveAlarms(list: List<Alarm>) {
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(
                JSONObject()
                    .put("id", a.id)
                    .put("h", a.hour)
                    .put("m", a.minute)
                    .put("on", a.enabled)
                    .put("offAt", a.pendingDisableAt)
                    .put("chain", a.chainActive)
                    .put("next", a.nextAt)
            )
        }
        sp.edit().putString("alarms", arr.toString()).apply()
    }

    fun findAlarm(id: Int): Alarm? = alarms().firstOrNull { it.id == id }

    fun updateAlarm(alarm: Alarm) {
        val list = alarms()
        val idx = list.indexOfFirst { it.id == alarm.id }
        if (idx >= 0) list[idx] = alarm else list.add(alarm)
        saveAlarms(list)
    }

    fun newAlarmId(): Int = (alarms().maxOfOrNull { it.id } ?: 0) + 1

    /**
     * 旧版本只有一个闹钟，存在 enabled/hour/minute 等字段里。
     * 首次升级时转成列表，之后不再使用这些字段。
     */
    private fun migrateLegacy(): MutableList<Alarm> {
        val list = mutableListOf<Alarm>()
        val legacyEnabled = sp.getBoolean("enabled", false)
        if (legacyEnabled) {
            list.add(
                Alarm(
                    id = 1,
                    hour = sp.getInt("hour", 7),
                    minute = sp.getInt("minute", 0),
                    enabled = true,
                    pendingDisableAt = sp.getLong("pendingDisableAt", 0L),
                    chainActive = sp.getBoolean("chain", false),
                    nextAt = sp.getLong("nextAt", 0L)
                )
            )
        }
        saveAlarms(list)
        return list
    }
}
