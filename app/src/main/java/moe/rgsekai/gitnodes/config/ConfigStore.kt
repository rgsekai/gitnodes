package moe.rgsekai.gitnodes.config

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.appcompat.app.AppCompatDelegate
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.security.SecretTokenStore
import org.json.JSONArray
import org.json.JSONObject

class ConfigStore(context: Context) {

    private val configPrefs: SharedPreferences =
        context.getSharedPreferences(PREFS_CONFIG, Context.MODE_PRIVATE)
    private val settingsPrefs: SharedPreferences =
        context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
    private val secretTokenStore = SecretTokenStore(context)

    fun getConfig(): AppConfig {
        val rawScheme = configPrefs.getString(KEY_SCHEME, null) ?: BuildConfig.GITNODES_SCHEME
        val rawBaseHost = configPrefs.getString(KEY_BASE_HOST, null) ?: BuildConfig.GITNODES_BASE_HOST
        val rawAllowed = configPrefs.getString(KEY_ALLOWED_HOSTS, null) ?: BuildConfig.GITNODES_ALLOWED_HOSTS
        val rawDocsHost = configPrefs.getString(KEY_DOCS_HOST, null) ?: BuildConfig.GITNODES_DOCS_HOST
        val rawApiHost = configPrefs.getString(KEY_API_HOST, null) ?: BuildConfig.GITNODES_API_HOST
        val rawRepoSlug = configPrefs.getString(KEY_REPO_SLUG, null) ?: BuildConfig.GITNODES_REPO_SLUG
        val rawNavPaths = configPrefs.getString(KEY_NAV_PATHS, null) ?: BuildConfig.GITNODES_NAV_PATHS
        val rawSelectors = configPrefs.getString(KEY_BANNER_SELECTORS, null) ?: BuildConfig.GITNODES_BANNER_SELECTORS

        val baseHost = sanitizeHost(rawBaseHost).orEmpty()
        val scheme = if (baseHost.isNotEmpty() && (rawScheme.isBlank() || rawScheme.equals("https", ignoreCase = true))) {
            "https"
        } else {
            ""
        }

        val allowed = buildSet {
            if (baseHost.isNotEmpty()) add(baseHost)
            rawAllowed.split(",")
                .mapNotNull { sanitizeHost(it) }
                .forEach { add(it) }
        }

        val docsHost = sanitizeHost(rawDocsHost).orEmpty()
        val apiHost = sanitizeHost(rawApiHost).orEmpty()
        val repoSlug = sanitizeRepoSlug(rawRepoSlug).orEmpty()
        val navPaths = NavPaths.parse(rawNavPaths)
        val selectors = rawSelectors.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        return AppConfig(
            scheme = scheme,
            baseHost = baseHost,
            allowedHosts = allowed,
            docsHost = docsHost,
            apiHost = apiHost,
            repoSlug = repoSlug,
            navPaths = navPaths,
            bannerSelectors = selectors
        )
    }

    fun saveRuntimeConfig(
        baseHostInput: String,
        allowedHostsInput: String,
        docsHostInput: String,
        apiHostInput: String,
        repoSlugInput: String,
        navPathsInput: String,
        bannerSelectorsInput: String
    ): Result<AppConfig> {
        val baseHost = sanitizeHost(baseHostInput)
            ?: return Result.failure(IllegalArgumentException("Invalid base host"))

        val allowedList = allowedHostsInput.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val sanitizedAllowed = mutableListOf<String>()
        for (item in allowedList) {
            val host = sanitizeHost(item)
                ?: return Result.failure(IllegalArgumentException("Invalid allowed host: $item"))
            sanitizedAllowed.add(host)
        }

        val docsHost = if (docsHostInput.isBlank()) {
            ""
        } else {
            sanitizeHost(docsHostInput)
                ?: return Result.failure(IllegalArgumentException("Invalid docs host"))
        }

        val apiHost = if (apiHostInput.isBlank()) {
            ""
        } else {
            sanitizeHost(apiHostInput)
                ?: return Result.failure(IllegalArgumentException("Invalid API host"))
        }

        val repoSlug = sanitizeRepoSlug(repoSlugInput)
            ?: return Result.failure(IllegalArgumentException("Invalid repo slug"))

        configPrefs.edit()
            .putString(KEY_SCHEME, "https")
            .putString(KEY_BASE_HOST, baseHost)
            .putString(KEY_ALLOWED_HOSTS, sanitizedAllowed.joinToString(","))
            .putString(KEY_DOCS_HOST, docsHost)
            .putString(KEY_API_HOST, apiHost)
            .putString(KEY_REPO_SLUG, repoSlug)
            .putString(KEY_NAV_PATHS, navPathsInput.trim())
            .putString(KEY_BANNER_SELECTORS, bannerSelectorsInput.trim())
            .apply()

        return Result.success(getConfig())
    }

    fun resetRuntimeOverrides() {
        configPrefs.edit().clear().apply()
    }

    fun exportToJson(config: AppConfig = getConfig()): String {
        return JSONObject().apply {
            put("scheme", config.scheme.ifEmpty { "https" })
            put("baseHost", config.baseHost)
            put("allowedHosts", JSONArray(config.allowedHosts.filter { it != config.baseHost }))
            put("docsHost", config.docsHost)
            put("apiHost", config.apiHost)
            put("repoSlug", config.repoSlug)
            put("navPaths", JSONObject(config.navPaths.toJsonString()))
            put("bannerSelectors", JSONArray(config.bannerSelectors))
        }.toString(2)
    }

    fun importFromJson(rawJson: String): Result<AppConfig> {
        return try {
            val obj = JSONObject(rawJson)
            val scheme = obj.optString("scheme", "https").trim()
            if (scheme.isNotEmpty() && !scheme.equals("https", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("Only HTTPS scheme is supported"))
            }

            val baseHost = obj.optString("baseHost", "").trim()
            val allowedArray = obj.optJSONArray("allowedHosts")
            val allowed = buildList {
                if (allowedArray != null) {
                    for (i in 0 until allowedArray.length()) {
                        add(allowedArray.optString(i, ""))
                    }
                }
            }.joinToString(",")

            val docsHost = obj.optString("docsHost", "")
            val apiHost = obj.optString("apiHost", "")
            val repoSlug = obj.optString("repoSlug", "")
            val navPathsRaw = obj.optJSONObject("navPaths")?.toString()
                ?: obj.optString("navPaths", "")

            val selectorsArray = obj.optJSONArray("bannerSelectors")
            val selectors = buildList {
                if (selectorsArray != null) {
                    for (i in 0 until selectorsArray.length()) {
                        add(selectorsArray.optString(i, ""))
                    }
                }
            }.joinToString(",")

            saveRuntimeConfig(
                baseHostInput = baseHost,
                allowedHostsInput = allowed,
                docsHostInput = docsHost,
                apiHostInput = apiHost,
                repoSlugInput = repoSlug,
                navPathsInput = navPathsRaw,
                bannerSelectorsInput = selectors
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Feature toggles
    var isOpenDocsInApp: Boolean
        get() = settingsPrefs.getBoolean(PREF_OPEN_DOCS_IN_APP, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_OPEN_DOCS_IN_APP, value).apply()

    var isExternalCustomTab: Boolean
        get() = settingsPrefs.getBoolean(PREF_EXTERNAL_CUSTOM_TAB, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_EXTERNAL_CUSTOM_TAB, value).apply()

    var isDesktopMode: Boolean
        get() = settingsPrefs.getBoolean(PREF_DESKTOP_MODE, false)
        set(value) = settingsPrefs.edit().putBoolean(PREF_DESKTOP_MODE, value).apply()

    var isHideBannersEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_HIDE_BANNERS, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_HIDE_BANNERS, value).apply()

    var isOledDarkEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_OLED_DARK, false)
        set(value) = settingsPrefs.edit().putBoolean(PREF_OLED_DARK, value).apply()

    var isBiometricLockEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_BIOMETRIC_LOCK, false)
        set(value) = settingsPrefs.edit().putBoolean(PREF_BIOMETRIC_LOCK, value).apply()

    var isAutoUpdateCheckEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_AUTO_UPDATE, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_AUTO_UPDATE, value).apply()

    var lastUpdateCheckMs: Long
        get() = settingsPrefs.getLong(PREF_LAST_UPDATE_CHECK, 0L)
        set(value) = settingsPrefs.edit().putLong(PREF_LAST_UPDATE_CHECK, value).apply()

    // Custom Home favorites & Notification Center state
    var favoriteRepos: List<String>
        get() {
            val raw = settingsPrefs.getString(PREF_FAVORITE_REPOS, null)
            if (raw.isNullOrBlank()) return emptyList()
            return parseStringList(raw)
        }
        set(value) {
            val sanitized = value.mapNotNull { sanitizeRepoSlug(it)?.takeIf { s -> s.isNotEmpty() } }.distinct()
            settingsPrefs.edit().putString(PREF_FAVORITE_REPOS, JSONArray(sanitized).toString()).apply()
        }

    var watchedRepos: List<String>
        get() {
            val raw = settingsPrefs.getString(PREF_WATCHED_REPOS, null)
            if (raw.isNullOrBlank()) {
                return favoriteRepos
            }
            return parseStringList(raw)
        }
        set(value) {
            val sanitized = value.mapNotNull { sanitizeRepoSlug(it)?.takeIf { s -> s.isNotEmpty() } }.distinct()
            settingsPrefs.edit().putString(PREF_WATCHED_REPOS, JSONArray(sanitized).toString()).apply()
        }

    var apiToken: String
        get() {
            val legacy = settingsPrefs.getString(PREF_API_TOKEN, "").orEmpty()
            if (legacy.isNotBlank()) {
                secretTokenStore.saveToken(legacy)
                settingsPrefs.edit().remove(PREF_API_TOKEN).apply()
            }
            return secretTokenStore.getToken()
        }
        set(value) {
            settingsPrefs.edit().remove(PREF_API_TOKEN).apply()
            secretTokenStore.saveToken(value)
        }

    fun hasApiToken(): Boolean {
        val legacy = settingsPrefs.getString(PREF_API_TOKEN, "").orEmpty()
        if (legacy.isNotBlank()) {
            secretTokenStore.saveToken(legacy)
            settingsPrefs.edit().remove(PREF_API_TOKEN).apply()
        }
        return secretTokenStore.hasToken()
    }

    fun clearApiToken() {
        settingsPrefs.edit().remove(PREF_API_TOKEN).apply()
        secretTokenStore.clearToken()
    }

    var profileUsername: String
        get() = settingsPrefs.getString(PREF_PROFILE_USERNAME, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_PROFILE_USERNAME, value.trim()).apply()

    var themeMode: Int
        get() = settingsPrefs.getInt(PREF_THEME_MODE, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(value) = settingsPrefs.edit().putInt(PREF_THEME_MODE, value).apply()

    var navbarStyle: Int
        get() = settingsPrefs.getInt(PREF_NAVBAR_STYLE, NAV_STYLE_FLOATING_PILL)
        set(value) = settingsPrefs.edit().putInt(PREF_NAVBAR_STYLE, value).apply()

    var isHideBarOnScroll: Boolean
        get() = settingsPrefs.getBoolean(PREF_HIDE_BAR_ON_SCROLL, false)
        set(value) = settingsPrefs.edit().putBoolean(PREF_HIDE_BAR_ON_SCROLL, value).apply()

    var lastHomeUrl: String
        get() = settingsPrefs.getString(PREF_LAST_HOME_URL, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_LAST_HOME_URL, value).apply()

    var lastProfileUrl: String
        get() = settingsPrefs.getString(PREF_LAST_PROFILE_URL, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_LAST_PROFILE_URL, value).apply()

    var lastHomeScrollY: Int
        get() = settingsPrefs.getInt(PREF_LAST_HOME_SCROLL_Y, 0)
        set(value) = settingsPrefs.edit().putInt(PREF_LAST_HOME_SCROLL_Y, value.coerceAtLeast(0)).apply()

    var lastProfileScrollY: Int
        get() = settingsPrefs.getInt(PREF_LAST_PROFILE_SCROLL_Y, 0)
        set(value) = settingsPrefs.edit().putInt(PREF_LAST_PROFILE_SCROLL_Y, value.coerceAtLeast(0)).apply()

    var lastSelectedTab: String
        get() = settingsPrefs.getString(PREF_LAST_SELECTED_TAB, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_LAST_SELECTED_TAB, value).apply()

    var browserTabsJson: String
        get() = settingsPrefs.getString(PREF_BROWSER_TABS_JSON, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_BROWSER_TABS_JSON, value).apply()

    var activeBrowserTabId: String
        get() = settingsPrefs.getString(PREF_ACTIVE_BROWSER_TAB_ID, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_ACTIVE_BROWSER_TAB_ID, value).apply()

    var oauthClientId: String
        get() = settingsPrefs.getString(PREF_OAUTH_CLIENT_ID, "").orEmpty()
        set(value) = settingsPrefs.edit().putString(PREF_OAUTH_CLIENT_ID, value.trim()).apply()

    var isNotificationsMasterEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_MASTER, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_MASTER, value).apply()

    var isLiveWorkflowsEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_LIVE_WORKFLOWS, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_LIVE_WORKFLOWS, value).apply()

    var isIssuesNotifEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_ISSUES, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_ISSUES, value).apply()

    var isPrNotifEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_PRS, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_PRS, value).apply()

    var isOtherNotificationsEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_OTHER, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_OTHER, value).apply()

    var isReleaseAlertsEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_RELEASES, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_RELEASES, value).apply()

    var isLivePollingEnabled: Boolean
        get() = settingsPrefs.getBoolean(PREF_NOTIF_LIVE_POLLING, true)
        set(value) = settingsPrefs.edit().putBoolean(PREF_NOTIF_LIVE_POLLING, value).apply()

    private fun parseStringList(raw: String): List<String> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotEmpty()) add(item)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val PREFS_CONFIG = "gitnodes_config"
        private const val PREFS_SETTINGS = "gitnodes_security"

        private const val KEY_SCHEME = "scheme"
        private const val KEY_BASE_HOST = "base_host"
        private const val KEY_ALLOWED_HOSTS = "allowed_hosts"
        private const val KEY_DOCS_HOST = "docs_host"
        private const val KEY_API_HOST = "api_host"
        private const val KEY_REPO_SLUG = "repo_slug"
        private const val KEY_NAV_PATHS = "nav_paths"
        private const val KEY_BANNER_SELECTORS = "banner_selectors"

        private const val PREF_OPEN_DOCS_IN_APP = "open_docs_in_app"
        private const val PREF_EXTERNAL_CUSTOM_TAB = "external_custom_tab"
        private const val PREF_DESKTOP_MODE = "desktop_mode"
        private const val PREF_HIDE_BANNERS = "hide_banners"
        private const val PREF_OLED_DARK = "oled_dark"
        private const val PREF_BIOMETRIC_LOCK = "biometric_lock"
        private const val PREF_AUTO_UPDATE = "auto_update"
        private const val PREF_LAST_UPDATE_CHECK = "last_update_check_ms"
        private const val PREF_FAVORITE_REPOS = "favorite_repos"
        private const val PREF_WATCHED_REPOS = "watched_repos"
        private const val PREF_API_TOKEN = "api_token"
        private const val PREF_PROFILE_USERNAME = "profile_username"
        private const val PREF_THEME_MODE = "theme_mode"
        private const val PREF_NAVBAR_STYLE = "navbar_style_orbit"
        private const val PREF_HIDE_BAR_ON_SCROLL = "hide_bar_on_scroll"
        private const val PREF_LAST_HOME_URL = "last_home_url"
        private const val PREF_LAST_PROFILE_URL = "last_profile_url"
        private const val PREF_LAST_HOME_SCROLL_Y = "last_home_scroll_y"
        private const val PREF_LAST_PROFILE_SCROLL_Y = "last_profile_scroll_y"
        private const val PREF_LAST_SELECTED_TAB = "last_selected_tab"
        private const val PREF_BROWSER_TABS_JSON = "browser_tabs_json"
        private const val PREF_ACTIVE_BROWSER_TAB_ID = "active_browser_tab_id"
        private const val PREF_OAUTH_CLIENT_ID = "oauth_client_id"

        const val NAV_STYLE_FLOATING_PILL = 0
        const val NAV_STYLE_EXPANDING_PILL = 1
        const val NAV_STYLE_DOCKED_BAR = 2
        const val NAV_STYLE_MINIMAL_GLOW = 3
        const val NAV_STYLE_TRANSLUCENT_FADE = 4
        private const val PREF_NOTIF_MASTER = "notif_master_enabled"
        private const val PREF_NOTIF_LIVE_WORKFLOWS = "notif_live_workflows"
        private const val PREF_NOTIF_ISSUES = "notif_issues_enabled"
        private const val PREF_NOTIF_PRS = "notif_prs_enabled"
        private const val PREF_NOTIF_OTHER = "notif_other_enabled"
        private const val PREF_NOTIF_RELEASES = "notif_releases_enabled"
        private const val PREF_NOTIF_LIVE_POLLING = "notif_live_polling"

        private val HOST_REGEX =
            Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*(:[0-9]{1,5})?$")
        private val SLUG_REGEX =
            Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")

        fun sanitizeHost(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null

            val lower = trimmed.lowercase()
            val schemeSeparatorIndex = lower.indexOf("://")
            val candidate = if (schemeSeparatorIndex >= 0) {
                val schemePart = lower.substring(0, schemeSeparatorIndex)
                if (schemePart != "https") return null
                val parsed = Uri.parse(trimmed)
                parsed.encodedAuthority?.lowercase() ?: return null
            } else {
                val colonIndex = lower.indexOf(':')
                if (colonIndex > 0) {
                    val prefix = lower.substring(0, colonIndex)
                    if (prefix in setOf("http", "javascript", "file", "data", "content")) {
                        return null
                    }
                }
                lower.trimEnd('/')
            }

            val cleaned = candidate.trimEnd('.')
            if (cleaned.isEmpty() || cleaned.contains("@") || cleaned.contains("/")) {
                return null
            }
            return if (HOST_REGEX.matches(cleaned)) cleaned else null
        }

        fun sanitizeRepoSlug(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return ""
            val candidate = if (trimmed.contains("://")) {
                val parsed = Uri.parse(trimmed)
                if (parsed.scheme?.lowercase() != "https") return null
                val segments = parsed.pathSegments
                if (segments.size < 2) return null
                "${segments[0]}/${segments[1].removeSuffix(".git")}"
            } else {
                val segments = trimmed.trim('/').split("/").filter { it.isNotEmpty() }
                when {
                    segments.size >= 3 && segments[0].contains('.') ->
                        "${segments[1]}/${segments[2].removeSuffix(".git")}"
                    segments.size == 2 ->
                        "${segments[0]}/${segments[1].removeSuffix(".git")}"
                    else -> trimmed.removeSuffix(".git")
                }
            }
            return if (SLUG_REGEX.matches(candidate)) candidate else null
        }
    }
}
