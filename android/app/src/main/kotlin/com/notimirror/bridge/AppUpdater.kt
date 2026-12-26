package com.notimirror.bridge

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.notimirror.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

sealed class UpdateState {
    data object Idle : UpdateState()
    data object Checking : UpdateState()
    data class UpToDate(val currentVersion: String) : UpdateState()
    data class Available(
        val latestVersion: String,
        val downloadUrl: String,
        val releaseNotes: String
    ) : UpdateState()
    data class Downloading(val latestVersion: String, val progressPercent: Int) : UpdateState()
    data class Error(val message: String) : UpdateState()
}

/**
 * Checks GitHub Releases for newer signed APKs and launches Android's native
 * package installer for seamless 1-tap overwrite updates.
 */
class AppUpdater(private val context: Context) {

    companion object {
        private const val RELEASES_API_URL =
            "https://api.github.com/repos/dogeheng/dual-phone-bridge/releases/latest"

        fun parseSemver(raw: String): List<Int> {
            val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
            return cleaned.split(".").mapNotNull { it.toIntOrNull() }
        }

        fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
            val remote = parseSemver(remoteTag)
            val current = parseSemver(currentVersion)
            val maxLen = maxOf(remote.size, current.size)
            for (i in 0 until maxLen) {
                val r = remote.getOrElse(i) { 0 }
                val c = current.getOrElse(i) { 0 }
                if (r != c) return r > c
            }
            return false
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    suspend fun checkForUpdate() = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        try {
            val request = Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "DualPhoneBridge/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _state.value = UpdateState.Error("检查更新失败 (HTTP ${resp.code})")
                    return@withContext
                }
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val tag = json.optString("tag_name").trim()
                val notes = json.optString("body").trim()
                val assets = json.optJSONArray("assets")

                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = asset.optString("browser_download_url")
                            break
                        }
                    }
                }

                if (tag.isBlank() || apkUrl.isBlank()) {
                    _state.value = UpdateState.Error("未找到可用的 APK 更新包")
                    return@withContext
                }

                if (isNewerVersion(tag, BuildConfig.VERSION_NAME)) {
                    _state.value = UpdateState.Available(tag, apkUrl, notes)
                } else {
                    _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME)
                }
            }
        } catch (e: Exception) {
            _state.value = UpdateState.Error("网络异常: ${e.message ?: "unknown"}")
        }
    }

    suspend fun downloadAndInstall(latestVersion: String, downloadUrl: String) = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Downloading(latestVersion, 0)
        try {
            val request = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "DualPhoneBridge/${BuildConfig.VERSION_NAME}")
                .build()

            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(updatesDir, "dual-phone-bridge-$latestVersion.apk")

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    _state.value = UpdateState.Error("下载失败 (HTTP ${resp.code})")
                    return@withContext
                }
                val responseBody = resp.body ?: run {
                    _state.value = UpdateState.Error("下载内容为空")
                    return@withContext
                }
                val totalBytes = responseBody.contentLength()
                var downloaded = 0L

                responseBody.byteStream().use { input ->
                    apkFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        var lastPct = -1
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    _state.value = UpdateState.Downloading(latestVersion, pct)
                                }
                            }
                        }
                    }
                }
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(installIntent)
            _state.value = UpdateState.Available(latestVersion, downloadUrl, "安装包已下载完成，请在系统弹窗确认覆盖升级。")
        } catch (e: Exception) {
            _state.value = UpdateState.Error("安装更新失败: ${e.message ?: "unknown"}")
        }
    }
}
