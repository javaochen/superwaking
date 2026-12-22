package com.superwaking

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 从 GitHub Releases 检查并下载新版本。
 * 只做“下载 + 拉起安装器”，系统仍会要求用户确认安装。
 */
object Updater {

    private const val API =
        "https://api.github.com/repos/javaochen/superwaking/releases/latest"
    private const val REPO_URL = "https://github.com/javaochen/superwaking"
    private const val UA = "SuperWaking"

    private data class Latest(val version: String, val apkUrl: String)

    fun check(activity: Activity, silent: Boolean, onDone: (() -> Unit)? = null) {
        Thread {
            var handled = false
            try {
                val latest = fetchLatest()
                val tag = latest.version
                if (!isNewer(tag, BuildConfig.VERSION_NAME)) {
                    if (!silent) say(activity, "已是最新：${BuildConfig.VERSION_NAME}")
                    return@Thread
                }
                handled = true
                val apkUrl = latest.apkUrl
                activity.runOnUiThread {
                    AlertDialog.Builder(activity)
                        .setTitle("发现新版本 $tag")
                        .setMessage("当前 ${BuildConfig.VERSION_NAME}，是否下载并安装？")
                        .setPositiveButton("下载") { _, _ -> download(activity, apkUrl) }
                        .setNegativeButton("以后", null)
                        .show()
                }
            } catch (e: Exception) {
                if (!silent) say(activity, "检查失败：${e.javaClass.simpleName}")
            } finally {
                if (!handled) activity.runOnUiThread { onDone?.invoke() }
            }
        }.start()
    }

    /**
     * 先走 API；403（共享出口 IP 的匿名配额耗尽）或失败时退回网页重定向。
     * 网页通道不吃 API 配额：releases/latest 会 302 到 releases/tag/<tag>，
     * 资产按发布约定的命名 superwaking-<tag去掉v>.apk 拼接。
     */
    private fun fetchLatest(): Latest {
        val byApi = try {
            fetchByApi()
        } catch (_: Exception) {
            null
        }
        return byApi ?: fetchByRedirect()
    }

    private fun fetchByApi(): Latest? {
        val conn = URL(API).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", UA)
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.getString("tag_name").removePrefix("v").trim()
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk")) {
                    return Latest(tag, a.getString("browser_download_url"))
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchByRedirect(): Latest {
        // 带时间戳参数：GitHub 边缘节点会缓存 /releases/latest 的 302，导致发版后仍返回旧 tag
        val url = URL("$REPO_URL/releases/latest?t=${System.currentTimeMillis()}")
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10000
            conn.readTimeout = 10000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", UA)
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            val tagUrl = if (code in 300..399 && !location.isNullOrBlank()) location else conn.url.toString()
            val tag = tagUrl.substringAfter("/releases/tag/", "").substringBefore("?").trim()
            if (tag.isEmpty()) throw IllegalStateException("no tag in redirect")
            val version = tag.removePrefix("v")
            return Latest(version, "$REPO_URL/releases/download/$tag/superwaking-$version.apk")
        } finally {
            conn.disconnect()
        }
    }

    private fun download(activity: Activity, url: String) {
        say(activity, "开始下载…")
        Thread {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 60000
                conn.instanceFollowRedirects = true
                val file = File(activity.cacheDir, "update.apk")
                conn.inputStream.use { input ->
                    file.outputStream().use { out -> input.copyTo(out) }
                }
                if (file.length() < 50_000) throw IllegalStateException("文件不完整")
                activity.runOnUiThread { install(activity, file) }
            } catch (e: Exception) {
                say(activity, "下载失败：${e.message}")
            }
        }.start()
    }

    private fun install(activity: Activity, file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            say(activity, "请先允许本应用「安装未知应用」")
            try {
                activity.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                )
            } catch (_: Exception) {
            }
            return
        }
        val uri = Uri.parse("content://${activity.packageName}.apk/update.apk")
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            activity.startActivity(i)
        } catch (e: Exception) {
            say(activity, "无法拉起安装器：${e.message}")
        }
    }

    fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun say(activity: Activity, msg: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
        }
    }
}
