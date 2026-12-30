package moe.rgsekai.gitnodes.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivitySetupBinding
import moe.rgsekai.gitnodes.webview.DynamicShortcutHelper

class SetupActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySetupBinding
    private lateinit var configStore: ConfigStore
    private var isInitialSetup: Boolean = false

    private val importJsonLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) handleImportJson(uri)
        }

    private val exportJsonLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            if (uri != null) handleExportJson(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.setupRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configStore = (application as GitNodesApp).configStore
        isInitialSetup = intent.getBooleanExtra(EXTRA_INITIAL_SETUP, false)

        if (!isInitialSetup) {
            binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
            binding.toolbar.setNavigationOnClickListener { finish() }
        }

        populateFields(configStore.getConfig())
        setupListeners()
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (isDark && configStore.isOledDarkEnabled) {
            binding.setupRoot.setBackgroundColor(Color.BLACK)
        }
    }

    private fun populateFields(config: AppConfig) {
        binding.baseHostInput.setText(config.baseHost)
        val extraAllowed = config.allowedHosts.filter { it != config.baseHost }
        binding.allowedHostsInput.setText(extraAllowed.joinToString(", "))
        binding.docsHostInput.setText(config.docsHost)
        binding.apiHostInput.setText(config.apiHost)
        binding.repoSlugInput.setText(config.repoSlug)
        binding.navPathsInput.setText(config.navPaths.toJsonString())
        binding.bannerSelectorsInput.setText(config.bannerSelectors.joinToString(", "))
    }

    private fun setupListeners() {
        binding.saveButton.setOnClickListener {
            binding.baseHostLayout.error = null
            binding.repoSlugLayout.error = null

            val result = configStore.saveRuntimeConfig(
                baseHostInput = binding.baseHostInput.text?.toString().orEmpty(),
                allowedHostsInput = binding.allowedHostsInput.text?.toString().orEmpty(),
                docsHostInput = binding.docsHostInput.text?.toString().orEmpty(),
                apiHostInput = binding.apiHostInput.text?.toString().orEmpty(),
                repoSlugInput = binding.repoSlugInput.text?.toString().orEmpty(),
                navPathsInput = binding.navPathsInput.text?.toString().orEmpty(),
                bannerSelectorsInput = binding.bannerSelectorsInput.text?.toString().orEmpty()
            )

            result.onSuccess { savedConfig ->
                DynamicShortcutHelper.refreshShortcuts(this, savedConfig)
                Toast.makeText(this, R.string.setup_saved_toast, Toast.LENGTH_SHORT).show()
                if (isInitialSetup) {
                    startActivity(Intent(this, MainActivity::class.java))
                } else {
                    setResult(RESULT_OK)
                }
                finish()
            }.onFailure { err ->
                val msg = err.message.orEmpty()
                if (msg.contains("slug", ignoreCase = true)) {
                    binding.repoSlugLayout.error = getString(R.string.setup_invalid_slug)
                } else {
                    binding.baseHostLayout.error = getString(R.string.setup_invalid_host)
                }
            }
        }

        binding.importJsonButton.setOnClickListener {
            importJsonLauncher.launch(arrayOf("application/json", "text/plain"))
        }

        binding.exportJsonButton.setOnClickListener {
            exportJsonLauncher.launch("gitnodes-config.json")
        }

        binding.resetDefaultsButton.setOnClickListener {
            configStore.resetRuntimeOverrides()
            val refreshed = configStore.getConfig()
            populateFields(refreshed)
            DynamicShortcutHelper.refreshShortcuts(this, refreshed)
        }
    }

    private fun handleImportJson(uri: Uri) {
        try {
            val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("Empty file")
            configStore.importFromJson(content)
                .onSuccess { imported ->
                    populateFields(imported)
                    DynamicShortcutHelper.refreshShortcuts(this, imported)
                    Toast.makeText(this, R.string.setup_imported_toast, Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(this, R.string.setup_import_failed, Toast.LENGTH_SHORT).show()
                }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.setup_import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleExportJson(uri: Uri) {
        try {
            val json = configStore.exportToJson()
            contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(json) }
                ?: throw IllegalStateException("Cannot open output stream")
            Toast.makeText(this, R.string.setup_exported_toast, Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, R.string.setup_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        const val EXTRA_INITIAL_SETUP = "extra_initial_setup"
    }
}
