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
        oledDark: Boolean,
        isDesktopMode: Boolean
    ) {
        if (isDesktopMode) {
            injectDesktopViewport(webView)
        }
        if (hideBanners && config.bannerSelectors.isNotEmpty()) {
            injectHideBanners(context, webView, config.bannerSelectors)
        }
        syncOledDarkCss(context, webView, oledDark)
        injectDrawerObserverAndSafetyPadding(webView)
    }

    fun syncOledDarkCss(context: Context, webView: WebView, oledDark: Boolean) {
        val nightModeFlags = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val isDark = nightModeFlags == Configuration.UI_MODE_NIGHT_YES
        if (oledDark && isDark) {
            injectOledDarkCss(context, webView)
        } else {
            removeOledDarkCss(webView)
        }
    }

    private fun injectDrawerObserverAndSafetyPadding(webView: WebView) {
        val js = """
            (function() {
                var styleId = 'gitnodes-drawer-safety';
                var safetyEl = document.getElementById(styleId);
                if (!safetyEl) {
                    safetyEl = document.createElement('style');
                    safetyEl.id = styleId;
                    (document.head || document.documentElement).appendChild(safetyEl);
                }
                safetyEl.textContent =
                    'body { padding-bottom: 84px !important; }\n' +
                    'dialog[open], [role="dialog"][aria-modal="true"], .Overlay--visible { padding-bottom: 84px !important; }';
                if (window.__gitnodesDrawerObserver) return;
                var lastOpen = null;
                var checkDrawer = function() {
                    var open = !!document.querySelector('dialog[open], [role="dialog"][aria-modal="true"], .Overlay--visible');
                    if (open !== lastOpen) {
                        lastOpen = open;
                        if (window.gitnodesBridge) {
                            window.gitnodesBridge.postMessage(JSON.stringify({ type: 'drawer_state', open: open }));
                        }
                    }
                };
                window.__gitnodesDrawerObserver = new MutationObserver(checkDrawer);
                if (document.body) {
                    window.__gitnodesDrawerObserver.observe(document.body, {
                        childList: true,
                        subtree: true,
                        attributes: true,
                        attributeFilter: ['open', 'class', 'aria-modal']
                    });
                }
                checkDrawer();
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun injectDesktopViewport(webView: WebView) {
        val js = """
            (function() {
                var meta = document.querySelector('meta[name="viewport"]');
                if (!meta) {
                    meta = document.createElement('meta');
                    meta.name = 'viewport';
                    var target = document.head || document.documentElement;
                    if (target) target.appendChild(meta);
                }
                if (meta) {
                    meta.setAttribute('content', 'width=1280, initial-scale=0.35, minimum-scale=0.2, maximum-scale=5.0, user-scalable=yes');
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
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

    private fun removeOledDarkCss(webView: WebView) {
        val js = """
            (function() {
                var el = document.getElementById('gitnodes-oled-dark-style');
                if (el) el.remove();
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
