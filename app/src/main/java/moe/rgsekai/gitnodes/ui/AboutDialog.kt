package moe.rgsekai.gitnodes.ui

import android.content.Context
import android.content.Intent
import moe.rgsekai.gitnodes.config.ConfigStore

object AboutDialog {
    fun show(context: Context, @Suppress("UNUSED_PARAMETER") configStore: ConfigStore) {
        context.startActivity(Intent(context, AboutActivity::class.java))
    }
}
