package moe.rgsekai.gitnodes.webview

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import moe.rgsekai.gitnodes.config.AppConfig

object UrlRouter {

    fun isSafeWebUri(uri: Uri?): Boolean {
        val scheme = uri?.scheme?.lowercase() ?: return false
        return scheme == "https" && !uri.host.isNullOrBlank()
    }

    fun shouldLoadInWebView(
        uri: Uri,
        config: AppConfig,
        openDocsInApp: Boolean
    ): Boolean {
        if (!config.isConfigured()) return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false

        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false

        if (config.allowedHosts.any { matchesHost(host, it) }) {
            return true
        }
        if (openDocsInApp && config.docsHost.isNotBlank() && matchesHost(host, config.docsHost)) {
            return true
        }
        return false
    }

    fun isDownloadRedirect(uri: Uri): Boolean {
        val path = uri.path?.lowercase().orEmpty()
        val query = uri.query?.lowercase().orEmpty()
        return path.contains("/artifacts/") ||
            path.contains("/releases/download/") ||
            path.contains("/archive/") ||
            path.endsWith(".apk") ||
            path.endsWith(".zip") ||
            path.endsWith(".tar.gz") ||
            query.contains("attachment")
    }

    fun openExternal(context: Context, uri: Uri, useCustomTab: Boolean): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && scheme != "http" && scheme != "mailto") {
            return false
        }

        if (useCustomTab && scheme == "https") {
            try {
                val customTabsIntent = CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                customTabsIntent.launchUrl(context, uri)
                return true
            } catch (_: Exception) {
                // Fall back to default browser intent below.
            }
        }

        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    private fun matchesHost(actualHost: String, configuredHost: String): Boolean {
        val normalizedConfigured = configuredHost.substringBefore(':').lowercase().trimEnd('.')
        return actualHost == normalizedConfigured
    }
}
