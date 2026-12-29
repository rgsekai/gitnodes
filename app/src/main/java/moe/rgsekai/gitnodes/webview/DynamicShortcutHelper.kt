package moe.rgsekai.gitnodes.webview

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.ui.MainActivity

object DynamicShortcutHelper {

    fun refreshShortcuts(context: Context, config: AppConfig) {
        if (!config.isConfigured()) {
            ShortcutManagerCompat.removeAllDynamicShortcuts(context)
            return
        }

        val shortcuts = mutableListOf<ShortcutInfoCompat>()

        config.buildPathUri(config.navPaths.notifications)?.let { uri ->
            shortcuts.add(
                ShortcutInfoCompat.Builder(context, "shortcut_notifications")
                    .setShortLabel(context.getString(R.string.shortcut_notifications_short))
                    .setLongLabel(context.getString(R.string.shortcut_notifications_long))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_nav_notifications))
                    .setIntent(
                        Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java)
                    )
                    .build()
            )
        }

        config.buildPathUri(config.navPaths.newIssue)?.let { uri ->
            shortcuts.add(
                ShortcutInfoCompat.Builder(context, "shortcut_new_issue")
                    .setShortLabel(context.getString(R.string.shortcut_new_issue_short))
                    .setLongLabel(context.getString(R.string.shortcut_new_issue_long))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_nav_issues))
                    .setIntent(
                        Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java)
                    )
                    .build()
            )
        }

        config.buildPathUri(config.navPaths.repos)?.let { uri ->
            shortcuts.add(
                ShortcutInfoCompat.Builder(context, "shortcut_repos")
                    .setShortLabel(context.getString(R.string.shortcut_repos_short))
                    .setLongLabel(context.getString(R.string.shortcut_repos_long))
                    .setIcon(IconCompat.createWithResource(context, R.drawable.ic_nav_repos))
                    .setIntent(
                        Intent(Intent.ACTION_VIEW, uri, context, MainActivity::class.java)
                    )
                    .build()
            )
        }

        if (shortcuts.isNotEmpty()) {
            ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        }
    }
}
