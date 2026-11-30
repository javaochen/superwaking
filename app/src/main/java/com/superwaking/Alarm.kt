package com.superwaking

/** 一个闹钟的完整状态。id 决定 PendingIntent 的 requestCode 与唯一的闹钟链。 */
data class Alarm(
    val id: Int,
    var hour: Int,
    var minute: Int,
    var enabled: Boolean = true,
    var pendingDisableAt: Long = 0L,
    var chainActive: Boolean = false,
    var nextAt: Long = 0L
)
