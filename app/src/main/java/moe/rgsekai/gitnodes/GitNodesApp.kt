package moe.rgsekai.gitnodes

import android.app.Application
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.webview.DynamicShortcutHelper

class GitNodesApp : Application() {

    lateinit var configStore: ConfigStore
        private set

    override fun onCreate() {
        super.onCreate()
        configStore = ConfigStore(this)
        DynamicShortcutHelper.refreshShortcuts(this, configStore.getConfig())
    }
}
