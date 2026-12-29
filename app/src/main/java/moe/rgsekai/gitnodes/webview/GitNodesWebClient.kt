package moe.rgsekai.gitnodes.webview

import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import moe.rgsekai.gitnodes.config.ConfigStore

class GitNodesWebClient(
    private val context: Context,
    private val configStore: ConfigStore,
    private val onPageStarted: (String?) -> Unit,
    private val onPageFinished: (String?) -> Unit,
    private val onMainFrameError: (String?) -> Unit,
    private val onSslErrorBlocked: () -> Unit,
    private val onDetectedUsername: (String) -> Unit = {}
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return true
        val config = configStore.getConfig()

        if (UrlRouter.shouldLoadInWebView(uri, config, configStore.isOpenDocsInApp)) {
            return false
        }

        if (UrlRouter.isSafeWebUri(uri) && (request.isRedirect || UrlRouter.isDownloadRedirect(uri))) {
            return false
        }

        UrlRouter.openExternal(context, uri, configStore.isExternalCustomTab)
        return true
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        onPageStarted(url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        CookieManager.getInstance().flush()
        ScriptInjector.injectAll(
            context = context,
            webView = view,
            config = configStore.getConfig(),
            hideBanners = configStore.isHideBannersEnabled,
            oledDark = configStore.isOledDarkEnabled,
            isDesktopMode = configStore.isDesktopMode
        )
        view.evaluateJavascript(
            "(function(){var m=document.querySelector('meta[name=\"user-login\"]');return m?m.getAttribute('content')||'':'';})()"
        ) { raw ->
            val cleaned = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
            if (cleaned.isNotEmpty() && cleaned != "null") {
                onDetectedUsername(cleaned)
            }
        }
        onPageFinished(url)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        super.onReceivedError(view, request, error)
        if (request.isForMainFrame) {
            onMainFrameError(error.description?.toString())
        }
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError
    ) {
        handler.cancel()
        onSslErrorBlocked()
    }
}
