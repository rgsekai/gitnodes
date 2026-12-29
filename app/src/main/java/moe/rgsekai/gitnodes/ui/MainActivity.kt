package moe.rgsekai.gitnodes.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.webkit.WebViewCompat
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityMainBinding
import moe.rgsekai.gitnodes.downloads.DownloadHandler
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
import moe.rgsekai.gitnodes.security.BiometricGate
import moe.rgsekai.gitnodes.updates.UpdateChecker
import moe.rgsekai.gitnodes.webview.GitNodesChromeClient
import moe.rgsekai.gitnodes.webview.GitNodesWebClient
import moe.rgsekai.gitnodes.webview.UrlRouter
import moe.rgsekai.gitnodes.webview.WebViewConfigurator
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class TabPage { HOME_WEB, QUICK, CENTER, PROFILE_WEB }
    private enum class NotifFilter { ALL, WORKFLOWS, ISSUES_PRS, RELEASES, OTHER }

    private lateinit var binding: ActivityMainBinding
    private lateinit var configStore: ConfigStore
    private lateinit var notificationRepository: NotificationRepository
    private lateinit var favoritesAdapter: FavoritesAdapter
    private lateinit var notificationAdapter: NotificationAdapter

    private var webView: WebView? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private var currentTab: TabPage = TabPage.HOME_WEB
    private var currentNotifFilter: NotifFilter = NotifFilter.ALL
    private var cachedNotifications: List<NotificationItem> = emptyList()

    private var isUnlocked = false
    private var awaitingExternalResult = false
    private var isWebDrawerOpen = false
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
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        setupBackNavigation()

        if (!initializeWebView(savedInstanceState)) {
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
                webView?.loadUrl(intentUri.toString())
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
                val initialUri = when (restoredTab) {
                    TabPage.PROFILE_WEB -> {
                        pendingRestoreScrollY = configStore.lastProfileScrollY
                        parseSafeUrl(configStore.lastProfileUrl)
                            ?: configStore.profileUsername.takeIf { it.isNotBlank() }?.let {
                                config.buildProfileUri(it)
                            }
                            ?: config.baseUri()
                    }
                    else -> {
                        pendingRestoreScrollY = configStore.lastHomeScrollY
                        parseSafeUrl(configStore.lastHomeUrl) ?: config.baseUri()
                    }
                }
                if (initialUri != null) {
                    webView?.loadUrl(initialUri.toString())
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
                refreshNotificationCenter(showSpinner = false)
            }
            startLivePollingIfEnabled()
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentWebTabState()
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

        binding.orbitBottomBar.setStyle(configStore.navbarStyle, lastBottomInsetPx)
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
                if (currentTab == TabPage.QUICK || currentTab == TabPage.CENTER) {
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
        WebViewConfigurator.configure(this, wv, config, configStore.isDesktopMode) { isOpen ->
            handleWebDrawerState(isOpen)
        }

        wv.webViewClient = GitNodesWebClient(
            context = this,
            configStore = configStore,
            onPageStarted = { url ->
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
            },
            onPageFinished = { url ->
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                if (!url.isNullOrBlank() && UrlRouter.isSafeWebUri(Uri.parse(url))) {
                    if (currentTab == TabPage.HOME_WEB) {
                        configStore.lastHomeUrl = url
                    } else if (currentTab == TabPage.PROFILE_WEB) {
                        configStore.lastProfileUrl = url
                    }
                }
                val targetY = pendingRestoreScrollY
                if (targetY > 0) {
                    pendingRestoreScrollY = -1
                    wv.postDelayed({ wv.scrollTo(0, targetY) }, 100L)
                } else {
                    pendingRestoreScrollY = -1
                }
            },
            onMainFrameError = {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefresh.isRefreshing = false
                if (currentTab == TabPage.HOME_WEB || currentTab == TabPage.PROFILE_WEB) {
                    showOfflineView()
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
            if (currentTab == TabPage.HOME_WEB) {
                configStore.lastHomeScrollY = scrollY
            } else if (currentTab == TabPage.PROFILE_WEB) {
                configStore.lastProfileScrollY = scrollY
            }
            handleScrollDelta(scrollY - oldScrollY, atTop = scrollY <= 0)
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
            showSearchDialog()
        }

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

        refreshFavoritesList()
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

        notificationAdapter = NotificationAdapter { item ->
            val target = item.targetUri
            if (target != null) {
                openUriInWebView(target, selectHomeTab = true)
            }
        }
        nc.notificationsRecycler.layoutManager = LinearLayoutManager(this)
        nc.notificationsRecycler.adapter = notificationAdapter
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
            showNotificationSettingsDialog()
        }

        nc.notifFilterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: R.id.filterAll
            currentNotifFilter = when (checkedId) {
                R.id.filterWorkflows -> NotifFilter.WORKFLOWS
                R.id.filterIssuesPrs -> NotifFilter.ISSUES_PRS
                R.id.filterReleases -> NotifFilter.RELEASES
                R.id.filterOther -> NotifFilter.OTHER
                else -> NotifFilter.ALL
            }
            applyNotificationFilter()
        }
    }

    private fun showNotificationSettingsDialog() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val guideCard = com.google.android.material.card.MaterialCardView(this).apply {
            radius = 12 * density
            cardElevation = 0f
            setCardBackgroundColor(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest)
            )
            val cardMargin = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12 * density).toInt()
            }
            layoutParams = cardMargin
        }
        val guideInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val innerPad = (12 * density).toInt()
            setPadding(innerPad, innerPad, innerPad, innerPad)
        }
        val guideTitle = TextView(this).apply {
            text = getString(R.string.notif_token_guide_title)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
        }
        val guideBody = TextView(this).apply {
            text = getString(R.string.notif_token_guide_body)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
            val topPad = (4 * density).toInt()
            setPadding(0, topPad, 0, 0)
        }
        guideInner.addView(guideTitle)
        guideInner.addView(guideBody)
        guideCard.addView(guideInner)
        container.addView(guideCard)

        fun addToggle(labelRes: Int, initial: Boolean, onChanged: (Boolean) -> Unit): MaterialSwitch {
            return MaterialSwitch(this).apply {
                text = getString(labelRes)
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> onChanged(checked) }
                container.addView(this)
            }
        }

        val masterSwitch = addToggle(R.string.notif_toggle_master, configStore.isNotificationsMasterEnabled) {
            configStore.isNotificationsMasterEnabled = it
        }
        val wfSwitch = addToggle(R.string.notif_toggle_workflows, configStore.isLiveWorkflowsEnabled) {
            configStore.isLiveWorkflowsEnabled = it
        }
        val issuesSwitch = addToggle(R.string.notif_toggle_issues, configStore.isIssuesNotifEnabled) {
            configStore.isIssuesNotifEnabled = it
        }
        val prsSwitch = addToggle(R.string.notif_toggle_prs, configStore.isPrNotifEnabled) {
            configStore.isPrNotifEnabled = it
        }
        val otherSwitch = addToggle(R.string.notif_toggle_other, configStore.isOtherNotificationsEnabled) {
            configStore.isOtherNotificationsEnabled = it
        }
        val releasesSwitch = addToggle(R.string.notif_toggle_releases, configStore.isReleaseAlertsEnabled) {
            configStore.isReleaseAlertsEnabled = it
        }
        val pollSwitch = addToggle(R.string.notif_toggle_live_poll, configStore.isLivePollingEnabled) {
            configStore.isLivePollingEnabled = it
        }

        fun syncEnabled(master: Boolean) {
            wfSwitch.isEnabled = master
            issuesSwitch.isEnabled = master
            prsSwitch.isEnabled = master
            otherSwitch.isEnabled = master
            releasesSwitch.isEnabled = master
            pollSwitch.isEnabled = master
        }
        syncEnabled(masterSwitch.isChecked)
        masterSwitch.setOnCheckedChangeListener { _, checked ->
            configStore.isNotificationsMasterEnabled = checked
            syncEnabled(checked)
        }

        val usernameInput = EditText(this).apply {
            hint = getString(R.string.quick_username_hint)
            setText(configStore.profileUsername)
            setSingleLine(true)
        }
        val watchedInput = EditText(this).apply {
            hint = getString(R.string.notif_watched_repos_hint)
            setText(configStore.watchedRepos.joinToString(", "))
        }
        val hasSavedToken = configStore.hasApiToken()
        val tokenInput = EditText(this).apply {
            hint = getString(
                if (hasSavedToken) R.string.notif_api_token_saved_hint else R.string.notif_api_token_hint
            )
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
        }
        container.addView(usernameInput)
        container.addView(watchedInput)
        container.addView(tokenInput)

        val scrollView = ScrollView(this).apply {
            addView(container)
        }

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.notif_settings_dialog_title)
            .setView(scrollView)
            .setPositiveButton(R.string.save) { _, _ ->
                configStore.profileUsername = usernameInput.text?.toString().orEmpty()
                val repos = watchedInput.text?.toString().orEmpty()
                    .split(",")
                    .mapNotNull { ConfigStore.sanitizeRepoSlug(it)?.takeIf { s -> s.isNotEmpty() } }
                configStore.watchedRepos = repos
                val enteredToken = tokenInput.text?.toString().orEmpty().trim()
                if (enteredToken.isNotEmpty()) {
                    configStore.apiToken = enteredToken
                }
                BackgroundNotificationWorker.syncSchedule(
                    this,
                    configStore.isNotificationsMasterEnabled
                )
                refreshNotificationCenter(showSpinner = true)
                startLivePollingIfEnabled()
            }
            .setNegativeButton(R.string.cancel, null)

        if (hasSavedToken) {
            builder.setNeutralButton(R.string.notif_clear_token) { _, _ ->
                configStore.clearApiToken()
                Toast.makeText(this, R.string.notif_token_cleared, Toast.LENGTH_SHORT).show()
                BackgroundNotificationWorker.syncSchedule(
                    this,
                    configStore.isNotificationsMasterEnabled
                )
                refreshNotificationCenter(showSpinner = true)
            }
        }

        val dialog = builder.create()
        dialog.window?.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )
        dialog.show()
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
        val options = arrayOf(
            getString(R.string.context_copy_url),
            getString(R.string.share_chooser_title),
            getString(R.string.menu_open_browser)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(uri.toString())
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        clipboard?.setPrimaryClip(ClipData.newPlainText("URL", uri.toString()))
                        Toast.makeText(this, R.string.context_url_copied, Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, uri.toString())
                        }
                        startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
                    }
                    2 -> UrlRouter.openExternal(this, uri, useCustomTab = true)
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
        binding.orbitBottomBar.setOnTabSelectedListener { itemId ->
            val config = configStore.getConfig()
            saveCurrentWebTabState()
            when (itemId) {
                R.id.nav_home -> {
                    val wasHome = currentTab == TabPage.HOME_WEB
                    switchTab(TabPage.HOME_WEB, updateNavSelection = false)
                    val targetUri = if (!wasHome) {
                        parseSafeUrl(configStore.lastHomeUrl) ?: config.baseUri()
                    } else {
                        config.baseUri()
                    }
                    if (targetUri != null) {
                        hideOfflineView()
                        if (!wasHome && webView?.url == targetUri.toString()) {
                            webView?.scrollTo(0, configStore.lastHomeScrollY)
                        } else {
                            pendingRestoreScrollY = if (!wasHome) configStore.lastHomeScrollY else 0
                            webView?.loadUrl(targetUri.toString())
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
                    val savedProfileUri = if (!wasProfile) parseSafeUrl(configStore.lastProfileUrl) else null
                    if (savedProfileUri != null) {
                        hideOfflineView()
                        if (webView?.url == savedProfileUri.toString()) {
                            webView?.scrollTo(0, configStore.lastProfileScrollY)
                        } else {
                            pendingRestoreScrollY = configStore.lastProfileScrollY
                            webView?.loadUrl(savedProfileUri.toString())
                        }
                    } else {
                        val savedUser = configStore.profileUsername
                        if (savedUser.isNotBlank()) {
                            config.buildProfileUri(savedUser)?.let { uri ->
                                hideOfflineView()
                                pendingRestoreScrollY = 0
                                webView?.loadUrl(uri.toString())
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
                                            hideOfflineView()
                                            pendingRestoreScrollY = 0
                                            wv.loadUrl(uri.toString())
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
                    awaitingExternalResult = true
                    settingsLauncher.launch(Intent(this, SettingsActivity::class.java))
                    false
                }
                else -> false
            }
        }
    }

    private fun handleWebDrawerState(isOpen: Boolean) {
        isWebDrawerOpen = isOpen
        binding.swipeRefresh.isEnabled = !isOpen
        if (isOpen) {
            binding.swipeRefresh.isRefreshing = false
        }
        if (binding.orbitBottomBar.isOverlayStyle()) {
            binding.orbitBottomBar.setBarHidden(isOpen)
        }
    }

    private fun handleScrollDelta(dy: Int, atTop: Boolean) {
        if (isWebDrawerOpen) return
        if (!configStore.isHideBarOnScroll || !binding.orbitBottomBar.isOverlayStyle()) {
            binding.orbitBottomBar.setBarHidden(false)
            return
        }
        if (atTop) {
            binding.orbitBottomBar.setBarHidden(false)
            return
        }
        val thresholdPx = (6 * resources.displayMetrics.density).toInt()
        if (dy > thresholdPx) {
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

        if (!isWebTab) {
            binding.progressBar.visibility = View.GONE
            binding.offlineView.root.visibility = View.GONE
        }

        if (tab == TabPage.CENTER) {
            refreshNotificationCenter(showSpinner = cachedNotifications.isEmpty())
            startLivePollingIfEnabled()
        } else {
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
                configStore.getConfig().buildSearchUri(query)?.let {
                    openUriInWebView(it, selectHomeTab = true)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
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

    companion object {
        private const val LIVE_POLL_INTERVAL_MS = 15_000L
        private const val BACKGROUND_TAB_POLL_MS = 45_000L
        private const val UNAUTH_LIVE_POLL_INTERVAL_MS = 25_000L
        private const val UNAUTH_BACKGROUND_POLL_INTERVAL_MS = 45_000L
    }
}
