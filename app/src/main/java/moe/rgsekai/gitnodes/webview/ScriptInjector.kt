package moe.rgsekai.gitnodes.webview

import android.content.Context
import android.content.res.Configuration
import android.webkit.WebView
import moe.rgsekai.gitnodes.config.AppConfig
import org.json.JSONArray

object ScriptInjector {

    fun injectAll(
        context: Context,
        webView: WebView,
        config: AppConfig,
        hideBanners: Boolean,
        oledDark: Boolean
    ) {
        if (hideBanners && config.bannerSelectors.isNotEmpty()) {
            injectHideBanners(context, webView, config.bannerSelectors)
        }
        val nightModeFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isDark = nightModeFlags == Configuration.UI_MODE_NIGHT_YES
        if (oledDark && isDark) {
            injectOledDarkCss(context, webView)
        }
    }

    private fun injectHideBanners(
        context: Context,
        webView: WebView,
        selectors: List<String>
    ) {
        val script = readAsset(context, "inject/hide_banners.js") ?: return
        val selectorsJson = JSONArray(selectors).toString()
        val payload = "$script\nif (window.__gitnodesHideBanners) { window.__gitnodesHideBanners($selectorsJson); }"
        webView.evaluateJavascript(payload, null)
    }

    private fun injectOledDarkCss(context: Context, webView: WebView) {
        val css = readAsset(context, "inject/oled_dark.css") ?: return
        val escapedCss = css
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\r", "")
            .replace("\n", "\\n")
        val js = """
            (function() {
                var id = 'gitnodes-oled-dark-style';
                var el = document.getElementById(id);
                if (!el) {
                    el = document.createElement('style');
                    el.id = id;
                    (document.head || document.documentElement).appendChild(el);
                }
                el.textContent = '$escapedCss';
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun readAsset(context: Context, path: String): String? {
        return try {
            context.assets.open(path).bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }
}
