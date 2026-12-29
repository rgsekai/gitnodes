package moe.rgsekai.gitnodes.updates

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.webview.UrlRouter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

sealed class UpdateCheckResult {
    data object Unconfigured : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class UpdateAvailable(val latestTag: String, val releaseUri: Uri) : UpdateCheckResult()
    data object Error : UpdateCheckResult()
}

object UpdateChecker {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val CHECK_INTERVAL_MS = TimeUnit.DAYS.toMillis(1)

    fun checkIfDue(
        context: Context,
        configStore: ConfigStore,
        onUpdateAvailable: (UpdateCheckResult.UpdateAvailable) -> Unit
    ) {
        if (!configStore.isAutoUpdateCheckEnabled) return
        val config = configStore.getConfig()
        if (!config.canCheckUpdates()) return

        val now = System.currentTimeMillis()
        if (now - configStore.lastUpdateCheckMs < CHECK_INTERVAL_MS) return

        checkNow(config) { result ->
            configStore.lastUpdateCheckMs = System.currentTimeMillis()
            if (result is UpdateCheckResult.UpdateAvailable) {
                onUpdateAvailable(result)
            }
        }
    }

    fun checkNow(
        config: AppConfig,
        callback: (UpdateCheckResult) -> Unit
    ) {
        val apiUri = config.buildLatestReleaseApiUri()
        if (apiUri == null) {
            mainHandler.post { callback(UpdateCheckResult.Unconfigured) }
            return
        }

        executor.execute {
            val result = fetchLatestRelease(apiUri, config)
            mainHandler.post { callback(result) }
        }
    }

    fun showUpdateDialog(
        context: Context,
        configStore: ConfigStore,
        result: UpdateCheckResult.UpdateAvailable
    ) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.update_available_title, result.latestTag))
            .setMessage(context.getString(R.string.update_available_message, result.latestTag))
            .setPositiveButton(R.string.update_open_release) { _, _ ->
                UrlRouter.openExternal(context, result.releaseUri, configStore.isExternalCustomTab)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun fetchLatestRelease(apiUri: Uri, config: AppConfig): UpdateCheckResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(apiUri.toString())
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
            }

            if (connection.responseCode !in 200..299) {
                return UpdateCheckResult.Error
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) return UpdateCheckResult.Error

            val htmlUrl = json.optString("html_url", "").trim()
            val parsedReleaseUri = if (htmlUrl.isNotEmpty()) {
                val candidate = Uri.parse(htmlUrl)
                if (UrlRouter.isSafeWebUri(candidate)) candidate else config.buildReleasesPageUri()
            } else {
                config.buildReleasesPageUri()
            } ?: return UpdateCheckResult.Error

            if (isNewerVersion(tagName, BuildConfig.VERSION_NAME)) {
                UpdateCheckResult.UpdateAvailable(tagName, parsedReleaseUri)
            } else {
                UpdateCheckResult.UpToDate
            }
        } catch (_: Exception) {
            UpdateCheckResult.Error
        } finally {
            connection?.disconnect()
        }
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseSemver(remoteTag) ?: return false
        val currentParts = parseSemver(currentVersion) ?: return false
        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    private fun parseSemver(raw: String): List<Int>? {
        val cleaned = raw.trim().removePrefix("v").removePrefix("V").substringBefore('-')
        if (cleaned.isEmpty()) return null
        val segments = cleaned.split(".")
        val nums = segments.mapNotNull { it.toIntOrNull() }
        return if (nums.size == segments.size && nums.isNotEmpty()) nums else null
    }
}
