package moe.rgsekai.gitnodes.ui

import android.content.Context
import android.net.Uri
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.updates.UpdateCheckResult
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.UrlRouter

object AboutDialog {

    fun show(context: Context, configStore: ConfigStore) {
        val config = configStore.getConfig()
        val density = context.resources.displayMetrics.density
        val pad = (20 * density).toInt()

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * density).toInt(), pad, (8 * density).toInt())
        }

        val versionView = TextView(context).apply {
            text = context.getString(
                R.string.about_version,
                BuildConfig.VERSION_NAME,
                BuildConfig.VERSION_CODE
            )
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
        }
        container.addView(versionView)

        val licenseView = TextView(context).apply {
            text = "${context.getString(R.string.about_license)}\n\n${context.getString(R.string.about_disclaimer)}"
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, (8 * density).toInt(), 0, (14 * density).toInt())
        }
        container.addView(licenseView)

        // Real Update Checker section
        val updateStatusView = TextView(context).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
            visibility = View.GONE
            setPadding(0, 0, 0, (6 * density).toInt())
        }
        container.addView(updateStatusView)

        val checkUpdatesBtn = MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = context.getString(R.string.about_check_updates)
            isEnabled = config.canCheckUpdates()
            setOnClickListener {
                isEnabled = false
                updateStatusView.visibility = View.VISIBLE
                updateStatusView.text = context.getString(R.string.update_checking)
                UpdateChecker.checkNow(config) { result ->
                    isEnabled = true
                    when (result) {
                        is UpdateCheckResult.UpdateAvailable -> {
                            updateStatusView.text = context.getString(R.string.update_available_title, result.latestTag)
                            UpdateChecker.showUpdateDialog(context, configStore, result)
                        }
                        UpdateCheckResult.UpToDate -> {
                            updateStatusView.text = context.getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
                        }
                        UpdateCheckResult.Unconfigured -> {
                            updateStatusView.text = context.getString(R.string.settings_updates_unconfigured)
                        }
                        UpdateCheckResult.Error -> {
                            updateStatusView.text = context.getString(R.string.update_check_failed)
                        }
                    }
                }
            }
        }
        container.addView(checkUpdatesBtn)

        // Support the Project (Buy Me a Coffee) card
        val supportCard = MaterialCardView(context).apply {
            radius = 16 * density
            cardElevation = 0f
            setCardBackgroundColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * density).toInt()
            }
        }
        val supportInner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val innerPad = (14 * density).toInt()
            setPadding(innerPad, innerPad, innerPad, innerPad)
        }
        val supportTitle = TextView(context).apply {
            text = context.getString(R.string.about_support_title)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
        }
        val supportBody = TextView(context).apply {
            text = context.getString(R.string.about_support_body)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            setPadding(0, (4 * density).toInt(), 0, (10 * density).toInt())
        }
        val coffeeBtn = MaterialButton(context).apply {
            text = context.getString(R.string.about_buy_me_a_coffee)
            setOnClickListener {
                val supportUri = Uri.Builder()
                    .scheme("https")
                    .authority("buymeacoffee.com")
                    .appendPath("rgsekai")
                    .build()
                UrlRouter.openExternal(context, supportUri, configStore.isExternalCustomTab)
            }
        }
        supportInner.addView(supportTitle)
        supportInner.addView(supportBody)
        supportInner.addView(coffeeBtn)
        supportCard.addView(supportInner)
        container.addView(supportCard)

        val scrollView = ScrollView(context).apply {
            addView(container)
        }

        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.about_title)
            .setView(scrollView)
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
