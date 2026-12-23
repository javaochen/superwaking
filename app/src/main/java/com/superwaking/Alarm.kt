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
    var ringCount: Int = 0
) {
    val isTest: Boolean get() = id == TEST_ID

    companion object {
        const val TEST_ID = 0
    }
}
