package moe.rgsekai.gitnodes

import android.app.Application
import android.webkit.CookieManager
import androidx.appcompat.app.AppCompatDelegate
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.color.DynamicColors
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.notifications.BackgroundNotificationWorker
import moe.rgsekai.gitnodes.webview.DynamicShortcutHelper

class GitNodesApp : Application() {

    lateinit var configStore: ConfigStore
        private set

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        AppCompatDelegate.setDefaultNightMode(configStore.themeMode)
        DynamicColors.applyToActivitiesIfAvailable(this)
        DynamicShortcutHelper.refreshShortcuts(this, configStore.getConfig())
        BackgroundNotificationWorker.syncSchedule(this, configStore.isNotificationsMasterEnabled)
        try {
            CookieManager.getInstance()
            if (WebViewFeature.isFeatureSupported(WebViewFeature.STARTUP_FEATURE_SET_DATA_DIRECTORY_SUFFIX)) {
                WebViewCompat.getCurrentWebViewPackage(this)
            }
        } catch (_: Throwable) {
            // Ignore if WebView is disabled or unavailable.
        }
    }
}
