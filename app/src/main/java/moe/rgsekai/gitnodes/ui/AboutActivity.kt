package moe.rgsekai.gitnodes.ui

import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityAboutBinding
import moe.rgsekai.gitnodes.updates.UpdateCheckResult
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.UrlRouter

class AboutActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAboutBinding
    private lateinit var configStore: ConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityAboutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.aboutRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configStore = (application as GitNodesApp).configStore
        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (isDark && configStore.isOledDarkEnabled) {
            binding.aboutRoot.setBackgroundColor(android.graphics.Color.BLACK)
        }
        val config = configStore.getConfig()

        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        binding.versionBadge.text = getString(
            R.string.about_version,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )

        val repoUri = config.buildRepoUri()
        if (repoUri != null) {
            binding.repoSubtitleText.text = config.repoSlug.ifBlank { repoUri.toString() }
            binding.rowProjectRepo.setOnClickListener {
                UrlRouter.openExternal(this, repoUri, configStore.isExternalCustomTab)
            }
        } else {
            binding.rowProjectRepo.visibility = View.GONE
            binding.repoDivider.visibility = View.GONE
        }

        val canUpdate = config.canCheckUpdates()
        binding.rowCheckUpdates.isEnabled = canUpdate
        binding.switchAutoUpdate.isEnabled = canUpdate
        binding.switchAutoUpdate.isChecked = configStore.isAutoUpdateCheckEnabled
        binding.switchAutoUpdate.setOnCheckedChangeListener { _, isChecked ->
            configStore.isAutoUpdateCheckEnabled = isChecked
        }
        if (!canUpdate) {
            binding.updateStatusText.setText(R.string.settings_updates_unconfigured)
        }
        binding.rowCheckUpdates.setOnClickListener {
            binding.rowCheckUpdates.isEnabled = false
            binding.updateStatusText.setText(R.string.update_checking)
            UpdateChecker.checkNow(config) { result ->
                binding.rowCheckUpdates.isEnabled = true
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        binding.updateStatusText.text =
                            getString(R.string.update_available_title, result.latestTag)
                        UpdateChecker.showUpdateDialog(this, configStore, result)
                    }
                    UpdateCheckResult.UpToDate -> {
                        binding.updateStatusText.text =
                            getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME)
                    }
                    UpdateCheckResult.Unconfigured -> {
                        binding.updateStatusText.setText(R.string.settings_updates_unconfigured)
                    }
                    UpdateCheckResult.Error -> {
                        binding.updateStatusText.setText(R.string.update_check_failed)
                    }
                }
            }
        }

        binding.coffeeButton.setOnClickListener {
            val supportUri = Uri.Builder()
                .scheme("https")
                .authority("buymeacoffee.com")
                .appendPath("rgsekai")
                .build()
            UrlRouter.openExternal(this, supportUri, configStore.isExternalCustomTab)
        }
    }
}
