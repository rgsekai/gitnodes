package moe.rgsekai.gitnodes.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivitySettingsBinding
import moe.rgsekai.gitnodes.security.BiometricGate
import moe.rgsekai.gitnodes.updates.UpdateCheckResult
import moe.rgsekai.gitnodes.updates.UpdateChecker

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var configStore: ConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configStore = (application as GitNodesApp).configStore

        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        bindState()
        bindListeners()
    }

    override fun onResume() {
        super.onResume()
        updateUpdateControls()
    }

    private fun bindState() {
        val checkedThemeId = when (configStore.themeMode) {
            AppCompatDelegate.MODE_NIGHT_NO -> R.id.btnThemeLight
            AppCompatDelegate.MODE_NIGHT_YES -> R.id.btnThemeDark
            else -> R.id.btnThemeSystem
        }
        binding.themeToggleGroup.check(checkedThemeId)

        updateNavbarStyleButtonLabel()

        binding.switchDocsInApp.isChecked = configStore.isOpenDocsInApp
        binding.switchExternalCustomTab.isChecked = configStore.isExternalCustomTab
        binding.switchDesktopMode.isChecked = configStore.isDesktopMode
        binding.switchHideBanners.isChecked = configStore.isHideBannersEnabled
        binding.switchOledDark.isChecked = configStore.isOledDarkEnabled
        binding.switchBiometricLock.isChecked = configStore.isBiometricLockEnabled
        binding.switchAutoUpdate.isChecked = configStore.isAutoUpdateCheckEnabled
        updateUpdateControls()
    }

    private fun updateUpdateControls() {
        val canUpdate = configStore.getConfig().canCheckUpdates()
        binding.switchAutoUpdate.isEnabled = canUpdate
        binding.checkUpdatesButton.isEnabled = canUpdate
        binding.updatesDisabledNote.visibility = if (canUpdate) View.GONE else View.VISIBLE
    }

    private fun bindListeners() {
        binding.themeToggleGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val mode = when (checkedId) {
                R.id.btnThemeLight -> AppCompatDelegate.MODE_NIGHT_NO
                R.id.btnThemeDark -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (configStore.themeMode != mode) {
                configStore.themeMode = mode
                AppCompatDelegate.setDefaultNightMode(mode)
                setResult(RESULT_OK)
            }
        }

        binding.navbarStyleButton.setOnClickListener {
            showNavbarStylePicker()
        }

        binding.editEndpointsButton.setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
        }

        binding.switchDocsInApp.setOnCheckedChangeListener { _, isChecked ->
            configStore.isOpenDocsInApp = isChecked
        }

        binding.switchExternalCustomTab.setOnCheckedChangeListener { _, isChecked ->
            configStore.isExternalCustomTab = isChecked
        }

        binding.switchDesktopMode.setOnCheckedChangeListener { _, isChecked ->
            configStore.isDesktopMode = isChecked
            setResult(RESULT_OK)
        }

        binding.switchHideBanners.setOnCheckedChangeListener { _, isChecked ->
            configStore.isHideBannersEnabled = isChecked
            setResult(RESULT_OK)
        }

        binding.switchOledDark.setOnCheckedChangeListener { _, isChecked ->
            configStore.isOledDarkEnabled = isChecked
            setResult(RESULT_OK)
        }

        binding.switchBiometricLock.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isChecked && !BiometricGate.canAuthenticate(this)) {
                buttonView.isChecked = false
                Toast.makeText(this, R.string.settings_biometric_unavailable, Toast.LENGTH_LONG).show()
                return@setOnCheckedChangeListener
            }
            configStore.isBiometricLockEnabled = isChecked
        }

        binding.clearCacheButton.setOnClickListener {
            try {
                WebView(this).apply {
                    clearCache(true)
                    destroy()
                }
            } catch (_: Throwable) {
                // Ignore if WebView is unavailable.
            }
            Toast.makeText(this, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show()
        }

        binding.signOutButton.setOnClickListener {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
            configStore.clearApiToken()
            setResult(RESULT_OK)
            Toast.makeText(this, R.string.settings_signed_out, Toast.LENGTH_SHORT).show()
        }

        binding.switchAutoUpdate.setOnCheckedChangeListener { _, isChecked ->
            configStore.isAutoUpdateCheckEnabled = isChecked
        }

        binding.checkUpdatesButton.setOnClickListener {
            val config = configStore.getConfig()
            UpdateChecker.checkNow(config) { result ->
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        UpdateChecker.showUpdateDialog(this, configStore, result)
                    }
                    UpdateCheckResult.UpToDate -> {
                        Toast.makeText(
                            this,
                            getString(R.string.update_up_to_date, BuildConfig.VERSION_NAME),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    UpdateCheckResult.Unconfigured -> {
                        Toast.makeText(this, R.string.settings_updates_unconfigured, Toast.LENGTH_SHORT).show()
                    }
                    UpdateCheckResult.Error -> {
                        Toast.makeText(this, R.string.update_check_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        binding.aboutButton.setOnClickListener {
            AboutDialog.show(this, configStore)
        }

        binding.advancedHeaderRow.setOnClickListener {
            val isVisible = binding.advancedContainer.visibility == View.VISIBLE
            binding.advancedContainer.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.advancedChevron.animate()
                .rotation(if (isVisible) 0f else 180f)
                .setDuration(180)
                .start()
        }
    }

    private fun updateNavbarStyleButtonLabel() {
        val labelRes = when (configStore.navbarStyle) {
            ConfigStore.NAV_STYLE_EXPANDING_PILL -> R.string.settings_navbar_expanding_pill
            ConfigStore.NAV_STYLE_DOCKED_BAR -> R.string.settings_navbar_docked_bar
            ConfigStore.NAV_STYLE_MINIMAL_GLOW -> R.string.settings_navbar_minimal_glow
            ConfigStore.NAV_STYLE_TRANSLUCENT_FADE -> R.string.settings_navbar_translucent_fade
            else -> R.string.settings_navbar_floating_pill
        }
        binding.navbarStyleButton.text = getString(labelRes)
    }

    private fun showNavbarStylePicker() {
        val labels = arrayOf(
            "${getString(R.string.settings_navbar_floating_pill)} — ${getString(R.string.settings_navbar_floating_pill_desc)}",
            "${getString(R.string.settings_navbar_expanding_pill)} — ${getString(R.string.settings_navbar_expanding_pill_desc)}",
            "${getString(R.string.settings_navbar_docked_bar)} — ${getString(R.string.settings_navbar_docked_bar_desc)}",
            "${getString(R.string.settings_navbar_minimal_glow)} — ${getString(R.string.settings_navbar_minimal_glow_desc)}",
            "${getString(R.string.settings_navbar_translucent_fade)} — ${getString(R.string.settings_navbar_translucent_fade_desc)}"
        )
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_navbar_style)
            .setSingleChoiceItems(labels, configStore.navbarStyle) { dialog, which ->
                configStore.navbarStyle = which
                updateNavbarStyleButtonLabel()
                setResult(RESULT_OK)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
