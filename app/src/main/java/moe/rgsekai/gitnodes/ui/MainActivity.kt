package moe.rgsekai.gitnodes.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.webkit.WebViewCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityMainBinding
import moe.rgsekai.gitnodes.downloads.DownloadHandler
import moe.rgsekai.gitnodes.notifications.FavoritesAdapter
import moe.rgsekai.gitnodes.notifications.NotificationAdapter
import moe.rgsekai.gitnodes.notifications.NotificationCategory
import moe.rgsekai.gitnodes.notifications.NotificationItem
import moe.rgsekai.gitnodes.notifications.NotificationRepository
import moe.rgsekai.gitnodes.security.BiometricGate
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.GitNodesChromeClient
import moe.rgsekai.gitnodes.webview.GitNodesWebClient
import moe.rgsekai.gitnodes.webview.UrlRouter
import moe.rgsekai.gitnodes.webview.WebViewConfigurator
import java.util.Calendar
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class ScreenMode { HOME, INBOX, WEB }
    private enum class NotifFilter { ALL, WORKFLOWS, INBOX, RELEASES }

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: ConfigStore
    private lateinit var notificationRepository: NotificationRepository
    private lateinit var favoritesAdapter: FavoritesAdapter
    private lateinit var notificationAdapter: NotificationAdapter

    private var webView: WebView? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentMode: ScreenMode = ScreenMode.HOME
    private var currentNotifFilter: NotifFilter = NotifFilter.ALL
    private var cachedNotifications: List<NotificationItem> = emptyList()
    private var webViewInitializedUrl: Boolean = false
    private var suppressBottomNavCallback: Boolean = false

    private var isUnlocked = false
    private var awaitingExternalResult = false
    private var lastFailedUrl: String? = null

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (currentMode == ScreenMode.INBOX &&
                configStore.isNotificationsMasterEnabled &&
                configStore.isLiveWorkflowsEnabled &&
                configStore.isLivePollingEnabled
            ) {
                refreshNotificationCenter(showSpinner = false)
                pollHandler.postDelayed(this, LIVE_POLL_INTERVAL_MS)
            }
        }
    }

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
            val config = configStore.getConfig()
            if (!config.isConfigured()) {
                launchSetup()
                return@registerForActivityResult
            }
            syncDesktopChip()
            syncNotificationToggles()
            refreshFavoritesList()
            webView?.let { wv ->
                WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode)
                if (result.resultCode == RESULT_OK && webViewInitializedUrl) {
                    wv.reload()
                }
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

        notificationRepository = NotificationRepository(this, configStore)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        setupBackNavigation()

        if (!initializeWebView(savedInstanceState)) {
            showWebViewMissing()
            return
        }

        setupSwipeRefresh()
        setupCustomHome()
        setupNotificationCenter()
        setupBottomNavigation()
        setupOfflineView()
        requestNotificationPermissionIfNeeded()

        val incomingUri = extractIntentUri(intent)
        if (incomingUri != null) {
            openUriInWebView(incomingUri)
        } else {
            switchMode(ScreenMode.HOME, updateNavSelection = true)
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
        if (currentMode == ScreenMode.INBOX) {
            startLivePollingIfEnabled()
        }
    }

    override fun onPause() {
        super.onPause()
        stopLivePolling()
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
            openUriInWebView(uri)
        } else {
            UrlRouter.openExternal(this, uri, configStore.isExternalCustomTab)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView?.saveState(outState)
    }

    override fun onDestroy() {
        stopLivePolling()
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
                if (currentMode == ScreenMode.WEB) {
                    val wv = webView
                    if (wv != null && wv.canGoBack()) {
                        hideOfflineView()
                        wv.goBack()
                        return
                    }
                    switchMode(ScreenMode.HOME, updateNavSelection = true)
                    return
                }
                if (currentMode == ScreenMode.INBOX) {
                    switchMode(ScreenMode.HOME, updateNavSelection = true)
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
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
                if (currentMode == ScreenMode.WEB) {
                    binding.progressBar.visibility = View.VISIBLE
                }
            },
            onPageFinished = {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
            },
            onMainFrameError = {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                if (currentMode == ScreenMode.WEB) {
                    showOfflineView()
                }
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
            webViewInitializedUrl = !wv.url.isNullOrBlank()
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
                configStore.getConfig().baseUri()?.let {
                    webViewInitializedUrl = true
                    wv?.loadUrl(it.toString())
                }
                binding.swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun setupCustomHome() {
        val home = binding.customHomeView
        syncDesktopChip()
        updateGreeting()

        home.homeDrawerButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showWebNavigationDrawerSheet()
        }

        home.homeDesktopChip.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            toggleDesktopMode()
        }

        home.homeSearchButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showSearchDialog()
        }

        home.homeInboxButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            switchMode(ScreenMode.INBOX, updateNavSelection = true)
        }

        home.homeQuickAddButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showQuickCreateDialog()
        }

        val submitAiPrompt: () -> Unit = {
            val prompt = home.homeAiPromptInput.text?.toString().orEmpty().trim()
            configStore.getConfig().buildCopilotUri(prompt)?.let { uri ->
                home.homeAiPromptInput.setText("")
                openUriInWebView(uri)
            }
        }

        home.homeAiSendButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            submitAiPrompt()
        }

        home.homeAiChatChip.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            submitAiPrompt()
        }

        home.homeAiAttachButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showQuickCreateDialog()
        }

        home.homeAiPromptInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitAiPrompt()
                true
            } else {
                false
            }
        }

        val openWorkPath: (View, String) -> Unit = { view, path ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.getConfig().buildPathUri(path)?.let { openUriInWebView(it) }
        }

        home.btnAllRepositories.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.repos)
        }
        home.rowWorkIssues.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.issues)
        }
        home.rowWorkPrs.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.pullRequests)
        }
        home.rowWorkDiscussions.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.discussions)
        }
        home.rowWorkOrgs.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.organizations)
        }
        home.rowWorkProjects.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.projects)
        }
        home.rowWorkStarred.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.starred)
        }
        home.rowWorkGists.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.gists)
        }
        home.rowWorkExplore.setOnClickListener {
            openWorkPath(it, configStore.getConfig().navPaths.explore)
        }

        favoritesAdapter = FavoritesAdapter(
            onRepoClick = { slug ->
                configStore.getConfig().buildRepoUri(slug)?.let { openUriInWebView(it) }
            },
            onRemoveClick = { slug ->
                configStore.favoriteRepos = configStore.favoriteRepos.filterNot { it == slug }
                refreshFavoritesList()
            }
        )

        home.favoritesRecycler.layoutManager = LinearLayoutManager(this)
        home.favoritesRecycler.adapter = favoritesAdapter
        home.addFavoriteButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showAddFavoriteDialog()
        }

        refreshFavoritesList()
    }

    private fun updateGreeting() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val resId = when {
            hour < 12 -> R.string.home_greeting_morning
            hour < 18 -> R.string.home_greeting_afternoon
            else -> R.string.home_greeting_evening
        }
        binding.customHomeView.homeGreetingText.setText(resId)
    }

    private fun showWebNavigationDrawerSheet() {
        val dialog = BottomSheetDialog(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val config = configStore.getConfig()

        fun addDrawerItem(label: String, action: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                textSize = 16f
                val vPad = (12 * resources.displayMetrics.density).toInt()
                val hPad = (8 * resources.displayMetrics.density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
                setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    dialog.dismiss()
                    action()
                }
            }
            container.addView(tv)
        }

        addDrawerItem(getString(R.string.nav_home)) {
            switchMode(ScreenMode.HOME, updateNavSelection = true)
        }
        addDrawerItem(getString(R.string.home_quick_open_web_home)) {
            config.baseUri()?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_issues)) {
            config.buildPathUri(config.navPaths.issues)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_prs)) {
            config.buildPathUri(config.navPaths.pullRequests)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_all_repositories)) {
            config.buildPathUri(config.navPaths.repos)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_projects)) {
            config.buildPathUri(config.navPaths.projects)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_discussions)) {
            config.buildPathUri(config.navPaths.discussions)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_orgs)) {
            config.buildPathUri(config.navPaths.organizations)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_codespaces)) {
            config.buildPathUri(config.navPaths.codespaces)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_copilot)) {
            config.buildPathUri(config.navPaths.copilot)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_explore)) {
            config.buildPathUri(config.navPaths.explore)?.let { openUriInWebView(it) }
        }
        addDrawerItem(getString(R.string.home_work_new_repo)) {
            config.buildPathUri(config.navPaths.newRepo)?.let { openUriInWebView(it) }
        }

        dialog.setContentView(container)
        dialog.show()
    }

    private fun refreshFavoritesList() {
        val favs = configStore.favoriteRepos
        favoritesAdapter.submitList(favs)
        binding.customHomeView.favoritesEmptyText.visibility =
            if (favs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun syncDesktopChip() {
        val enabled = configStore.isDesktopMode
        binding.customHomeView.homeDesktopChip.isChecked = enabled
        binding.customHomeView.homeDesktopChip.text = getString(
            if (enabled) R.string.home_desktop_on else R.string.home_desktop_off
        )
    }

    private fun toggleDesktopMode() {
        val nextMode = !configStore.isDesktopMode
        configStore.isDesktopMode = nextMode
        syncDesktopChip()
        webView?.let { wv ->
            WebViewConfigurator.applyUserAgent(this, wv.settings, nextMode)
            if (webViewInitializedUrl) {
                wv.reload()
            }
        }
    }

    private fun setupNotificationCenter() {
        val nc = binding.notificationCenterView

        notificationAdapter = NotificationAdapter { item ->
            val target = item.targetUri
            if (target != null) {
                openUriInWebView(target)
            }
        }
        nc.notificationsRecycler.layoutManager = LinearLayoutManager(this)
        nc.notificationsRecycler.adapter = notificationAdapter

        nc.notifSwipeRefresh.setOnRefreshListener {
            refreshNotificationCenter(showSpinner = true)
        }
        nc.notifRefreshButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            refreshNotificationCenter(showSpinner = true)
        }
        nc.notifConfigureButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showNotificationConfigDialog()
        }

        syncNotificationToggles()

        nc.toggleMasterAlerts.setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.isNotificationsMasterEnabled = isChecked
            syncNotificationToggles()
            refreshNotificationCenter(showSpinner = true)
        }
        nc.toggleLiveWorkflows.setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.isLiveWorkflowsEnabled = isChecked
            refreshNotificationCenter(showSpinner = true)
            if (isChecked) startLivePollingIfEnabled() else stopLivePolling()
        }
        nc.toggleOtherAlerts.setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.isOtherNotificationsEnabled = isChecked
            refreshNotificationCenter(showSpinner = true)
        }
        nc.toggleReleases.setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.isReleaseAlertsEnabled = isChecked
            refreshNotificationCenter(showSpinner = true)
        }
        nc.toggleLivePoll.setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.isLivePollingEnabled = isChecked
            if (isChecked) startLivePollingIfEnabled() else stopLivePolling()
        }

        nc.notifFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.filterAll
            currentNotifFilter = when (checkedId) {
                R.id.filterWorkflows -> NotifFilter.WORKFLOWS
                R.id.filterInbox -> NotifFilter.INBOX
                R.id.filterReleases -> NotifFilter.RELEASES
                else -> NotifFilter.ALL
            }
            applyNotificationFilter()
        }
    }

    private fun syncNotificationToggles() {
        val nc = binding.notificationCenterView
        val master = configStore.isNotificationsMasterEnabled
        nc.toggleMasterAlerts.isChecked = master
        nc.toggleLiveWorkflows.isChecked = configStore.isLiveWorkflowsEnabled
        nc.toggleOtherAlerts.isChecked = configStore.isOtherNotificationsEnabled
        nc.toggleReleases.isChecked = configStore.isReleaseAlertsEnabled
        nc.toggleLivePoll.isChecked = configStore.isLivePollingEnabled

        nc.toggleLiveWorkflows.isEnabled = master
        nc.toggleOtherAlerts.isEnabled = master
        nc.toggleReleases.isEnabled = master
        nc.toggleLivePoll.isEnabled = master
    }

    private fun refreshNotificationCenter(showSpinner: Boolean) {
        val nc = binding.notificationCenterView
        if (showSpinner) {
            nc.notifSwipeRefresh.isRefreshing = true
        }
        notificationRepository.fetchAll { result ->
            nc.notifSwipeRefresh.isRefreshing = false
            cachedNotifications = result.items
            applyNotificationFilter(apiConfigured = result.apiConfigured)
        }
    }

    private fun applyNotificationFilter(apiConfigured: Boolean = configStore.getConfig().apiHost.isNotBlank()) {
        val nc = binding.notificationCenterView
        val filtered = when (currentNotifFilter) {
            NotifFilter.ALL -> cachedNotifications
            NotifFilter.WORKFLOWS -> cachedNotifications.filter { it.category == NotificationCategory.WORKFLOW }
            NotifFilter.INBOX -> cachedNotifications.filter {
                it.category == NotificationCategory.INBOX || it.category == NotificationCategory.EVENT
            }
            NotifFilter.RELEASES -> cachedNotifications.filter { it.category == NotificationCategory.RELEASE }
        }
        notificationAdapter.submitList(filtered)

        if (filtered.isEmpty()) {
            nc.notifEmptyText.visibility = View.VISIBLE
            nc.notifEmptyText.text = when {
                !configStore.isNotificationsMasterEnabled -> getString(R.string.notif_empty_disabled)
                !apiConfigured -> getString(R.string.notif_empty_unconfigured)
                else -> getString(R.string.notif_empty_none)
            }
        } else {
            nc.notifEmptyText.visibility = View.GONE
        }
    }

    private fun startLivePollingIfEnabled() {
        stopLivePolling()
        if (currentMode == ScreenMode.INBOX &&
            configStore.isNotificationsMasterEnabled &&
            configStore.isLiveWorkflowsEnabled &&
            configStore.isLivePollingEnabled
        ) {
            pollHandler.postDelayed(pollRunnable, LIVE_POLL_INTERVAL_MS)
        }
    }

    private fun stopLivePolling() {
        pollHandler.removeCallbacks(pollRunnable)
    }

    private fun setupBottomNavigation() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            if (suppressBottomNavCallback) return@setOnItemSelectedListener true
            binding.bottomNav.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

            when (item.itemId) {
                R.id.nav_home -> {
                    switchMode(ScreenMode.HOME, updateNavSelection = false)
                    true
                }
                R.id.nav_inbox -> {
                    switchMode(ScreenMode.INBOX, updateNavSelection = false)
                    true
                }
                R.id.nav_explore -> {
                    switchMode(ScreenMode.WEB, updateNavSelection = false)
                    if (!webViewInitializedUrl) {
                        val config = configStore.getConfig()
                        val uri = config.buildPathUri(config.navPaths.explore) ?: config.baseUri()
                        if (uri != null) {
                            webViewInitializedUrl = true
                            webView?.loadUrl(uri.toString())
                        }
                    }
                    true
                }
                R.id.nav_menu -> {
                    showMenuSheet()
                    false
                }
                else -> false
            }
        }
    }

    private fun switchMode(mode: ScreenMode, updateNavSelection: Boolean) {
        currentMode = mode
        binding.customHomeView.root.visibility = if (mode == ScreenMode.HOME) View.VISIBLE else View.GONE
        binding.notificationCenterView.root.visibility = if (mode == ScreenMode.INBOX) View.VISIBLE else View.GONE
        binding.swipeRefresh.visibility = if (mode == ScreenMode.WEB) View.VISIBLE else View.GONE

        if (mode != ScreenMode.WEB) {
            binding.progressBar.visibility = View.GONE
            binding.offlineView.root.visibility = View.GONE
        }

        if (mode == ScreenMode.INBOX) {
            refreshNotificationCenter(showSpinner = cachedNotifications.isEmpty())
            startLivePollingIfEnabled()
        } else {
            stopLivePolling()
        }

        if (updateNavSelection) {
            val targetId = when (mode) {
                ScreenMode.HOME -> R.id.nav_home
                ScreenMode.INBOX -> R.id.nav_inbox
                ScreenMode.WEB -> R.id.nav_explore
            }
            if (binding.bottomNav.selectedItemId != targetId) {
                suppressBottomNavCallback = true
                binding.bottomNav.selectedItemId = targetId
                suppressBottomNavCallback = false
            }
        }
    }

    private fun openUriInWebView(uri: Uri) {
        hideOfflineView()
        webViewInitializedUrl = true
        switchMode(ScreenMode.WEB, updateNavSelection = true)
        webView?.loadUrl(uri.toString())
    }

    private fun showSearchDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.home_search_hint)
            setSingleLine(true)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.home_search_hint)
            .setView(container)
            .setPositiveButton(android.R.string.search_go) { _, _ ->
                val query = input.text?.toString().orEmpty()
                configStore.getConfig().buildSearchUri(query)?.let { openUriInWebView(it) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showQuickCreateDialog() {
        val config = configStore.getConfig()
        val options = arrayOf(
            getString(R.string.home_quick_new_issue),
            getString(R.string.home_quick_open_web_home),
            getString(R.string.home_add_favorite_title)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.home_quick_create_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> config.buildPathUri(config.navPaths.newIssue)?.let { openUriInWebView(it) }
                    1 -> config.baseUri()?.let { openUriInWebView(it) }
                    2 -> showAddFavoriteDialog()
                }
            }
            .show()
    }

    private fun showAddFavoriteDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.home_add_favorite_hint)
            setSingleLine(true)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.home_add_favorite_title)
            .setView(container)
            .setPositiveButton(R.string.add) { _, _ ->
                val slug = ConfigStore.sanitizeRepoSlug(input.text?.toString())
                if (slug.isNullOrBlank()) {
                    Toast.makeText(this, R.string.setup_invalid_slug, Toast.LENGTH_SHORT).show()
                } else {
                    configStore.favoriteRepos = (configStore.favoriteRepos + slug).distinct()
                    refreshFavoritesList()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showNotificationConfigDialog() {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val watchedInput = EditText(this).apply {
            hint = getString(R.string.notif_watched_repos_hint)
            setText(configStore.watchedRepos.joinToString(", "))
        }
        val tokenInput = EditText(this).apply {
            hint = getString(R.string.notif_api_token_hint)
            setText(configStore.apiToken)
            setSingleLine(true)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(watchedInput)
            addView(tokenInput)
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notif_config_title)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                val repos = watchedInput.text?.toString().orEmpty()
                    .split(",")
                    .mapNotNull { ConfigStore.sanitizeRepoSlug(it)?.takeIf { s -> s.isNotEmpty() } }
                configStore.watchedRepos = repos
                configStore.apiToken = tokenInput.text?.toString().orEmpty()
                refreshNotificationCenter(showSpinner = true)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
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
        if (currentMode == ScreenMode.WEB) {
            binding.offlineView.root.visibility = View.VISIBLE
            binding.swipeRefresh.visibility = View.INVISIBLE
        }
    }

    private fun hideOfflineView() {
        binding.offlineView.root.visibility = View.GONE
        if (currentMode == ScreenMode.WEB) {
            binding.swipeRefresh.visibility = View.VISIBLE
        }
    }

    private fun showWebViewMissing() {
        binding.progressBar.visibility = View.GONE
        binding.swipeRefresh.visibility = View.GONE
        binding.customHomeView.root.visibility = View.GONE
        binding.notificationCenterView.root.visibility = View.GONE
        binding.bottomNav.visibility = View.GONE
        binding.bottomNavDivider.visibility = View.GONE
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
        binding.bottomNavDivider.visibility = View.GONE
    }

    private fun exitFullscreen() {
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        binding.fullscreenContainer.visibility = View.GONE
        binding.bottomNav.visibility = View.VISIBLE
        binding.bottomNavDivider.visibility = View.VISIBLE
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
                setOnClickListener { view ->
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    dialog.dismiss()
                    action()
                }
            }
            container.addView(tv)
        }

        addMenuItem(getString(R.string.menu_open_profile)) {
            config.buildPathUri(config.navPaths.profile)?.let { openUriInWebView(it) }
        }
        addMenuItem(getString(R.string.home_quick_open_web_home)) {
            config.baseUri()?.let { openUriInWebView(it) }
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
            toggleDesktopMode()
        }
        addMenuItem(getString(R.string.menu_refresh)) {
            if (currentMode == ScreenMode.INBOX) {
                refreshNotificationCenter(showSpinner = true)
            } else {
                webView?.reload()
            }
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

    companion object {
        private const val LIVE_POLL_INTERVAL_MS = 20_000L
    }
}
