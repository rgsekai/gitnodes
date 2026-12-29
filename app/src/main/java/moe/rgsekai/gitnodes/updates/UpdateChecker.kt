package moe.rgsekai.gitnodes.updates

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.downloads.DownloadHandler
import moe.rgsekai.gitnodes.webview.UrlRouter
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

sealed class UpdateCheckResult {
    data object Unconfigured : UpdateCheckResult()
    data object UpToDate : UpdateCheckResult()
    data class UpdateAvailable(
        val latestTag: String,
        val releaseUri: Uri,
        val apkDownloadUri: Uri? = null
    ) : UpdateCheckResult()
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
        val builder = com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.update_available_title, result.latestTag))
            .setMessage(context.getString(R.string.update_available_message, result.latestTag))
            .setNegativeButton(R.string.cancel, null)

        val apkUri = result.apkDownloadUri
        if (apkUri != null) {
            builder.setPositiveButton(R.string.update_download_apk) { _, _ ->
                DownloadHandler.enqueueDownload(
                    context = context,
                    webView = null,
                    url = apkUri.toString(),
                    userAgent = "GitNodes/${BuildConfig.VERSION_NAME}",
                    contentDisposition = null,
                    mimeType = "application/vnd.android.package-archive"
                )
            }
            builder.setNeutralButton(R.string.update_open_release) { _, _ ->
                UrlRouter.openExternal(context, result.releaseUri, configStore.isExternalCustomTab)
            }
        } else {
            builder.setPositiveButton(R.string.update_open_release) { _, _ ->
                UrlRouter.openExternal(context, result.releaseUri, configStore.isExternalCustomTab)
            }
        }

        builder.show()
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

            val apkDownloadUri = run {
                val assets = json.optJSONArray("assets")
                var found: Uri? = null
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name", "")
                        val dlUrl = asset.optString("browser_download_url", "")
                        if (name.endsWith(".apk", ignoreCase = true) && dlUrl.isNotBlank()) {
                            val candidate = Uri.parse(dlUrl)
                            if (UrlRouter.isSafeWebUri(candidate)) {
                                found = candidate
                                break
                            }
                        }
                    }
                }
                found
            }

            if (isNewerVersion(tagName, BuildConfig.VERSION_NAME)) {
                UpdateCheckResult.UpdateAvailable(tagName, parsedReleaseUri, apkDownloadUri)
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
