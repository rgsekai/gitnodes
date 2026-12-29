package moe.rgsekai.gitnodes.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityMainBinding
import moe.rgsekai.gitnodes.downloads.DownloadHandler
import moe.rgsekai.gitnodes.security.BiometricGate
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.GitNodesChromeClient
import moe.rgsekai.gitnodes.webview.GitNodesWebClient
import moe.rgsekai.gitnodes.webview.UrlRouter
import moe.rgsekai.gitnodes.webview.WebViewConfigurator
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: ConfigStore

    private var webView: WebView? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var isUnlocked = false
    private var awaitingExternalResult = false
    private var lastFailedUrl: String? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingExternalResult = false
            val callback = filePathCallback
            filePathCallback = null
            if (callback == null) return@registerForActivityResult

            val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            callback.onReceiveValue(uris)
        }

    private val settingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingExternalResult = false
            val wv = webView ?: return@registerForActivityResult
            val config = configStore.getConfig()
            if (!config.isConfigured()) {
                launchSetup()
                return@registerForActivityResult
            }
            WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode)
            if (result.resultCode == RESULT_OK) {
                wv.reload()
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        configStore = (application as GitNodesApp).configStore
        val config = configStore.getConfig()
        if (!config.isConfigured()) {
            launchSetup()
            return
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        setupBackNavigation()

        if (!initializeWebView(savedInstanceState)) {
            showWebViewMissing()
            return
        }

        setupSwipeRefresh()
        setupBottomNavigation()
        setupOfflineView()
        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            val initialUri = extractIntentUri(intent) ?: config.baseUri()
            if (initialUri != null) {
                webView?.loadUrl(initialUri.toString())
            }
        }

        UpdateChecker.checkIfDue(this, configStore) { update ->
            UpdateChecker.showUpdateDialog(this, configStore, update)
        }
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        if (configStore.isBiometricLockEnabled && !isUnlocked && !awaitingExternalResult) {
            BiometricGate.authenticate(
                activity = this,
                onSuccess = { isUnlocked = true },
                onFailure = { finishAffinity() }
            )
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        webView?.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!awaitingExternalResult && !isChangingConfigurations) {
            isUnlocked = false
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val uri = extractIntentUri(intent) ?: return
        val config = configStore.getConfig()
        if (UrlRouter.shouldLoadInWebView(uri, config, configStore.isOpenDocsInApp)) {
            hideOfflineView()
            webView?.loadUrl(uri.toString())
        } else {
            UrlRouter.openExternal(this, uri, configStore.isExternalCustomTab)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView?.saveState(outState)
    }

    override fun onDestroy() {
        webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.setDownloadListener(null)
            wv.webChromeClient = null
            wv.destroy()
        }
        webView = null
        super.onDestroy()
    }

    private fun launchSetup() {
        val intent = Intent(this, SetupActivity::class.java).apply {
            putExtra(SetupActivity.EXTRA_INITIAL_SETUP, true)
        }
        startActivity(intent)
        finish()
    }

    private fun applyEdgeToEdgeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, 0)
            binding.bottomNav.setPadding(0, 0, 0, bars.bottom)
            insets
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    exitFullscreen()
                    return
                }
                val wv = webView
                if (wv != null && wv.canGoBack()) {
                    hideOfflineView()
                    wv.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initializeWebView(savedInstanceState: Bundle?): Boolean {
        if (WebViewCompat.getCurrentWebViewPackage(this) == null) {
            return false
        }

        val wv = try {
            WebView(this)
        } catch (_: Throwable) {
            return false
        }

        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        val config = configStore.getConfig()
        WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode)

        wv.webViewClient = GitNodesWebClient(
            context = this,
            configStore = configStore,
            onPageStarted = { url ->
                lastFailedUrl = url
                hideOfflineView()
                binding.progressBar.visibility = View.VISIBLE
            },
            onPageFinished = {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
            },
            onMainFrameError = {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                showOfflineView()
            },
            onSslErrorBlocked = {
                Toast.makeText(this, R.string.ssl_error_blocked, Toast.LENGTH_LONG).show()
            }
        )

        wv.webChromeClient = GitNodesChromeClient(
            onProgressChanged = { progress ->
                binding.progressBar.progress = progress
                if (progress >= 100) {
                    binding.progressBar.visibility = View.GONE
                }
            },
            onLaunchFileChooser = { chooserIntent, callback ->
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                awaitingExternalResult = true
                try {
                    fileChooserLauncher.launch(chooserIntent)
                } catch (_: Exception) {
                    awaitingExternalResult = false
                    filePathCallback = null
                    callback.onReceiveValue(null)
                }
            },
            onEnterFullscreen = { view, callback -> enterFullscreen(view, callback) },
            onExitFullscreen = { exitFullscreen() }
        )

        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            DownloadHandler.enqueueDownload(this, url, userAgent, contentDisposition, mimeType)
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0f
        var startY = 0f
        var isHorizontalDrag = false

        wv.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    isHorizontalDrag = false
                    binding.swipeRefresh.isEnabled = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isHorizontalDrag) {
                        val dx = abs(event.x - startX)
                        val dy = abs(event.y - startY)
                        if (dx > touchSlop && dx > dy) {
                            isHorizontalDrag = true
                            binding.swipeRefresh.isEnabled = false
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isHorizontalDrag = false
                    binding.swipeRefresh.isEnabled = true
                }
            }
            false
        }

        if (savedInstanceState != null) {
            wv.restoreState(savedInstanceState)
        }

        binding.webViewContainer.addView(wv)
        webView = wv
        return true
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            webView?.canScrollVertically(-1) == true
        }
        binding.swipeRefresh.setOnRefreshListener {
            hideOfflineView()
            val wv = webView
            if (wv != null && !wv.url.isNullOrBlank()) {
                wv.reload()
            } else {
                configStore.getConfig().baseUri()?.let { wv?.loadUrl(it.toString()) }
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            val config = configStore.getConfig()
            val targetPath = when (item.itemId) {
                R.id.nav_home -> config.navPaths.home
                R.id.nav_repos -> config.navPaths.repos
                R.id.nav_issues -> config.navPaths.issues
                R.id.nav_notifications -> config.navPaths.notifications
                R.id.nav_menu -> {
                    showMenuSheet()
                    return@setOnItemSelectedListener false
                }
                else -> return@setOnItemSelectedListener false
            }

            val uri = config.buildPathUri(targetPath)
            if (uri != null) {
                hideOfflineView()
                webView?.loadUrl(uri.toString())
            }
            true
        }
    }

    private fun setupOfflineView() {
        binding.offlineView.retryButton.setOnClickListener {
            hideOfflineView()
            val wv = webView ?: return@setOnClickListener
            val target = lastFailedUrl ?: wv.url ?: configStore.getConfig().baseUri()?.toString()
            if (!target.isNullOrBlank()) {
                wv.loadUrl(target)
            }
        }
    }

    private fun showOfflineView() {
        binding.offlineView.root.visibility = View.VISIBLE
        binding.swipeRefresh.visibility = View.INVISIBLE
    }

    private fun hideOfflineView() {
        binding.offlineView.root.visibility = View.GONE
        binding.swipeRefresh.visibility = View.VISIBLE
    }

    private fun showWebViewMissing() {
        binding.progressBar.visibility = View.GONE
        binding.swipeRefresh.visibility = View.GONE
        binding.bottomNav.visibility = View.GONE
        binding.webviewMissingView.root.visibility = View.VISIBLE
        binding.webviewMissingView.openWebViewSettingsButton.setOnClickListener {
            val intent = Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS)
            try {
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = view
        customViewCallback = callback
        binding.fullscreenContainer.addView(view)
        binding.fullscreenContainer.visibility = View.VISIBLE
        binding.bottomNav.visibility = View.GONE
    }

    private fun exitFullscreen() {
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        binding.fullscreenContainer.visibility = View.GONE
        binding.bottomNav.visibility = View.VISIBLE
    }

    private fun showMenuSheet() {
        val dialog = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val config = configStore.getConfig()

        fun addMenuItem(label: String, action: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                textSize = 16f
                val vPad = (14 * resources.displayMetrics.density).toInt()
                val hPad = (8 * resources.displayMetrics.density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            container.addView(tv)
        }

        addMenuItem(getString(R.string.menu_open_profile)) {
            config.buildPathUri(config.navPaths.profile)?.let { uri ->
                hideOfflineView()
                webView?.loadUrl(uri.toString())
            }
        }
        addMenuItem(getString(R.string.menu_endpoint_config)) {
            awaitingExternalResult = true
            settingsLauncher.launch(Intent(this, SetupActivity::class.java))
        }
        addMenuItem(getString(R.string.menu_settings)) {
            awaitingExternalResult = true
            settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
        }
        val desktopLabel = if (configStore.isDesktopMode) {
            "${getString(R.string.menu_desktop_mode)} ✓"
        } else {
            getString(R.string.menu_desktop_mode)
        }
        addMenuItem(desktopLabel) {
            val nextMode = !configStore.isDesktopMode
            configStore.isDesktopMode = nextMode
            webView?.let { wv ->
                WebViewConfigurator.applyUserAgent(this, wv.settings, nextMode)
                wv.reload()
            }
        }
        addMenuItem(getString(R.string.menu_refresh)) {
            webView?.reload()
        }
        addMenuItem(getString(R.string.menu_share_url)) {
            val currentUrl = webView?.url
            if (currentUrl.isNullOrBlank()) {
                Toast.makeText(this, R.string.no_url_to_share, Toast.LENGTH_SHORT).show()
            } else {
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, currentUrl)
                }
                startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
            }
        }
        addMenuItem(getString(R.string.menu_open_browser)) {
            val currentUrl = webView?.url ?: config.baseUri()?.toString()
            if (!currentUrl.isNullOrBlank()) {
                UrlRouter.openExternal(this, Uri.parse(currentUrl), useCustomTab = true)
            }
        }
        addMenuItem(getString(R.string.menu_about)) {
            AboutDialog.show(this, configStore)
        }

        dialog.setContentView(container)
        dialog.show()
    }

    private fun extractIntentUri(intent: Intent?): Uri? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_VIEW) {
            val data = intent.data
            if (UrlRouter.isSafeWebUri(data)) return data
        } else if (intent.action == Intent.ACTION_SEND) {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
            if (!text.isNullOrEmpty()) {
                val parsed = Uri.parse(text)
                if (UrlRouter.isSafeWebUri(parsed)) return parsed
            }
        }
        return null
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
