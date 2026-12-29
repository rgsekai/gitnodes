package moe.rgsekai.gitnodes.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.downloads.DownloadHandler
import org.json.JSONObject

object WebViewConfigurator {

    @SuppressLint("SetJavaScriptEnabled")
    fun configure(
        context: Context,
        webView: WebView,
        config: AppConfig,
        isDesktopMode: Boolean,
        onDrawerStateChanged: (Boolean) -> Unit = {}
    ) {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

        val settings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.allowFileAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false

        settings.setSupportZoom(true)
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.mediaPlaybackRequiresUserGesture = true
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        settings.loadsImagesAutomatically = true
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)

        applyUserAgent(context, settings, isDesktopMode)
        applyDarkMode(context, settings)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        val origin = config.baseOrigin()
        if (origin != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.removeWebMessageListener(webView, BRIDGE_OBJECT_NAME)
                WebViewCompat.addWebMessageListener(
                    webView,
                    BRIDGE_OBJECT_NAME,
                    setOf(origin)
                ) { _, message, _, _, _ ->
                    val payload = message.data
                    if (!payload.isNullOrBlank()) {
                        try {
                            val obj = JSONObject(payload)
                            if (obj.optString("type") == "drawer_state") {
                                val open = obj.optBoolean("open", false)
                                Handler(Looper.getMainLooper()).post {
                                    onDrawerStateChanged(open)
                                }
                                return@addWebMessageListener
                            }
                        } catch (_: Exception) {
                            // Fall through to download handler.
                        }
                        DownloadHandler.saveBlobPayload(context, payload)
                    }
                }
            } catch (_: Exception) {
                // Ignore if origin is invalid or listener registration is unsupported.
            }
        }
    }

    fun applyUserAgent(context: Context, settings: WebSettings, isDesktopMode: Boolean) {
        val defaultUa = WebSettings.getDefaultUserAgent(context)
        val cleanUa = defaultUa
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(" wv ", " ")

        if (isDesktopMode) {
            val chromeToken = Regex("Chrome/[0-9.]+").find(cleanUa)?.value ?: "Chrome/131.0.0.0"
            settings.userAgentString =
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chromeToken Safari/537.36"
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.textZoom = 100
        } else {
            settings.userAgentString = cleanUa
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
        }
    }

    private fun applyDarkMode(context: Context, settings: WebSettings) {
        val nightModeFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isDark = nightModeFlags == Configuration.UI_MODE_NIGHT_YES
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, isDark)
        }
    }

    private const val BRIDGE_OBJECT_NAME = "gitnodesBridge"
}
