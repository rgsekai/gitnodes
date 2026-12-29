package moe.rgsekai.gitnodes.ui

import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.webview.UrlRouter

object AboutDialog {

    fun show(context: Context, configStore: ConfigStore) {
        val config = configStore.getConfig()
        val versionLine = context.getString(
            R.string.about_version,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        val message = buildString {
            appendLine(versionLine)
            appendLine()
            appendLine(context.getString(R.string.about_license))
            appendLine()
            append(context.getString(R.string.about_disclaimer))
        }

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.about_title)
            .setMessage(message)
            .setPositiveButton(R.string.close, null)

        val repoUri = config.buildRepoUri()
        if (repoUri != null) {
            builder.setNeutralButton(R.string.about_open_repo) { _, _ ->
                UrlRouter.openExternal(context, repoUri, configStore.isExternalCustomTab)
            }
        }

        builder.show()
    }
}
