package moe.rgsekai.gitnodes.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.WebViewCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import moe.rgsekai.gitnodes.databinding.SheetMoreTabsBinding
import org.json.JSONArray
import org.json.JSONObject
import moe.rgsekai.gitnodes.tabs.BrowserTab
import moe.rgsekai.gitnodes.tabs.TabSwitcherAdapter
import moe.rgsekai.gitnodes.tabs.TabThumbAdapter
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityMainBinding
import moe.rgsekai.gitnodes.downloads.DownloadHandler
import moe.rgsekai.gitnodes.downloads.DownloadHistoryAdapter
import moe.rgsekai.gitnodes.downloads.DownloadHistoryItem
import moe.rgsekai.gitnodes.downloads.DownloadPhase
import moe.rgsekai.gitnodes.downloads.DownloadUiState
import moe.rgsekai.gitnodes.notifications.FavoritesAdapter
import moe.rgsekai.gitnodes.notifications.BackgroundNotificationWorker
import moe.rgsekai.gitnodes.notifications.NotificationAdapter
import moe.rgsekai.gitnodes.notifications.NotificationCategory
import moe.rgsekai.gitnodes.notifications.NotificationItem
import moe.rgsekai.gitnodes.notifications.NotificationRepository
import moe.rgsekai.gitnodes.notifications.NotificationStatus
import moe.rgsekai.gitnodes.notifications.WorkflowMonitorService
import moe.rgsekai.gitnodes.search.SearchScope
import moe.rgsekai.gitnodes.search.UniversalSearchAdapter
import moe.rgsekai.gitnodes.search.UniversalSearchItem
import moe.rgsekai.gitnodes.search.UniversalSearchRepository
import moe.rgsekai.gitnodes.security.BiometricGate
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.GitNodesChromeClient
import moe.rgsekai.gitnodes.webview.GitNodesWebClient
import moe.rgsekai.gitnodes.webview.ScriptInjector
import moe.rgsekai.gitnodes.webview.UrlRouter
import moe.rgsekai.gitnodes.webview.WebViewConfigurator
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class TabPage { HOME_WEB, QUICK, CENTER, PROFILE_WEB }
    private enum class NotifFilter { ALL, NEEDS_YOU, WORKFLOWS, ISSUES_PRS, RELEASES, OTHER }

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: ConfigStore
    private lateinit var notificationRepository: NotificationRepository
    private lateinit var universalSearchRepository: UniversalSearchRepository
    private lateinit var favoritesAdapter: FavoritesAdapter
    private lateinit var universalSearchAdapter: UniversalSearchAdapter
    private lateinit var downloadHistoryAdapter: DownloadHistoryAdapter
    private lateinit var notificationAdapter: NotificationAdapter
    private lateinit var tabSwitcherAdapter: TabSwitcherAdapter
    private lateinit var tabThumbAdapter: TabThumbAdapter

    private val browserTabs = mutableListOf<BrowserTab>()
    private var activeBrowserTab: BrowserTab? = null
    private var moreSheetDialog: BottomSheetDialog? = null
    private var moreSheetBinding: SheetMoreTabsBinding? = null
    private var topSystemInsetPx: Int = 0
    private val webView: WebView?
        get() = activeBrowserTab?.webView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentTab: TabPage = TabPage.HOME_WEB
    private var currentNotifFilter: NotifFilter = NotifFilter.ALL
    private var cachedNotifications: List<NotificationItem> = emptyList()
    private var isQuickSearchOpen = false
    private var currentSearchScope: SearchScope = SearchScope.ALL
    private val searchDebounceHandler = Handler(Looper.getMainLooper())
    private var pendingSearchRunnable: Runnable? = null

    private var isUnlocked = false
    private var awaitingExternalResult = false
    private var isWebDrawerOpen = false
    private var userForcedBarVisible = false
    private var pendingRestoreScrollY: Int = -1
    private var lastFailedUrl: String? = null
    private var lastBottomInsetPx: Int = 0
    private var lastForegroundPollMs: Long = 0L

    private val pollHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (configStore.isNotificationsMasterEnabled &&
                configStore.isLiveWorkflowsEnabled &&
                configStore.isLivePollingEnabled
            ) {
                refreshNotificationCenter(showSpinner = false)
                pollHandler.postDelayed(this, nextPollIntervalMs())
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

    private val notifSettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingExternalResult = false
            if (result.resultCode == RESULT_OK) {
                refreshNotificationCenter(showSpinner = true)
                startLivePollingIfEnabled()
            }
        }

    private val settingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            awaitingExternalResult = false
            val config = configStore.getConfig()
            if (!config.isConfigured()) {
                launchSetup()
                return@registerForActivityResult
            }
            refreshFavoritesList()
            applyTabBarStyle()
            browserTabs.forEach { tab ->
                tab.webView?.let { tabWv ->
                    ScriptInjector.syncOledDarkCss(this, tabWv, configStore.isOledDarkEnabled)
                }
            }
            webView?.let { wv ->
                WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode) { isOpen ->
                    handleWebDrawerState(isOpen)
                }
                if (result.resultCode == RESULT_OK) {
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
        universalSearchRepository = UniversalSearchRepository(configStore)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        setupBackNavigation()

        if (!initializeBrowserTabs(savedInstanceState)) {
            showWebViewMissing()
            return
        }

        setupSwipeRefresh()
        setupQuickHub()
        setupNotificationCenter()
        setupBottomNavigation()
        setupDownloadCard()
        applyTabBarStyle()
        setupOfflineView()
        requestNotificationPermissionIfNeeded()

        if (savedInstanceState == null) {
            val intentUri = extractIntentUri(intent)
            if (intentUri != null) {
                openUrlInNewTab(intentUri, selectHomeTab = true)
            } else {
                val restoredTab = when (configStore.lastSelectedTab) {
                    TabPage.QUICK.name -> TabPage.QUICK
                    TabPage.CENTER.name -> TabPage.CENTER
                    TabPage.PROFILE_WEB.name -> TabPage.PROFILE_WEB
                    else -> TabPage.HOME_WEB
                }
                if (restoredTab != TabPage.HOME_WEB) {
                    switchTab(restoredTab, updateNavSelection = true)
                }
                val tab = activeBrowserTab
                if (tab != null) {
                    tab.pendingRestoreScrollY = tab.scrollY
                    val targetUrl = tab.url.ifBlank {
                        config.baseUri()?.toString().orEmpty()
                    }
                    if (targetUrl.isNotBlank()) {
                        tab.webView?.loadUrl(targetUrl)
                    }
                }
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
        if (configStore.isNotificationsMasterEnabled &&
            configStore.isLiveWorkflowsEnabled &&
            configStore.isLivePollingEnabled
        ) {
            val now = System.currentTimeMillis()
            if (now - lastForegroundPollMs >= 20_000L) {
                lastForegroundPollMs = now
                pollHandler.postDelayed({ refreshNotificationCenter(showSpinner = false) }, 1500L)
            }
            startLivePollingIfEnabled()
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentWebTabState()
        persistBrowserTabs()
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
            openUriInWebView(uri, selectHomeTab = true)
        } else {
            UrlRouter.openExternal(this, uri, configStore.isExternalCustomTab)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView?.saveState(outState)
    }

    override fun onDestroy() {
        DownloadHandler.setListener(null)
        DownloadHandler.setHistoryListener(this, null)
        stopLivePolling()
        pendingSearchRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
        pendingSearchRunnable = null
        if (::universalSearchRepository.isInitialized) {
            universalSearchRepository.cancelPending()
        }
        browserTabs.forEach { tab ->
            tab.webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.setDownloadListener(null)
                wv.webChromeClient = null
                wv.destroy()
            }
            tab.webView = null
            tab.previewBitmap?.recycle()
            tab.previewBitmap = null
        }
        browserTabs.clear()
        activeBrowserTab = null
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
            topSystemInsetPx = bars.top
            lastBottomInsetPx = bars.bottom
            applyTabBarStyle()
            insets
        }
    }

    private fun applyTabBarStyle() {
        val density = resources.displayMetrics.density
        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (isDark && configStore.isOledDarkEnabled) {
            android.graphics.Color.BLACK
        } else {
            com.google.android.material.color.MaterialColors.getColor(
                binding.rootContainer,
                android.R.attr.colorBackground
            )
        }
        binding.rootContainer.setBackgroundColor(bgColor)
        binding.quickHubView.root.setBackgroundColor(bgColor)
        binding.notificationCenterView.root.setBackgroundColor(bgColor)
        binding.offlineView.root.setBackgroundColor(bgColor)
        binding.webviewMissingView.root.setBackgroundColor(bgColor)

        binding.orbitBottomBar.setStyle(
            configStore.navbarStyle,
            lastBottomInsetPx,
            configStore.isOledDarkEnabled
        )
        val revealLp = binding.tabBarRevealPill.layoutParams as? ConstraintLayout.LayoutParams
        if (revealLp != null) {
            revealLp.bottomMargin = (16 * density).toInt() + lastBottomInsetPx
            binding.tabBarRevealPill.layoutParams = revealLp
        }
        if (isDark && configStore.isOledDarkEnabled) {
            binding.tabBarRevealPill.setCardBackgroundColor(android.graphics.Color.rgb(16, 16, 16))
        }
        if (!configStore.isHideBarOnScroll || !binding.orbitBottomBar.isOverlayStyle()) {
            binding.orbitBottomBar.setBarHidden(false, animate = false)
        }
        val isOverlay = binding.orbitBottomBar.isOverlayStyle()

        val overlayBottomPad = if (isOverlay) ((86 * density).toInt() + lastBottomInsetPx) else 0
        binding.quickHubView.quickScrollView.setPadding(
            binding.quickHubView.quickScrollView.paddingLeft,
            binding.quickHubView.quickScrollView.paddingTop,
            binding.quickHubView.quickScrollView.paddingRight,
            overlayBottomPad
        )
        binding.notificationCenterView.notificationsRecycler.setPadding(
            binding.notificationCenterView.notificationsRecycler.paddingLeft,
            binding.notificationCenterView.notificationsRecycler.paddingTop,
            binding.notificationCenterView.notificationsRecycler.paddingRight,
            overlayBottomPad + (6 * density).toInt()
        )

        val targetBottomId = if (isOverlay) ConstraintLayout.LayoutParams.PARENT_ID else R.id.orbitBottomBar
        listOf(
            binding.swipeRefresh,
            binding.quickHubView.root,
            binding.notificationCenterView.root,
            binding.offlineView.root
        ).forEach { contentView ->
            val lp = contentView.layoutParams as ConstraintLayout.LayoutParams
            if (isOverlay && lp.bottomToBottom != ConstraintLayout.LayoutParams.PARENT_ID) {
                lp.bottomToTop = ConstraintLayout.LayoutParams.UNSET
                lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                contentView.layoutParams = lp
            } else if (!isOverlay && lp.bottomToTop != targetBottomId) {
                lp.bottomToBottom = ConstraintLayout.LayoutParams.UNSET
                lp.bottomToTop = targetBottomId
                contentView.layoutParams = lp
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customView != null) {
                    exitFullscreen()
                    return
                }
                if (currentTab == TabPage.QUICK) {
                    if (isQuickSearchOpen) {
                        closeQuickUniversalSearch()
                        return
                    }
                    switchTab(TabPage.HOME_WEB, updateNavSelection = true)
                    return
                }
                if (currentTab == TabPage.CENTER) {
                    switchTab(TabPage.HOME_WEB, updateNavSelection = true)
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

    private fun initializeBrowserTabs(savedInstanceState: Bundle?): Boolean {
        if (WebViewCompat.getCurrentWebViewPackage(this) == null) {
            return false
        }

        val config = configStore.getConfig()
        val defaultUrl = config.baseUri()?.toString().orEmpty()
        restoreBrowserTabsFromPrefs(defaultUrl)

        val activeTab = activeBrowserTab ?: return false
        val wv = createWebViewForTab(activeTab, savedInstanceState) ?: return false
        wv.visibility = View.VISIBLE
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createWebViewForTab(tab: BrowserTab, savedInstanceState: Bundle? = null): WebView? {
        val wv = try {
            WebView(this)
        } catch (_: Throwable) {
            return null
        }

        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )

        val config = configStore.getConfig()
        WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode) { isOpen ->
            handleWebDrawerState(isOpen)
        }

        wv.webViewClient = GitNodesWebClient(
            context = this,
            configStore = configStore,
            onPageStarted = { url ->
                if (tab == activeBrowserTab) {
                    lastFailedUrl = url
                    isWebDrawerOpen = false
                    binding.swipeRefresh.isEnabled = true
                    if (!configStore.isHideBarOnScroll) {
                        binding.orbitBottomBar.setBarHidden(false)
                    }
                    hideOfflineView()
                    if (currentTab == TabPage.HOME_WEB || currentTab == TabPage.PROFILE_WEB) {
                        binding.progressBar.visibility = View.VISIBLE
                    }
                }
            },
            onPageFinished = { url ->
                if (tab == activeBrowserTab) {
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                }
                if (!url.isNullOrBlank() && UrlRouter.isSafeWebUri(Uri.parse(url))) {
                    tab.url = url
                    if (tab == activeBrowserTab && currentTab == TabPage.HOME_WEB) {
                        configStore.lastHomeUrl = url
                    } else if (tab == activeBrowserTab && currentTab == TabPage.PROFILE_WEB) {
                        configStore.lastProfileUrl = url
                    }
                }
                val pageTitle = wv.title?.trim().orEmpty()
                if (pageTitle.isNotEmpty() && pageTitle != "about:blank") {
                    tab.title = pageTitle
                }
                val targetY = if (tab.pendingRestoreScrollY > 0) tab.pendingRestoreScrollY else pendingRestoreScrollY
                if (targetY > 0) {
                    tab.pendingRestoreScrollY = -1
                    pendingRestoreScrollY = -1
                    wv.postDelayed({ wv.scrollTo(0, targetY) }, 100L)
                } else {
                    tab.pendingRestoreScrollY = -1
                    pendingRestoreScrollY = -1
                }
                persistBrowserTabs()
            },
            onMainFrameError = {
                if (tab == activeBrowserTab) {
                    binding.progressBar.visibility = View.GONE
                    binding.swipeRefresh.isRefreshing = false
                    if (currentTab == TabPage.HOME_WEB || currentTab == TabPage.PROFILE_WEB) {
                        showOfflineView()
                    }
                }
            },
            onSslErrorBlocked = {
                Toast.makeText(this, R.string.ssl_error_blocked, Toast.LENGTH_LONG).show()
            },
            onDetectedUsername = { detected ->
                if (configStore.profileUsername != detected) {
                    configStore.profileUsername = detected
                    refreshNotificationCenter(showSpinner = false)
                }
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
            DownloadHandler.enqueueDownload(this, wv, url, userAgent, contentDisposition, mimeType)
        }

        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val extraUrl = hit.extra?.trim()
            val isLinkOrImage = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE ||
                hit.type == WebView.HitTestResult.IMAGE_TYPE
            if (isLinkOrImage && !extraUrl.isNullOrEmpty()) {
                val parsed = Uri.parse(extraUrl)
                if (UrlRouter.isSafeWebUri(parsed)) {
                    showWebContextMenu(parsed)
                    return@setOnLongClickListener true
                }
            }
            false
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
                    binding.swipeRefresh.isEnabled = !isWebDrawerOpen
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    isHorizontalDrag = true
                    binding.swipeRefresh.isEnabled = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (event.pointerCount > 1) {
                        isHorizontalDrag = true
                        binding.swipeRefresh.isEnabled = false
                    } else if (!isHorizontalDrag) {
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
                    binding.swipeRefresh.isEnabled = !isWebDrawerOpen
                }
            }
            false
        }

        wv.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
            tab.scrollY = scrollY
            if (tab == activeBrowserTab) {
                if (currentTab == TabPage.HOME_WEB) {
                    configStore.lastHomeScrollY = scrollY
                } else if (currentTab == TabPage.PROFILE_WEB) {
                    configStore.lastProfileScrollY = scrollY
                }
                handleScrollDelta(scrollY - oldScrollY, atTop = scrollY <= 0)
            }
        }

        if (savedInstanceState != null) {
            wv.restoreState(savedInstanceState)
        }

        binding.webViewContainer.addView(wv)
        tab.webView = wv
        pruneBackgroundWebViews()
        return wv
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefresh.setOnChildScrollUpCallback { _, _ ->
            isWebDrawerOpen || webView?.canScrollVertically(-1) == true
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

    // Tab 2: Quick Hub
    private fun setupQuickHub() {
        val quick = binding.quickHubView
        quick.quickScrollView.setOnScrollChangeListener(
            androidx.core.widget.NestedScrollView.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                handleScrollDelta(scrollY - oldScrollY, atTop = scrollY <= 0)
            }
        )

        quick.quickSearchButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (isQuickSearchOpen) {
                closeQuickUniversalSearch()
            } else {
                openQuickUniversalSearch()
            }
        }
        quick.quickSearchBarCard.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            openQuickUniversalSearch()
        }
        setupQuickUniversalSearch()

        val openQuickPath: (View, String) -> Unit = { view, path ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.getConfig().buildPathUri(path)?.let {
                openUriInWebView(it, selectHomeTab = true)
            }
        }

        quick.btnAllRepositories.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            configStore.getConfig().buildUserRepositoriesWebUri(configStore.profileUsername)?.let {
                openUriInWebView(it, selectHomeTab = true)
            }
        }
        quick.rowWorkIssues.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.issues)
        }
        quick.rowWorkPrs.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.pullRequests)
        }
        quick.rowWorkDiscussions.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.discussions)
        }
        quick.rowWorkOrgs.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.organizations)
        }
        quick.rowWorkProjects.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.projects)
        }
        quick.rowWorkStarred.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.starred)
        }
        quick.rowWorkGists.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.gists)
        }
        quick.rowWorkExplore.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.explore)
        }
        quick.rowWorkCopilot.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.copilot)
        }
        quick.rowWorkNewIssue.setOnClickListener {
            openQuickPath(it, configStore.getConfig().navPaths.newIssue)
        }

        favoritesAdapter = FavoritesAdapter(
            showRemoveButton = false,
            onRepoClick = { slug ->
                configStore.getConfig().buildRepoUri(slug)?.let {
                    openUriInWebView(it, selectHomeTab = true)
                }
            },
            onRepoLongClick = { slug ->
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.home_favorites)
                    .setMessage(slug)
                    .setPositiveButton(R.string.remove) { _, _ ->
                        configStore.favoriteRepos = configStore.favoriteRepos.filterNot { it == slug }
                        refreshFavoritesList()
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
        )
        quick.favoritesRecycler.layoutManager = LinearLayoutManager(this)
        quick.favoritesRecycler.itemAnimator = null
        quick.favoritesRecycler.adapter = favoritesAdapter
        quick.addFavoriteButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            showAddFavoriteDialog()
        }

        downloadHistoryAdapter = DownloadHistoryAdapter(
            onPauseResumeClick = { DownloadHandler.togglePauseResume(this) },
            onCancelActiveClick = { DownloadHandler.cancelActiveDownload(this) },
            onOpenClick = { item -> DownloadHandler.openHistoryItem(this, item) },
            onDeleteClick = { item -> DownloadHandler.deleteHistoryItem(this, item) },
            onRetryClick = { item -> DownloadHandler.retryHistoryItem(this, item) }
        )
        quick.downloadsHistoryRecycler.layoutManager = LinearLayoutManager(this)
        quick.downloadsHistoryRecycler.itemAnimator = null
        quick.downloadsHistoryRecycler.adapter = downloadHistoryAdapter
        quick.clearDownloadsButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            DownloadHandler.clearHistory(this)
        }
        DownloadHandler.setHistoryListener(this) { items ->
            renderDownloadHistory(items)
        }

        refreshFavoritesList()
    }

    private fun renderDownloadHistory(items: List<DownloadHistoryItem>) {
        val quick = binding.quickHubView
        val rows = items.map { item ->
            val available = item.phase == DownloadPhase.COMPLETED &&
                DownloadHandler.isUriAvailableOnDevice(this, item.savedUri)
            DownloadHistoryAdapter.UiRow(item = item, isAvailableOnDevice = available)
        }
        downloadHistoryAdapter.submitList(rows)
        quick.downloadsEmptyText.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        val hasClearableHistory = items.any {
            it.phase != DownloadPhase.DOWNLOADING && it.phase != DownloadPhase.PAUSED
        }
        quick.clearDownloadsButton.visibility = if (hasClearableHistory) View.VISIBLE else View.GONE
    }

    private fun refreshFavoritesList() {
        val favs = configStore.favoriteRepos
        favoritesAdapter.submitList(favs)
        binding.quickHubView.favoritesEmptyText.visibility =
            if (favs.isEmpty()) View.VISIBLE else View.GONE
    }

    // Tab 3: Notification Center
    private fun setupNotificationCenter() {
        val nc = binding.notificationCenterView

        notificationAdapter = NotificationAdapter(
            onItemClick = { item ->
                val target = item.targetUri
                if (target != null) {
                    openUriInWebView(target, selectHomeTab = true)
                }
            },
            onRerunClick = { item, runId ->
                notificationRepository.rerunWorkflowRun(item.repoSlug, runId) { ok ->
                    if (ok) {
                        Toast.makeText(this, R.string.center_rerun_started, Toast.LENGTH_SHORT).show()
                        refreshNotificationCenter(showSpinner = true)
                    } else {
                        Toast.makeText(this, R.string.center_rerun_failed_opening, Toast.LENGTH_SHORT).show()
                        item.targetUri?.let { openUriInWebView(it, selectHomeTab = true) }
                    }
                }
            },
            onDownloadArtifactsClick = { item, runId ->
                Toast.makeText(this, R.string.center_artifacts_loading, Toast.LENGTH_SHORT).show()
                notificationRepository.fetchWorkflowArtifacts(item.repoSlug, runId) { artifacts ->
                    if (artifacts.isEmpty()) {
                        Toast.makeText(this, R.string.center_artifacts_none, Toast.LENGTH_SHORT).show()
                        return@fetchWorkflowArtifacts
                    }
                    fun startArtifactDownload(artifact: moe.rgsekai.gitnodes.notifications.WorkflowArtifactItem) {
                        val token = if (artifact.requiresAuthHeader) configStore.apiToken else null
                        DownloadHandler.enqueueDownload(
                            context = this,
                            webView = webView,
                            url = artifact.downloadUrl,
                            userAgent = webView?.settings?.userAgentString,
                            contentDisposition = "attachment; filename=\"${artifact.name}\"",
                            mimeType = "application/zip",
                            authToken = token
                        )
                    }
                    if (artifacts.size == 1) {
                        startArtifactDownload(artifacts.first())
                    } else {
                        val labels = artifacts.map { art ->
                            if (art.sizeBytes > 0L) {
                                "${art.name} (${android.text.format.Formatter.formatShortFileSize(this, art.sizeBytes)})"
                            } else {
                                art.name
                            }
                        }.toTypedArray()
                        MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.center_artifacts_pick)
                            .setItems(labels) { _, idx ->
                                artifacts.getOrNull(idx)?.let { startArtifactDownload(it) }
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    }
                }
            },
            onViewDiffClick = { item ->
                val target = item.targetUri ?: return@NotificationAdapter
                val diffUri = if (item.category == NotificationCategory.PULL_REQUEST &&
                    target.lastPathSegment != "files"
                ) {
                    target.buildUpon().appendPath("files").build()
                } else {
                    target
                }
                openUriInWebView(diffUri, selectHomeTab = true)
            }
        )
        nc.notificationsRecycler.layoutManager = LinearLayoutManager(this)
        nc.notificationsRecycler.adapter = notificationAdapter
        androidx.recyclerview.widget.ItemTouchHelper(
            object : androidx.recyclerview.widget.ItemTouchHelper.SimpleCallback(
                0,
                androidx.recyclerview.widget.ItemTouchHelper.LEFT or androidx.recyclerview.widget.ItemTouchHelper.RIGHT
            ) {
                override fun onMove(
                    rv: RecyclerView,
                    vh: RecyclerView.ViewHolder,
                    target: RecyclerView.ViewHolder
                ): Boolean = false

                override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                    val pos = vh.bindingAdapterPosition
                    val swiped = notificationAdapter.currentList.getOrNull(pos) ?: return
                    cachedNotifications = cachedNotifications.filterNot { it.id == swiped.id }
                    applyNotificationFilter()
                    updateCenterTabBadge(cachedNotifications)
                    if (swiped.id.startsWith("inbox_")) {
                        notificationRepository.markInboxThreadAsRead(swiped.id) { ok ->
                            if (ok) {
                                Toast.makeText(this@MainActivity, R.string.notif_marked_read, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        ).attachToRecyclerView(nc.notificationsRecycler)
        nc.notificationsRecycler.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: androidx.recyclerview.widget.RecyclerView, dx: Int, dy: Int) {
                handleScrollDelta(dy, atTop = !rv.canScrollVertically(-1))
            }
        })

        nc.notifSwipeRefresh.setOnRefreshListener {
            refreshNotificationCenter(showSpinner = true)
        }
        nc.notifRefreshButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            refreshNotificationCenter(showSpinner = true)
        }
        nc.notifSettingsButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            awaitingExternalResult = true
            notifSettingsLauncher.launch(Intent(this, NotificationSettingsActivity::class.java))
        }

        nc.notifFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.filterAll
            currentNotifFilter = when (checkedId) {
                R.id.filterNeedsYou -> NotifFilter.NEEDS_YOU
                R.id.filterWorkflows -> NotifFilter.WORKFLOWS
                R.id.filterIssuesPrs -> NotifFilter.ISSUES_PRS
                R.id.filterReleases -> NotifFilter.RELEASES
                R.id.filterOther -> NotifFilter.OTHER
                else -> NotifFilter.ALL
            }
            applyNotificationFilter()
        }
    }

    private fun refreshNotificationCenter(showSpinner: Boolean) {
        val nc = binding.notificationCenterView
        if (showSpinner) {
            nc.notifSwipeRefresh.isRefreshing = true
        }
        notificationRepository.fetchAll(workflowsOnly = !showSpinner) { result ->
            nc.notifSwipeRefresh.isRefreshing = false
            if (result.items.isNotEmpty() || !result.rateLimited || cachedNotifications.isEmpty()) {
                cachedNotifications = result.items
            }
            applyNotificationFilter(
                apiConfigured = result.apiConfigured,
                rateLimited = result.rateLimited
            )
            updateCenterTabBadge(cachedNotifications)
            if (result.hasActiveWorkflows &&
                configStore.isNotificationsMasterEnabled &&
                configStore.isLiveWorkflowsEnabled &&
                configStore.isLivePollingEnabled
            ) {
                WorkflowMonitorService.start(this)
            }
        }
    }

    private fun updateCenterTabBadge(items: List<NotificationItem>) {
        val badgeCount = items.count {
            it.status == NotificationStatus.IN_PROGRESS ||
                it.status == NotificationStatus.QUEUED ||
                it.status == NotificationStatus.UNREAD
        }
        binding.orbitBottomBar.setCenterBadge(badgeCount)
    }

    private fun showWebContextMenu(uri: Uri) {
        val repoSlug = extractRepoSlugFromUri(uri)
        val isFav = repoSlug != null && configStore.favoriteRepos.contains(repoSlug)
        val options = mutableListOf(
            getString(R.string.context_open_new_tab),
            getString(R.string.context_copy_url),
            getString(R.string.share_chooser_title),
            getString(R.string.menu_open_browser)
        )
        if (repoSlug != null) {
            options.add(
                if (isFav) getString(R.string.repo_favorite_remove, repoSlug)
                else getString(R.string.repo_favorite_add, repoSlug)
            )
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(uri.toString())
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> openUrlInNewTab(uri, selectHomeTab = true)
                    1 -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("URL", uri.toString()))
                        Toast.makeText(this, R.string.context_url_copied, Toast.LENGTH_SHORT).show()
                    }
                    2 -> {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, uri.toString())
                        }
                        startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
                    }
                    3 -> UrlRouter.openExternal(this, uri, useCustomTab = true)
                    4 -> repoSlug?.let { toggleFavoriteRepo(it) }
                }
            }
            .show()
    }

    private fun applyNotificationFilter(
        apiConfigured: Boolean = configStore.getConfig().apiHost.isNotBlank(),
        rateLimited: Boolean = false
    ) {
        val nc = binding.notificationCenterView
        val filtered = when (currentNotifFilter) {
            NotifFilter.ALL -> cachedNotifications
            NotifFilter.NEEDS_YOU -> cachedNotifications.filter {
                it.status == NotificationStatus.UNREAD ||
                    it.status == NotificationStatus.IN_PROGRESS ||
                    it.status == NotificationStatus.QUEUED ||
                    it.status == NotificationStatus.FAILURE
            }
            NotifFilter.WORKFLOWS -> cachedNotifications.filter { it.category == NotificationCategory.WORKFLOW }
            NotifFilter.ISSUES_PRS -> cachedNotifications.filter {
                it.category == NotificationCategory.ISSUE || it.category == NotificationCategory.PULL_REQUEST
            }
            NotifFilter.RELEASES -> cachedNotifications.filter { it.category == NotificationCategory.RELEASE }
            NotifFilter.OTHER -> cachedNotifications.filter {
                it.category == NotificationCategory.COMMIT ||
                    it.category == NotificationCategory.INBOX ||
                    it.category == NotificationCategory.EVENT
            }
        }
        notificationAdapter.submitList(filtered)

        if (filtered.isEmpty()) {
            nc.notifEmptyText.visibility = View.VISIBLE
            val hasUserScope = configStore.watchedRepos.isNotEmpty() ||
                configStore.profileUsername.isNotBlank() ||
                configStore.hasApiToken()
            nc.notifEmptyText.text = when {
                !configStore.isNotificationsMasterEnabled -> getString(R.string.notif_empty_disabled)
                !apiConfigured -> getString(R.string.notif_empty_unconfigured)
                rateLimited -> getString(R.string.notif_empty_rate_limited)
                !hasUserScope -> getString(R.string.notif_empty_no_account)
                else -> getString(R.string.notif_empty_none)
            }
        } else {
            nc.notifEmptyText.visibility = View.GONE
        }
    }

    private fun startLivePollingIfEnabled() {
        stopLivePolling()
        if (configStore.isNotificationsMasterEnabled &&
            configStore.isLiveWorkflowsEnabled &&
            configStore.isLivePollingEnabled
        ) {
            pollHandler.postDelayed(pollRunnable, nextPollIntervalMs())
        }
    }

    private fun nextPollIntervalMs(): Long {
        val authenticated = configStore.hasApiToken()
        return when {
            currentTab == TabPage.CENTER && authenticated -> LIVE_POLL_INTERVAL_MS
            currentTab == TabPage.CENTER -> UNAUTH_LIVE_POLL_INTERVAL_MS
            authenticated -> BACKGROUND_TAB_POLL_MS
            else -> UNAUTH_BACKGROUND_POLL_INTERVAL_MS
        }
    }

    private fun stopLivePolling() {
        pollHandler.removeCallbacks(pollRunnable)
    }

    // 5-Tab Bottom Navigation
    private fun setupBottomNavigation() {
        binding.orbitBottomBar.setOnBarHiddenChangedListener { hidden ->
            updateTabBarRevealPill(hidden)
        }
        binding.tabBarRevealPill.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            userForcedBarVisible = true
            binding.orbitBottomBar.setBarHidden(false, animate = true)
        }
        binding.orbitBottomBar.setOnTabSelectedListener { itemId ->
            val config = configStore.getConfig()
            saveCurrentWebTabState()
            when (itemId) {
                R.id.nav_home -> {
                    val wasHome = currentTab == TabPage.HOME_WEB
                    switchTab(TabPage.HOME_WEB, updateNavSelection = false)
                    val homeTab = browserTabs.firstOrNull { it.id != PROFILE_TAB_ID } ?: browserTabs.firstOrNull()
                    if (!wasHome && homeTab != null) {
                        switchToBrowserTab(homeTab)
                    } else if (wasHome) {
                        config.baseUri()?.let { uri ->
                            hideOfflineView()
                            pendingRestoreScrollY = 0
                            webView?.loadUrl(uri.toString())
                        }
                    }
                    true
                }
                R.id.nav_quick -> {
                    switchTab(TabPage.QUICK, updateNavSelection = false)
                    true
                }
                R.id.nav_center -> {
                    switchTab(TabPage.CENTER, updateNavSelection = false)
                    true
                }
                R.id.nav_profile -> {
                    val wasProfile = currentTab == TabPage.PROFILE_WEB
                    switchTab(TabPage.PROFILE_WEB, updateNavSelection = false)
                    val existingProfileTab = browserTabs.firstOrNull { it.id == PROFILE_TAB_ID }
                    if (!wasProfile && existingProfileTab != null && existingProfileTab.webView != null) {
                        hideOfflineView()
                        switchToBrowserTab(existingProfileTab)
                    } else {
                        val savedProfileUri = if (!wasProfile) parseSafeUrl(configStore.lastProfileUrl) else null
                        val targetUri = savedProfileUri ?: configStore.profileUsername.takeIf { it.isNotBlank() }?.let {
                            config.buildProfileUri(it)
                        }
                        if (targetUri != null) {
                            val profileTab = existingProfileTab ?: BrowserTab(
                                id = PROFILE_TAB_ID,
                                url = targetUri.toString(),
                                title = getString(R.string.nav_profile),
                                scrollY = if (!wasProfile) configStore.lastProfileScrollY else 0
                            ).also { browserTabs.add(it) }
                            val needsLoad = profileTab.webView == null || wasProfile
                            switchToBrowserTab(profileTab)
                            if (needsLoad) {
                                hideOfflineView()
                                profileTab.pendingRestoreScrollY = if (!wasProfile) configStore.lastProfileScrollY else 0
                                profileTab.webView?.loadUrl(targetUri.toString())
                            }
                        } else {
                            val wv = webView
                            if (wv != null) {
                                wv.evaluateJavascript(
                                    "(function(){var m=document.querySelector('meta[name=\"user-login\"]');return m?m.getAttribute('content')||'':'';})()"
                                ) { raw ->
                                    val detected = raw?.trim()?.removeSurrounding("\"")?.trim().orEmpty()
                                    if (detected.isNotEmpty() && detected != "null") {
                                        configStore.profileUsername = detected
                                        config.buildProfileUri(detected)?.let { uri ->
                                            val profileTab = existingProfileTab ?: BrowserTab(
                                                id = PROFILE_TAB_ID,
                                                url = uri.toString(),
                                                title = getString(R.string.nav_profile)
                                            ).also { browserTabs.add(it) }
                                            switchToBrowserTab(profileTab)
                                            hideOfflineView()
                                            profileTab.pendingRestoreScrollY = 0
                                            profileTab.webView?.loadUrl(uri.toString())
                                        }
                                    } else {
                                        showSetUsernameDialog()
                                    }
                                }
                            } else {
                                showSetUsernameDialog()
                            }
                        }
                    }
                    true
                }
                R.id.nav_settings -> {
                    showMoreActionSheet()
                    false
                }
                else -> false
            }
        }
    }

    private fun updateTabBarRevealPill(hidden: Boolean) {
        val shouldShow = hidden && customView == null
        binding.tabBarRevealPill.visibility = if (shouldShow) View.VISIBLE else View.GONE
    }

    private fun handleWebDrawerState(isOpen: Boolean) {
        isWebDrawerOpen = isOpen
        binding.swipeRefresh.isEnabled = !isOpen
        if (isOpen) {
            userForcedBarVisible = false
            binding.swipeRefresh.isRefreshing = false
        }
        if (binding.orbitBottomBar.isOverlayStyle()) {
            binding.orbitBottomBar.setBarHidden(isOpen)
        }
    }

    private fun handleScrollDelta(dy: Int, atTop: Boolean) {
        val thresholdPx = (6 * resources.displayMetrics.density).toInt()
        if (isWebDrawerOpen) {
            if (userForcedBarVisible && dy > thresholdPx && binding.orbitBottomBar.isOverlayStyle()) {
                userForcedBarVisible = false
                binding.orbitBottomBar.setBarHidden(true)
            }
            return
        }
        if (!configStore.isHideBarOnScroll || !binding.orbitBottomBar.isOverlayStyle()) {
            binding.orbitBottomBar.setBarHidden(false)
            return
        }
        if (atTop) {
            userForcedBarVisible = false
            binding.orbitBottomBar.setBarHidden(false)
            return
        }
        if (dy > thresholdPx) {
            userForcedBarVisible = false
            binding.orbitBottomBar.setBarHidden(true)
        } else if (dy < -thresholdPx) {
            binding.orbitBottomBar.setBarHidden(false)
        }
    }

    private fun saveCurrentWebTabState() {
        val wv = webView ?: return
        val currentUrl = wv.url?.trim().orEmpty()
        if (currentUrl.isNotEmpty() && UrlRouter.isSafeWebUri(Uri.parse(currentUrl))) {
            if (currentTab == TabPage.HOME_WEB) {
                configStore.lastHomeUrl = currentUrl
                configStore.lastHomeScrollY = wv.scrollY
            } else if (currentTab == TabPage.PROFILE_WEB) {
                configStore.lastProfileUrl = currentUrl
                configStore.lastProfileScrollY = wv.scrollY
            }
        }
    }

    private fun parseSafeUrl(raw: String): Uri? {
        if (raw.isBlank()) return null
        val parsed = Uri.parse(raw)
        return if (UrlRouter.isSafeWebUri(parsed)) parsed else null
    }

    private fun switchTab(tab: TabPage, updateNavSelection: Boolean) {
        currentTab = tab
        configStore.lastSelectedTab = tab.name
        isWebDrawerOpen = false
        binding.orbitBottomBar.setBarHidden(false)
        val isWebTab = tab == TabPage.HOME_WEB || tab == TabPage.PROFILE_WEB
        binding.swipeRefresh.visibility = if (isWebTab) View.VISIBLE else View.GONE
        binding.quickHubView.root.visibility = if (tab == TabPage.QUICK) View.VISIBLE else View.GONE
        binding.notificationCenterView.root.visibility = if (tab == TabPage.CENTER) View.VISIBLE else View.GONE

        if (tab != TabPage.QUICK && isQuickSearchOpen) {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(binding.quickHubView.quickUniversalSearchInput.windowToken, 0)
        }

        if (!isWebTab) {
            binding.progressBar.visibility = View.GONE
            binding.offlineView.root.visibility = View.GONE
        }

        if (tab == TabPage.CENTER) {
            refreshNotificationCenter(showSpinner = cachedNotifications.isEmpty())
            startLivePollingIfEnabled()
        } else {
            if (tab == TabPage.QUICK && ::downloadHistoryAdapter.isInitialized) {
                renderDownloadHistory(DownloadHandler.getCombinedDownloadItems(this))
            }
            startLivePollingIfEnabled()
        }

        if (updateNavSelection) {
            val targetId = when (tab) {
                TabPage.HOME_WEB -> R.id.nav_home
                TabPage.QUICK -> R.id.nav_quick
                TabPage.CENTER -> R.id.nav_center
                TabPage.PROFILE_WEB -> R.id.nav_profile
            }
            binding.orbitBottomBar.selectTab(targetId)
        }
    }

    private fun openUriInWebView(uri: Uri, selectHomeTab: Boolean) {
        hideOfflineView()
        switchTab(TabPage.HOME_WEB, updateNavSelection = selectHomeTab)
        webView?.loadUrl(uri.toString())
    }

    private fun setupQuickUniversalSearch() {
        val quick = binding.quickHubView
        universalSearchAdapter = UniversalSearchAdapter(
            onItemClick = { item -> handleUniversalSearchItemClick(item) },
            onPinRepoClick = { slug -> pinRepoToFavorites(slug) }
        )
        quick.quickSearchRecycler.layoutManager = LinearLayoutManager(this)
        quick.quickSearchRecycler.itemAnimator = null
        quick.quickSearchRecycler.adapter = universalSearchAdapter

        quick.quickSearchCloseButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            closeQuickUniversalSearch()
        }
        quick.quickSearchClearButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            quick.quickUniversalSearchInput.setText("")
            quick.quickUniversalSearchInput.requestFocus()
        }

        quick.quickSearchScopeGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.chipSearchAll
            currentSearchScope = when (checkedId) {
                R.id.chipSearchRepos -> SearchScope.REPOS
                R.id.chipSearchPeople -> SearchScope.PEOPLE
                else -> SearchScope.ALL
            }
            scheduleUniversalSearch(immediate = true)
        }

        quick.quickUniversalSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString().orEmpty()
                quick.quickSearchClearButton.visibility =
                    if (query.isNotEmpty()) View.VISIBLE else View.GONE
                scheduleUniversalSearch(immediate = false)
            }
        })

        quick.quickUniversalSearchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO) {
                val query = quick.quickUniversalSearchInput.text?.toString().orEmpty().trim()
                val direct = universalSearchRepository.resolveDirectTarget(query)
                if (direct != null) {
                    handleUniversalSearchItemClick(direct)
                } else {
                    scheduleUniversalSearch(immediate = true)
                }
                true
            } else {
                false
            }
        }
    }

    private fun openQuickUniversalSearch() {
        val quick = binding.quickHubView
        isQuickSearchOpen = true
        quick.quickScrollView.visibility = View.GONE
        quick.quickSearchPanel.visibility = View.VISIBLE
        quick.quickUniversalSearchInput.requestFocus()
        quick.quickUniversalSearchInput.post {
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(quick.quickUniversalSearchInput, InputMethodManager.SHOW_IMPLICIT)
        }
        if (quick.quickUniversalSearchInput.text.isNullOrBlank()) {
            quick.quickSearchProgress.visibility = View.GONE
            quick.quickSearchStatusText.text = getString(R.string.quick_search_empty_prompt)
            quick.quickSearchStatusText.visibility = View.VISIBLE
            universalSearchAdapter.submitList(emptyList())
        }
    }

    private fun closeQuickUniversalSearch() {
        val quick = binding.quickHubView
        isQuickSearchOpen = false
        pendingSearchRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
        pendingSearchRunnable = null
        universalSearchRepository.cancelPending()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(quick.quickUniversalSearchInput.windowToken, 0)
        quick.quickUniversalSearchInput.clearFocus()
        quick.quickSearchPanel.visibility = View.GONE
        quick.quickScrollView.visibility = View.VISIBLE
    }

    private fun scheduleUniversalSearch(immediate: Boolean) {
        pendingSearchRunnable?.let { searchDebounceHandler.removeCallbacks(it) }
        val quick = binding.quickHubView
        val query = quick.quickUniversalSearchInput.text?.toString().orEmpty().trim()

        if (query.isEmpty()) {
            universalSearchRepository.cancelPending()
            quick.quickSearchProgress.visibility = View.GONE
            quick.quickSearchStatusText.text = getString(R.string.quick_search_empty_prompt)
            quick.quickSearchStatusText.visibility = View.VISIBLE
            universalSearchAdapter.submitList(emptyList())
            return
        }

        // Show direct URL/slug match immediately while API search debounces
        val direct = universalSearchRepository.resolveDirectTarget(query)
        if (direct != null) {
            quick.quickSearchStatusText.visibility = View.GONE
            universalSearchAdapter.submitList(listOf(direct))
        }

        val runnable = Runnable {
            quick.quickSearchProgress.visibility = View.VISIBLE
            universalSearchRepository.search(query, currentSearchScope) { response ->
                if (!isQuickSearchOpen) return@search
                quick.quickSearchProgress.visibility = View.GONE
                universalSearchAdapter.submitList(response.items)
                when {
                    response.rateLimited -> {
                        quick.quickSearchStatusText.text = getString(R.string.quick_search_rate_limited)
                        quick.quickSearchStatusText.visibility = View.VISIBLE
                    }
                    response.items.isEmpty() -> {
                        quick.quickSearchStatusText.text = getString(R.string.quick_search_no_results)
                        quick.quickSearchStatusText.visibility = View.VISIBLE
                    }
                    else -> {
                        quick.quickSearchStatusText.visibility = View.GONE
                    }
                }
            }
        }
        pendingSearchRunnable = runnable
        searchDebounceHandler.postDelayed(runnable, if (immediate) 0L else 350L)
    }

    private fun handleUniversalSearchItemClick(item: UniversalSearchItem) {
        val config = configStore.getConfig()
        when (item) {
            is UniversalSearchItem.DirectTarget -> {
                closeQuickUniversalSearch()
                if (UrlRouter.shouldLoadInWebView(item.uri, config, configStore.isOpenDocsInApp)) {
                    openUriInWebView(item.uri, selectHomeTab = true)
                } else {
                    val opened = UrlRouter.openExternal(this, item.uri, configStore.isExternalCustomTab)
                    if (!opened) {
                        Toast.makeText(this, R.string.quick_search_open_url_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            is UniversalSearchItem.PersonResult -> {
                val uri = item.htmlUrl.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
                    ?: config.buildUserProfileUri(item.login)
                if (uri != null) {
                    closeQuickUniversalSearch()
                    openUriInWebView(uri, selectHomeTab = true)
                }
            }
            is UniversalSearchItem.RepoResult -> {
                val uri = config.buildRepoUri(item.fullName)
                    ?: item.htmlUrl.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }
                if (uri != null) {
                    closeQuickUniversalSearch()
                    openUriInWebView(uri, selectHomeTab = true)
                }
            }
            is UniversalSearchItem.WebSearchFallback -> {
                val searchType = when (item.scope) {
                    SearchScope.REPOS -> "repositories"
                    SearchScope.PEOPLE -> "users"
                    SearchScope.ALL -> null
                }
                config.buildSearchUri(item.query, searchType)?.let { uri ->
                    closeQuickUniversalSearch()
                    openUriInWebView(uri, selectHomeTab = true)
                }
            }
        }
    }

    private fun pinRepoToFavorites(slug: String) {
        val normalized = ConfigStore.sanitizeRepoSlug(slug) ?: return
        configStore.favoriteRepos = (configStore.favoriteRepos + normalized).distinct()
        refreshFavoritesList()
        Toast.makeText(this, getString(R.string.home_pinned_toast, normalized), Toast.LENGTH_SHORT).show()
    }

    private fun toggleFavoriteRepo(slug: String): Boolean {
        val normalized = ConfigStore.sanitizeRepoSlug(slug) ?: return false
        val current = configStore.favoriteRepos
        return if (current.contains(normalized)) {
            configStore.favoriteRepos = current.filterNot { it == normalized }
            refreshFavoritesList()
            Toast.makeText(this, getString(R.string.repo_unpinned_toast, normalized), Toast.LENGTH_SHORT).show()
            false
        } else {
            configStore.favoriteRepos = (current + normalized).distinct()
            refreshFavoritesList()
            Toast.makeText(this, getString(R.string.home_pinned_toast, normalized), Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun extractRepoSlugFromUri(uri: Uri?): String? {
        if (uri == null) return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        val config = configStore.getConfig()
        val isConfiguredHost = host == config.baseHost.substringBefore(':').lowercase() ||
            config.allowedHosts.any { host == it.substringBefore(':').lowercase() }
        if (!isConfiguredHost) return null
        val segments = uri.pathSegments.orEmpty()
        if (segments.size < 2) return null
        val owner = segments[0].lowercase()
        if (owner in NON_REPO_TOP_SEGMENTS) return null
        return ConfigStore.sanitizeRepoSlug("${segments[0]}/${segments[1]}")
    }

    private fun showSetUsernameDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.quick_username_hint)
            setText(configStore.profileUsername)
            setSingleLine(true)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.quick_username_dialog_title)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                configStore.profileUsername = input.text?.toString().orEmpty()
            }
            .setNegativeButton(R.string.cancel, null)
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
                val rawInput = input.text?.toString()?.trim().orEmpty()
                val normalizedInput = if (!rawInput.contains("/") &&
                    rawInput.isNotEmpty() &&
                    configStore.profileUsername.isNotBlank()
                ) {
                    "${configStore.profileUsername}/$rawInput"
                } else {
                    rawInput
                }
                val slug = ConfigStore.sanitizeRepoSlug(normalizedInput)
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

    private fun setupDownloadCard() {
        val card = binding.downloadCardView
        card.downloadDismissButton.setOnClickListener {
            DownloadHandler.dismissCard()
        }
        card.downloadPauseResumeButton.setOnClickListener {
            DownloadHandler.togglePauseResume(this)
        }
        card.downloadCancelButton.setOnClickListener {
            DownloadHandler.cancelActiveDownload(this)
        }
        card.downloadOpenButton.setOnClickListener {
            DownloadHandler.openCompletedFile(this)
        }
        card.downloadFolderButton.setOnClickListener {
            DownloadHandler.openDownloadsFolder(this)
        }
        DownloadHandler.setListener { state ->
            renderDownloadCard(state)
        }
    }

    private fun renderDownloadCard(state: DownloadUiState?) {
        val card = binding.downloadCardView
        if (state == null) {
            card.downloadCardRoot.visibility = View.GONE
            return
        }
        card.downloadCardRoot.visibility = View.VISIBLE
        card.downloadFileName.text = state.fileName

        val hasTotal = state.totalBytes > 0L
        val pct = if (hasTotal) ((state.bytesDownloaded * 100L) / state.totalBytes).toInt().coerceIn(0, 100) else 0
        val downloadedStr = android.text.format.Formatter.formatShortFileSize(this, state.bytesDownloaded)
        val totalStr = if (hasTotal) android.text.format.Formatter.formatShortFileSize(this, state.totalBytes) else ""

        when (state.phase) {
            DownloadPhase.DOWNLOADING -> {
                card.downloadProgressBar.visibility = View.VISIBLE
                card.downloadProgressBar.isIndeterminate = !hasTotal
                if (hasTotal) card.downloadProgressBar.setProgressCompat(pct, true)
                card.downloadStatusText.text = if (hasTotal) {
                    "$pct% • $downloadedStr / $totalStr"
                } else if (state.bytesDownloaded > 0L) {
                    downloadedStr
                } else {
                    getString(R.string.download_preparing)
                }
                card.downloadActiveActions.visibility = View.VISIBLE
                card.downloadCompletedActions.visibility = View.GONE
                card.downloadPauseResumeButton.visibility = if (state.canPause) View.VISIBLE else View.GONE
                card.downloadPauseResumeButton.setText(R.string.download_pause)
            }
            DownloadPhase.PAUSED -> {
                card.downloadProgressBar.visibility = View.VISIBLE
                card.downloadProgressBar.isIndeterminate = !hasTotal
                if (hasTotal) card.downloadProgressBar.setProgressCompat(pct, false)
                card.downloadStatusText.text = if (hasTotal) {
                    "${getString(R.string.download_paused)} • $pct% ($downloadedStr / $totalStr)"
                } else {
                    "${getString(R.string.download_paused)} • $downloadedStr"
                }
                card.downloadActiveActions.visibility = View.VISIBLE
                card.downloadCompletedActions.visibility = View.GONE
                card.downloadPauseResumeButton.visibility = if (state.canPause) View.VISIBLE else View.GONE
                card.downloadPauseResumeButton.setText(R.string.download_resume)
            }
            DownloadPhase.COMPLETED -> {
                card.downloadProgressBar.visibility = View.GONE
                card.downloadStatusText.text = if (state.bytesDownloaded > 0L) {
                    "${getString(R.string.download_complete)} • $downloadedStr"
                } else {
                    getString(R.string.download_complete)
                }
                card.downloadActiveActions.visibility = View.GONE
                card.downloadCompletedActions.visibility = View.VISIBLE
            }
            DownloadPhase.CANCELLED -> {
                card.downloadProgressBar.visibility = View.GONE
                card.downloadStatusText.setText(R.string.download_cancelled)
                card.downloadActiveActions.visibility = View.GONE
                card.downloadCompletedActions.visibility = View.GONE
            }
            DownloadPhase.FAILED -> {
                card.downloadProgressBar.visibility = View.GONE
                card.downloadStatusText.setText(R.string.download_failed)
                card.downloadActiveActions.visibility = View.GONE
                card.downloadCompletedActions.visibility = View.GONE
            }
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
        if (currentTab == TabPage.HOME_WEB || currentTab == TabPage.PROFILE_WEB) {
            binding.offlineView.root.visibility = View.VISIBLE
            binding.swipeRefresh.visibility = View.INVISIBLE
        }
    }

    private fun hideOfflineView() {
        binding.offlineView.root.visibility = View.GONE
        if (currentTab == TabPage.HOME_WEB || currentTab == TabPage.PROFILE_WEB) {
            binding.swipeRefresh.visibility = View.VISIBLE
        }
    }

    private fun showWebViewMissing() {
        binding.progressBar.visibility = View.GONE
        binding.swipeRefresh.visibility = View.GONE
        binding.quickHubView.root.visibility = View.GONE
        binding.notificationCenterView.root.visibility = View.GONE
        binding.orbitBottomBar.visibility = View.GONE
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
        binding.orbitBottomBar.visibility = View.GONE
    }

    private fun exitFullscreen() {
        customView?.let { binding.fullscreenContainer.removeView(it) }
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        binding.fullscreenContainer.visibility = View.GONE
        binding.orbitBottomBar.visibility = View.VISIBLE
        applyTabBarStyle()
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

    private fun showMoreActionSheet() {
        activeBrowserTab?.let { captureTabPreview(it) }
        val dialog = BottomSheetDialog(this)
        val sheetBinding = SheetMoreTabsBinding.inflate(layoutInflater)
        moreSheetDialog = dialog
        moreSheetBinding = sheetBinding

        val d = resources.displayMetrics.density
        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (isDark && configStore.isOledDarkEnabled) {
            sheetBinding.moreSheetRoot.setBackgroundColor(android.graphics.Color.BLACK)
            val oledCardBg = android.graphics.Color.rgb(12, 12, 12)
            sheetBinding.moreSettingsCard.setCardBackgroundColor(oledCardBg)
            sheetBinding.moreFavoriteRepoCard.setCardBackgroundColor(oledCardBg)
        }

        val targetHeight = (resources.displayMetrics.heightPixels - topSystemInsetPx - (12 * d).toInt())
            .coerceAtLeast((420 * d).toInt())
        sheetBinding.moreSheetRoot.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            targetHeight
        )

        tabSwitcherAdapter = TabSwitcherAdapter(
            onTabClick = { tab ->
                switchToBrowserTab(tab)
                hideTabSwitcher()
            },
            onTabClose = { tab ->
                closeBrowserTab(tab)
            }
        )
        sheetBinding.tabCarouselRecycler.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        sheetBinding.tabCarouselRecycler.adapter = tabSwitcherAdapter
        PagerSnapHelper().attachToRecyclerView(sheetBinding.tabCarouselRecycler)

        tabThumbAdapter = TabThumbAdapter { pos ->
            sheetBinding.tabCarouselRecycler.smoothScrollToPosition(pos)
        }
        sheetBinding.tabThumbRecycler.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        sheetBinding.tabThumbRecycler.adapter = tabThumbAdapter

        sheetBinding.moreSettingsCard.setOnClickListener {
            hideTabSwitcher()
            awaitingExternalResult = true
            settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
        }

        val activeUrl = activeBrowserTab?.webView?.url ?: activeBrowserTab?.url
        val currentRepoSlug = extractRepoSlugFromUri(activeUrl?.let { Uri.parse(it) })
        if (currentRepoSlug != null) {
            fun renderFavoriteCard(isFav: Boolean) {
                sheetBinding.moreFavoriteRepoText.text = if (isFav) {
                    getString(R.string.repo_favorite_remove, currentRepoSlug)
                } else {
                    getString(R.string.repo_favorite_add, currentRepoSlug)
                }
                val tintColor = if (isFav) {
                    ContextCompat.getColor(this, R.color.gn_badge_gold)
                } else {
                    MaterialColors.getColor(
                        sheetBinding.moreFavoriteRepoIcon,
                        com.google.android.material.R.attr.colorOnSurfaceVariant
                    )
                }
                sheetBinding.moreFavoriteRepoIcon.setColorFilter(tintColor)
            }

            sheetBinding.moreFavoriteRepoCard.visibility = View.VISIBLE
            renderFavoriteCard(configStore.favoriteRepos.contains(currentRepoSlug))
            sheetBinding.moreFavoriteRepoCard.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val nowFav = toggleFavoriteRepo(currentRepoSlug)
                renderFavoriteCard(nowFav)
            }
        } else {
            sheetBinding.moreFavoriteRepoCard.visibility = View.GONE
        }
        sheetBinding.tabNewButton.setOnClickListener {
            val base = configStore.getConfig().baseUri()
            if (base != null) {
                openUrlInNewTab(base, selectHomeTab = true)
            }
            hideTabSwitcher()
        }
        sheetBinding.tabCloseAllButton.setOnClickListener {
            closeAllAndOpenFreshTab()
        }
        sheetBinding.tabDoneButton.setOnClickListener {
            hideTabSwitcher()
        }

        dialog.setContentView(sheetBinding.root)
        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.layoutParams.height = targetHeight
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.peekHeight = targetHeight
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        dialog.setOnDismissListener {
            moreSheetDialog = null
            moreSheetBinding = null
        }

        refreshTabSwitcherUi()
        val activeIdx = browserTabs.indexOfFirst { it.id == activeBrowserTab?.id }.coerceAtLeast(0)
        sheetBinding.tabCarouselRecycler.scrollToPosition(activeIdx)
        dialog.show()
    }

    private fun hideTabSwitcher() {
        moreSheetDialog?.dismiss()
        moreSheetDialog = null
        moreSheetBinding = null
    }

    private fun refreshTabSwitcherUi() {
        val ts = moreSheetBinding ?: return
        val activeId = activeBrowserTab?.id.orEmpty()
        ts.tabCountBadge.text = browserTabs.size.toString()
        tabSwitcherAdapter.submit(browserTabs.toList(), activeId)
        tabThumbAdapter.submit(browserTabs.toList(), activeId)
    }

    private fun openUrlInNewTab(uri: Uri, selectHomeTab: Boolean) {
        activeBrowserTab?.let { captureTabPreview(it) }
        val newTab = BrowserTab(
            id = "tab_${System.currentTimeMillis()}_${browserTabs.size}",
            url = uri.toString(),
            title = uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: getString(R.string.app_name)
        )
        browserTabs.add(newTab)
        switchToBrowserTab(newTab)
        if (selectHomeTab) {
            switchTab(TabPage.HOME_WEB, updateNavSelection = true)
        }
        newTab.webView?.loadUrl(uri.toString())
        persistBrowserTabs()
    }

    private fun switchToBrowserTab(target: BrowserTab) {
        val current = activeBrowserTab
        if (current != null && current.id == target.id) {
            target.webView?.visibility = View.VISIBLE
            target.webView?.onResume()
            return
        }
        if (current != null) {
            captureTabPreview(current)
            current.webView?.onPause()
            current.webView?.visibility = View.GONE
        }
        activeBrowserTab = target
        var wv = target.webView
        if (wv == null) {
            wv = createWebViewForTab(target)
            if (wv != null && target.url.isNotBlank()) {
                target.pendingRestoreScrollY = target.scrollY
                wv.loadUrl(target.url)
            }
        } else {
            wv.visibility = View.VISIBLE
            wv.onResume()
            if (target.scrollY > 0) {
                wv.scrollTo(0, target.scrollY)
            }
        }
        if (currentTab != TabPage.HOME_WEB && currentTab != TabPage.PROFILE_WEB) {
            switchTab(TabPage.HOME_WEB, updateNavSelection = true)
        }
        persistBrowserTabs()
    }

    private fun closeBrowserTab(tab: BrowserTab) {
        if (browserTabs.size <= 1) {
            val base = configStore.getConfig().baseUri()?.toString().orEmpty()
            tab.url = base
            tab.title = getString(R.string.app_name)
            tab.scrollY = 0
            tab.previewBitmap?.recycle()
            tab.previewBitmap = null
            if (base.isNotBlank()) tab.webView?.loadUrl(base)
            persistBrowserTabs()
            refreshTabSwitcherUi()
            return
        }
        val idx = browserTabs.indexOfFirst { it.id == tab.id }
        if (idx < 0) return
        val wasActive = activeBrowserTab?.id == tab.id
        tab.webView?.let { wv ->
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.stopLoading()
            wv.setDownloadListener(null)
            wv.webChromeClient = null
            wv.destroy()
        }
        tab.webView = null
        tab.previewBitmap?.recycle()
        tab.previewBitmap = null
        browserTabs.removeAt(idx)

        if (wasActive) {
            val next = browserTabs[idx.coerceAtMost(browserTabs.lastIndex)]
            switchToBrowserTab(next)
        }
        persistBrowserTabs()
        refreshTabSwitcherUi()
    }

    private fun closeAllAndOpenFreshTab() {
        browserTabs.forEach { tab ->
            tab.webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.setDownloadListener(null)
                wv.webChromeClient = null
                wv.destroy()
            }
            tab.webView = null
            tab.previewBitmap?.recycle()
            tab.previewBitmap = null
        }
        browserTabs.clear()
        val base = configStore.getConfig().baseUri()?.toString().orEmpty()
        val fresh = BrowserTab(
            id = "tab_${System.currentTimeMillis()}",
            url = base,
            title = getString(R.string.app_name)
        )
        browserTabs.add(fresh)
        activeBrowserTab = fresh
        val wv = createWebViewForTab(fresh)
        wv?.visibility = View.VISIBLE
        if (base.isNotBlank()) wv?.loadUrl(base)
        persistBrowserTabs()
        refreshTabSwitcherUi()
        hideTabSwitcher()
    }

    private fun captureTabPreview(tab: BrowserTab) {
        val wv = tab.webView ?: return
        if (wv.width <= 0 || wv.height <= 0) return
        try {
            val targetW = 540
            val scale = targetW.toFloat() / wv.width.toFloat()
            val targetH = (wv.height * scale).toInt().coerceIn(200, 1100)
            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.scale(scale, scale)
            canvas.translate(-wv.scrollX.toFloat(), -wv.scrollY.toFloat())
            wv.draw(canvas)
            tab.previewBitmap?.recycle()
            tab.previewBitmap = bmp
        } catch (_: Throwable) {
            // Ignore capture failures on low-memory devices.
        }
    }

    private fun pruneBackgroundWebViews() {
        val live = browserTabs.filter { it.webView != null && it.id != activeBrowserTab?.id }
        if (live.size < MAX_LIVE_WEBVIEWS) return
        val excess = live.size - (MAX_LIVE_WEBVIEWS - 1)
        live.take(excess).forEach { tab ->
            captureTabPreview(tab)
            tab.webView?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.setDownloadListener(null)
                wv.webChromeClient = null
                wv.destroy()
            }
            tab.webView = null
        }
    }

    private fun restoreBrowserTabsFromPrefs(defaultUrl: String) {
        browserTabs.clear()
        val raw = configStore.browserTabsJson
        if (raw.isNotBlank()) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    val url = obj.optString("url", "").trim()
                    val title = obj.optString("title", "").trim()
                    val scrollY = obj.optInt("scrollY", 0).coerceAtLeast(0)
                    if (id.isNotEmpty() && url.isNotEmpty() && UrlRouter.isSafeWebUri(Uri.parse(url))) {
                        browserTabs.add(BrowserTab(id = id, url = url, title = title, scrollY = scrollY))
                    }
                }
            } catch (_: Exception) {
                browserTabs.clear()
            }
        }
        if (browserTabs.isEmpty()) {
            val fallbackUrl = parseSafeUrl(configStore.lastHomeUrl)?.toString() ?: defaultUrl
            browserTabs.add(
                BrowserTab(
                    id = "tab_default",
                    url = fallbackUrl,
                    title = getString(R.string.app_name),
                    scrollY = configStore.lastHomeScrollY
                )
            )
        }
        val savedActiveId = configStore.activeBrowserTabId
        activeBrowserTab = browserTabs.firstOrNull { it.id == savedActiveId } ?: browserTabs.first()
    }

    private fun persistBrowserTabs() {
        val arr = JSONArray()
        browserTabs.forEach { tab ->
            arr.put(
                JSONObject().apply {
                    put("id", tab.id)
                    put("url", tab.url)
                    put("title", tab.title)
                    put("scrollY", tab.scrollY)
                }
            )
        }
        configStore.browserTabsJson = arr.toString()
        configStore.activeBrowserTabId = activeBrowserTab?.id.orEmpty()
    }

    companion object {
        private const val LIVE_POLL_INTERVAL_MS = 15_000L
        private const val BACKGROUND_TAB_POLL_MS = 45_000L
        private const val UNAUTH_LIVE_POLL_INTERVAL_MS = 25_000L
        private const val UNAUTH_BACKGROUND_POLL_INTERVAL_MS = 45_000L
        private const val MAX_LIVE_WEBVIEWS = 6
        private const val PROFILE_TAB_ID = "tab_profile_pinned"
        private val NON_REPO_TOP_SEGMENTS = setOf(
            "about", "apps", "copilot", "discussions", "enterprise", "explore",
            "features", "gist", "gists", "issues", "login", "marketplace", "new",
            "notifications", "orgs", "organizations", "pricing", "projects",
            "pulls", "search", "settings", "signup", "sponsors", "starred",
            "topics", "trending", "users"
        )
    }
}
