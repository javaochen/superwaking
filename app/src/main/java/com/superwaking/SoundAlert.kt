package com.superwaking

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * 用 USAGE_ALARM 播放系统闹铃，独立于铃声/通知/媒体流。
 * 音量从 0 按平方曲线爬升到最大，避免突然在公共场合炸响。
 * 打字/扫码期间 duck 到 0，停止操作后回到当前爬升位置。
 */
object SoundAlert {

    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var rampStart = 0L
    private var rampMs = 0L
    private var ducked = false
    private var raisedFrom = -1
    private var appContext: Context? = null

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val progress = progress()
            applyVolume(p, progress)
            if (progress < 1f) handler.postDelayed(this, TICK_MS)
        }
    }

    private fun progress(): Float {
        if (rampMs <= 0L) return 1f
        return ((SystemClock.elapsedRealtime() - rampStart).toFloat() / rampMs).coerceIn(0f, 1f)
    }

    private fun applyVolume(p: MediaPlayer, progress: Float) {
        // 平方曲线：前段更轻，越往后越急
        val level = if (ducked) 0f else progress * progress
        try {
            p.setVolume(level, level)
        } catch (_: Exception) {
        }
    }

    /** 把系统闹钟流调到最大（否则 USAGE_ALARM 播放也听不见）；返回原音量，-1 表示没改 */
    private fun raiseAlarmVolume(context: Context): Int {
        try {
            val am = context.getSystemService(AudioManager::class.java)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val before = am.getStreamVolume(AudioManager.STREAM_ALARM)
            if (before < max) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
                Diagnostics.log(context, "alarm_volume_raised $before->$max")
                return before
            }
        } catch (e: Exception) {
            // DND/固定音量策略下可能被拒，仍然尝试播放
            Diagnostics.log(context, "alarm_volume_denied ${e.javaClass.simpleName}")
        }
        return -1
    }

    private fun restoreAlarmVolume() {
        val before = raisedFrom
        raisedFrom = -1
        if (before < 0) return
        val ctx = appContext ?: return
        try {
            val am = ctx.getSystemService(AudioManager::class.java)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            // 只在仍是我们调到最大的情况下恢复，避免覆盖用户手动调整
            if (am.getStreamVolume(AudioManager.STREAM_ALARM) == max) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, before, 0)
                Diagnostics.log(ctx, "alarm_volume_restored $before")
            }
        } catch (_: Exception) {
        }
    }

    /** rampSeconds = 0：立即满音量；> 0：从 0 在 rampSeconds 秒内爬到满音量 */
    fun play(context: Context, rampSeconds: Int = 0) {
        stop()
        appContext = context.applicationContext
        raisedFrom = raiseAlarmVolume(context)

        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        if (uri == null) {
            Diagnostics.log(context, "sound_no_uri")
            restoreAlarmVolume()
            return
        }

        try {
            val p = MediaPlayer()
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            p.setDataSource(context, uri)
            p.isLooping = true
            p.setOnErrorListener { _, what, extra ->
                Diagnostics.log(context, "sound_error $what/$extra")
                true
            }
            p.prepare()
            p.setVolume(0f, 0f)
            p.start()
            player = p

            rampStart = SystemClock.elapsedRealtime()
            rampMs = rampSeconds.coerceAtLeast(0) * 1000L
            ducked = false
            handler.removeCallbacks(tick)
            if (rampMs > 0L) handler.postDelayed(tick, TICK_MS) else applyVolume(p, 1f)
            Diagnostics.log(context, "sound_start ramp=${rampSeconds}s ${uri.lastPathSegment}")
        } catch (e: Exception) {
            Diagnostics.log(context, "sound_failed ${e.javaClass.simpleName}")
            restoreAlarmVolume()
        }
    }

    /** 用户开始打字/扫码：声音压到 0（不释放播放器，回来能接着爬） */
    fun duck() {
        ducked = true
        player?.let { applyVolume(it, 1f) }
    }

    fun unduck() {
        if (!ducked) return
        ducked = false
        val p = player ?: return
        applyVolume(p, progress())
    }

    fun stop() {
        handler.removeCallbacks(tick)
        try {
            player?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        } catch (_: Exception) {
        }
        player = null
        ducked = false
        restoreAlarmVolume()
    }

    fun isPlaying(): Boolean = try {
        player?.isPlaying == true
    } catch (_: Exception) {
        false
    }

    fun alarmVolume(context: Context): Pair<Int, Int> {
        val am = context.getSystemService(AudioManager::class.java)
        return am.getStreamVolume(AudioManager.STREAM_ALARM) to
            am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
    }

    private const val TICK_MS = 250L
}
