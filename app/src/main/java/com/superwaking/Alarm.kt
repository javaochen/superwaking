package com.superwaking

/** 一个闹钟的完整状态。id 决定 PendingIntent 的 requestCode 与唯一的闹钟链。 */
data class Alarm(
    val id: Int,
    var hour: Int,
    var minute: Int,
    var enabled: Boolean = true,
    var pendingDisableAt: Long = 0L,
    var chainActive: Boolean = false,
    var nextAt: Long = 0L,
    var ringStartedAt: Long = 0L,
    /** 本轮响铃开始后，到这个时刻之前只亮屏不振动。0 = 无静默窗口 */
    var graceUntilAt: Long = 0L,
    var ringCount: Int = 0,
    // ---------------- 每个闹钟独立的配置 ----------------
    /** 结束响铃时要输入的句子 */
    var sentence: String = "",
    /** 绑定在该闹钟上的二维码摘要（null = 未绑定） */
    var qrDigest: String? = null,
    /** 该闹钟是否要求扫码 */
    var qrEnabled: Boolean = false,
    /** 该闹钟触发后的静默窗口秒数（0 = 不静默） */
    var graceSeconds: Int = 45,
    /** 该闹钟是否允许响太久后出声 */
    var soundEnabled: Boolean = true,
    /** 响多少分钟后开始出声 */
    var soundAfterMin: Int = 5,
    /** 出声后音量从 0 爬升到满响的分钟数（0 = 直接满响） */
    var soundRampMin: Int = 3
) {
    val isTest: Boolean get() = id == TEST_ID

    companion object {
        const val TEST_ID = 0
    }
}
