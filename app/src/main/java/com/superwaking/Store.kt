package com.superwaking

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 极简状态存储：不引 DataStore/Room，避免依赖与初始化成本。 */
class Store(context: Context) {
    private val appContext: Context = context.applicationContext
    private val sp = appContext.getSharedPreferences("superwaking", Context.MODE_PRIVATE)

    // ---------------- 全局设置 ----------------

    var sentence: String
        get() = sp.getString("sentence", null)
            ?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.default_sentence)
        set(v) = sp.edit().putString("sentence", v).apply()

    /** 关闭/推迟等“放宽约束”动作要求逐字输入的长口令。 */
    var closeParagraph: String
        get() = sp.getString("closeParagraph", null)
            ?.takeIf { it.isNotBlank() } ?: appContext.getString(R.string.default_close_paragraph)
        set(v) = sp.edit().putString("closeParagraph", v).apply()

    /** 睡前写的“明天起床后第一件事” */
    var contract: String
        get() = sp.getString("contract", "") ?: ""
        set(v) = sp.edit().putString("contract", v).apply()

    var contractAt: Long
        get() = sp.getLong("contractAt", 0L)
        set(v) = sp.edit().putLong("contractAt", v).apply()

    var wakeQrDigest: String?
        get() = sp.getString("wakeQrDigest", null)
        set(value) {
            sp.edit().putString("wakeQrDigest", value).apply()
        }

    var wakeQrEnabled: Boolean
        get() = wakeQrDigest != null && sp.getBoolean("wakeQrEnabled", false)
        set(value) = sp.edit().putBoolean("wakeQrEnabled", value && wakeQrDigest != null).apply()

    /** 连续在第一轮响铃完成的次数。 */
    var streak: Int
        get() = sp.getInt("streak", 0)
        set(v) = sp.edit().putInt("streak", v).apply()

    var contractReminder: Boolean
        get() = sp.getBoolean("contractReminder", true)
        set(v) = sp.edit().putBoolean("contractReminder", v).apply()

    /** 闹钟刚触发时的静默窗口（秒）：只亮屏、不振动、不能输入，鼓励先起身走出去。0 = 关闭 */
    var graceSeconds: Int
        get() = sp.getInt("graceSeconds", 45)
        set(v) = sp.edit().putInt("graceSeconds", v.coerceIn(0, 120)).apply()

    /** 是否允许“响太久就出声”升级 */
    var soundEnabled: Boolean
        get() = sp.getBoolean("soundEnabled", true)
        set(v) = sp.edit().putBoolean("soundEnabled", v).apply()

    /** 响铃多少分钟后开始出声 */
    var soundAfterMin: Int
        get() = sp.getInt("soundAfterMin", 5)
        set(v) = sp.edit().putInt("soundAfterMin", v).apply()

    /** 出声后音量从 0 爬到满响所需分钟数；0 = 不爬升，直接满响 */
    var soundRampMin: Int
        get() = sp.getInt("soundRampMin", 3)
        set(v) = sp.edit().putInt("soundRampMin", v.coerceIn(0, 15)).apply()

    /** 上次检查更新的时间戳，用于 24 小时节流 */
    var lastCheck: Long
        get() = sp.getLong("lastCheck", 0L)
        set(v) = sp.edit().putLong("lastCheck", v).apply()

    // ---------------- 闹钟列表 ----------------

    fun alarms(): MutableList<Alarm> {
        val raw = sp.getString("alarms", null)
        if (raw.isNullOrBlank()) return migrateLegacy()

        // 旧记录没有每闹钟配置时继承当前全局值，保证升级不改变行为
        val defSentence = sentence
        val defGrace = graceSeconds
        val defSound = soundEnabled
        val defAfter = soundAfterMin
        val defRamp = soundRampMin
        val legacyQr = wakeQrDigest
        val legacyQrOn = wakeQrEnabled

        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<Alarm>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val perAlarm = o.has("sentence")
                val qr: String? = if (perAlarm) {
                    if (o.isNull("qr")) null else o.optString("qr", "").takeIf { it.isNotBlank() }
                } else {
                    legacyQr
                }
                list.add(
                    Alarm(
                        id = o.getInt("id"),
                        hour = o.getInt("h"),
                        minute = o.getInt("m"),
                        enabled = o.optBoolean("on", true),
                        pendingDisableAt = o.optLong("offAt", 0L),
                        chainActive = o.optBoolean("chain", false),
                        nextAt = o.optLong("next", 0L),
                        ringStartedAt = o.optLong("ringStartedAt", 0L),
                        graceUntilAt = o.optLong("graceUntil", 0L),
                        ringCount = o.optInt("ringCount", 0),
                        sentence = (if (perAlarm) o.optString("sentence", "") else defSentence)
                            .ifBlank { defSentence },
                        qrDigest = qr,
                        qrEnabled = if (perAlarm) o.optBoolean("qrOn", false) && qr != null
                        else legacyQrOn && qr != null,
                        graceSeconds = (if (perAlarm) o.optInt("grace", defGrace) else defGrace)
                            .coerceIn(0, 120),
                        soundEnabled = if (perAlarm) o.optBoolean("snd", defSound) else defSound,
                        soundAfterMin = (if (perAlarm) o.optInt("sndAfter", defAfter) else defAfter)
                            .coerceIn(1, 60),
                        soundRampMin = (if (perAlarm) o.optInt("sndRamp", defRamp) else defRamp)
                            .coerceIn(0, 15)
                    ).apply { restoreLegacyRing() }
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
                    .put("ringStartedAt", a.ringStartedAt)
                    .put("graceUntil", a.graceUntilAt)
                    .put("ringCount", a.ringCount)
                    .put("sentence", a.sentence)
                    .put("qr", a.qrDigest ?: JSONObject.NULL)
                    .put("qrOn", a.qrEnabled)
                    .put("grace", a.graceSeconds)
                    .put("snd", a.soundEnabled)
                    .put("sndAfter", a.soundAfterMin)
                    .put("sndRamp", a.soundRampMin)
            )
        }
        sp.edit().putString("alarms", arr.toString()).apply()
    }

    /** 以当前全局设置为模板，创建新闹钟（或测试闹钟）的默认配置 */
    fun newAlarm(id: Int, hour: Int, minute: Int): Alarm = Alarm(
        id = id,
        hour = hour,
        minute = minute,
        enabled = true,
        sentence = sentence,
        qrDigest = null,
        qrEnabled = false,
        graceSeconds = graceSeconds,
        soundEnabled = soundEnabled,
        soundAfterMin = soundAfterMin,
        soundRampMin = soundRampMin
    )

    fun findAlarm(id: Int): Alarm? = alarms().firstOrNull { it.id == id }

    fun activeAlarm(): Alarm? = alarms().filter { it.enabled && it.chainActive }
        .minWithOrNull(compareBy<Alarm>({ it.isTest }, { it.ringStartedAt }, { it.id }))

    fun observeAlarms(onChange: () -> Unit): SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "alarms") onChange()
        }.also { sp.registerOnSharedPreferenceChangeListener(it) }

    fun stopObservingAlarms(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun updateAlarm(alarm: Alarm) {
        val list = alarms()
        val idx = list.indexOfFirst { it.id == alarm.id }
        if (idx >= 0) list[idx] = alarm else list.add(alarm)
        saveAlarms(list)
    }

    fun newAlarmId(): Int = (alarms().maxOfOrNull { it.id } ?: 0) + 1

    fun removeTestAlarm() {
        saveAlarms(alarms().filterNot { it.isTest })
    }

    private fun Alarm.restoreLegacyRing() {
        if (!chainActive || ringCount > 0) return
        ringCount = if (sp.getInt("activeAlarmId", 1) == id) {
            sp.getInt("ringCount", 1).coerceAtLeast(1)
        } else 1
        ringStartedAt = (nextAt - ringCount * AlarmScheduler.CHAIN_GAP_MS).coerceAtLeast(1L)
    }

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
                ).apply { restoreLegacyRing() }
            )
        }
        saveAlarms(list)
        return list
    }
}
