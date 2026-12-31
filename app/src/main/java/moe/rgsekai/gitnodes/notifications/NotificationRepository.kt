package moe.rgsekai.gitnodes.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.ui.MainActivity
import moe.rgsekai.gitnodes.webview.UrlRouter
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class NotificationFeedResult(
    val items: List<NotificationItem>,
    val hasActiveWorkflows: Boolean,
    val apiConfigured: Boolean,
    val rateLimited: Boolean = false
)

data class WorkflowArtifactItem(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val requiresAuthHeader: Boolean
)

class NotificationRepository(
    private val context: Context,
    private val configStore: ConfigStore
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val knownWorkflowStates = ConcurrentHashMap<String, String>()
    private val etagCache = ConcurrentHashMap<String, CachedHttpEntry>()
    private val seenPrefs = context.getSharedPreferences(PREFS_SEEN, Context.MODE_PRIVATE)

    private data class CachedHttpEntry(
        val etag: String,
        val body: String
    )
    @Volatile private var cachedRepoScopeKey: String = ""
    @Volatile private var cachedRepoList: List<String> = emptyList()
    @Volatile private var cachedRepoFetchedAtMs: Long = 0L

    init {
        ensureNotificationChannel()
    }

    fun fetchUserRepositories(callback: (List<String>) -> Unit) {
        val config = configStore.getConfig()
        val token = configStore.apiToken
        val username = configStore.profileUsername

        val apiUri = when {
            token.isNotBlank() -> config.buildAuthUserReposApiUri()
            username.isNotBlank() -> config.buildUserReposApiUri(username)
            else -> null
        }

        if (apiUri == null) {
            mainHandler.post { callback(emptyList()) }
            return
        }

        executor.execute {
            val body = httpGet(apiUri, token)
            val repos = if (body != null) parseRepoFullNames(body) else emptyList()
            mainHandler.post { callback(repos) }
        }
    }

    fun markInboxThreadAsRead(itemId: String, callback: (Boolean) -> Unit) {
        if (!itemId.startsWith("inbox_")) {
            mainHandler.post { callback(false) }
            return
        }
        val threadId = itemId.removePrefix("inbox_").trim()
        val token = configStore.apiToken
        val uri = configStore.getConfig().buildMarkThreadReadApiUri(threadId)
        if (threadId.isEmpty() || token.isBlank() || uri == null) {
            mainHandler.post { callback(false) }
            return
        }
        executor.execute {
            var connection: HttpURLConnection? = null
            val ok = try {
                connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PATCH"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
                    setRequestProperty("Authorization", "Bearer $token")
                }
                connection.responseCode in 200..299
            } catch (_: Exception) {
                false
            } finally {
                connection?.disconnect()
            }
            mainHandler.post { callback(ok) }
        }
    }

    fun rerunWorkflowRun(slug: String, runId: String, callback: (Boolean) -> Unit) {
        val token = configStore.apiToken
        val uri = configStore.getConfig().buildWorkflowRerunApiUri(slug, runId)
        if (slug.isBlank() || runId.isBlank() || token.isBlank() || uri == null) {
            mainHandler.post { callback(false) }
            return
        }
        executor.execute {
            var connection: HttpURLConnection? = null
            val ok = try {
                connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setFixedLengthStreamingMode(0)
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
                    setRequestProperty("Authorization", "Bearer $token")
                }
                connection.responseCode in 200..299
            } catch (_: Exception) {
                false
            } finally {
                connection?.disconnect()
            }
            mainHandler.post { callback(ok) }
        }
    }

    fun fetchWorkflowArtifacts(
        slug: String,
        runId: String,
        callback: (List<WorkflowArtifactItem>) -> Unit
    ) {
        val config = configStore.getConfig()
        val token = configStore.apiToken
        if (slug.isBlank() || runId.isBlank() || !config.isConfigured()) {
            mainHandler.post { callback(emptyList()) }
            return
        }
        executor.execute {
            val apiItems = if (token.isNotBlank()) {
                val apiUri = config.buildWorkflowArtifactsApiUri(slug, runId)
                val body = apiUri?.let { httpGet(it, token) }
                if (body != null) parseArtifactsJson(body) else emptyList()
            } else {
                emptyList()
            }

            val resolved = if (apiItems.isNotEmpty()) {
                apiItems
            } else {
                fetchArtifactsFromWebSession(config, slug, runId)
            }
            mainHandler.post { callback(resolved) }
        }
    }

    private fun parseArtifactsJson(jsonBody: String): List<WorkflowArtifactItem> {
        return try {
            val root = JSONObject(jsonBody)
            val arr = root.optJSONArray("artifacts") ?: return emptyList()
            val out = ArrayList<WorkflowArtifactItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("expired", false)) continue
                val name = obj.optString("name", "").trim()
                val url = obj.optString("archive_download_url", "").trim()
                if (name.isEmpty() || url.isEmpty()) continue
                val sizeBytes = obj.optLong("size_in_bytes", 0L)
                out.add(
                    WorkflowArtifactItem(
                        name = "$name.zip",
                        downloadUrl = url,
                        sizeBytes = sizeBytes,
                        requiresAuthHeader = true
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchArtifactsFromWebSession(
        config: AppConfig,
        slug: String,
        runId: String
    ): List<WorkflowArtifactItem> {
        val (owner, repo) = config.parseRepoSlug(slug) ?: return emptyList()
        val runUri = Uri.Builder()
            .scheme("https")
            .encodedAuthority(config.baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .appendPath("runs")
            .appendPath(runId)
            .build()
        val html = fetchWebHtmlWithSessionCookies(runUri) ?: return emptyList()
        val out = mutableListOf<WorkflowArtifactItem>()
        val seenIds = mutableSetOf<String>()
        for (match in WEB_ARTIFACT_LINK_REGEX.findAll(html)) {
            val href = match.groupValues[1].trim()
            val artifactId = match.groupValues[2].trim()
            if (!seenIds.add(artifactId)) continue
            val rawName = cleanHtmlText(match.groupValues[3])
            val name = rawName.ifEmpty { "artifact_$artifactId" }
            val fileName = if (name.endsWith(".zip", ignoreCase = true)) name else "$name.zip"
            val downloadUri = config.buildPathUri(href) ?: continue
            out.add(
                WorkflowArtifactItem(
                    name = fileName,
                    downloadUrl = downloadUri.toString(),
                    sizeBytes = 0L,
                    requiresAuthHeader = false
                )
            )
        }
        return out
    }

    fun fetchAll(
        workflowsOnly: Boolean = false,
        callback: (NotificationFeedResult) -> Unit
    ) {
        executor.execute {
            val result = fetchAllSync(workflowsOnly)
            mainHandler.post { callback(result) }
        }
    }

    fun fetchAllSync(workflowsOnly: Boolean = false): NotificationFeedResult {
        if (!configStore.isNotificationsMasterEnabled) {
            return NotificationFeedResult(
                items = emptyList(),
                hasActiveWorkflows = false,
                apiConfigured = true
            )
        }

        val config = configStore.getConfig()
        if (config.apiHost.isBlank()) {
            return NotificationFeedResult(
                items = emptyList(),
                hasActiveWorkflows = false,
                apiConfigured = false
            )
        }

        val collected = mutableListOf<NotificationItem>()
        var hasActive = false
        var rateLimited = false
        val token = configStore.apiToken
        val watched = configStore.watchedRepos.distinct()
        val username = configStore.profileUsername
        val scopeKey = "${token.hashCode()}|$username"
        val now = System.currentTimeMillis()
        val repos = when {
            watched.isNotEmpty() -> watched.take(5)
            scopeKey == cachedRepoScopeKey &&
                cachedRepoList.isNotEmpty() &&
                (now - cachedRepoFetchedAtMs) < REPOS_CACHE_TTL_MS -> cachedRepoList
            token.isNotBlank() -> fetchAuthenticatedUserReposSync(config, token) {
                rateLimited = true
            }.take(15).also {
                if (it.isNotEmpty()) {
                    cachedRepoScopeKey = scopeKey
                    cachedRepoList = it
                    cachedRepoFetchedAtMs = now
                }
            }
            username.isNotBlank() -> fetchPublicUserReposSync(config, username) {
                rateLimited = true
            }.take(4).also {
                if (it.isNotEmpty()) {
                    cachedRepoScopeKey = scopeKey
                    cachedRepoList = it
                    cachedRepoFetchedAtMs = now
                }
            }
            else -> emptyList()
        }

        if (configStore.isLiveWorkflowsEnabled) {
            val workflowRepoLimit = if (token.isBlank() && workflowsOnly) 2 else repos.size
            for (slug in repos.take(workflowRepoLimit)) {
                var repoRateLimited = false
                val runs = fetchWorkflowRuns(config, slug, token) {
                    rateLimited = true
                    repoRateLimited = true
                }
                val resolvedRuns = if (runs.isEmpty() && repoRateLimited && token.isBlank()) {
                    fetchWorkflowRunsFromWebSession(config, slug)
                } else {
                    runs
                }
                for (item in resolvedRuns) {
                    if (item.status == NotificationStatus.IN_PROGRESS || item.status == NotificationStatus.QUEUED) {
                        hasActive = true
                    }
                    collected.add(item)
                }
            }
        }

        if (!workflowsOnly) {
            val detailRepoLimit = if (token.isBlank()) 2 else 6
            if (configStore.isIssuesNotifEnabled || configStore.isPrNotifEnabled || configStore.isOtherNotificationsEnabled) {
                if (token.isNotBlank()) {
                    val inbox = fetchInboxNotifications(config, token)
                    collected.addAll(inbox)
                } else {
                    collected.addAll(fetchNotificationsFromWebSession(config))
                }
            }

            if (configStore.isIssuesNotifEnabled || configStore.isPrNotifEnabled || configStore.isOtherNotificationsEnabled) {
                for (slug in repos.take(detailRepoLimit)) {
                    collected.addAll(fetchRepoEvents(config, slug, token))
                }
            }

            if (configStore.isOtherNotificationsEnabled) {
                for (slug in repos.take(detailRepoLimit)) {
                    collected.addAll(fetchRepoCommits(config, slug, token))
                }
            }

            if (configStore.isReleaseAlertsEnabled) {
                for (slug in repos.take(detailRepoLimit)) {
                    fetchLatestRelease(config, slug, token)?.let { collected.add(it) }
                }
            }
        }

        val sorted = collected
            .distinctBy { it.id }
            .sortedByDescending { it.timestamp }

        notifyNewItemsIfInitialized(sorted)

        val latestWorkflow = sorted.firstOrNull { it.category == NotificationCategory.WORKFLOW }
        if (latestWorkflow != null) {
            moe.rgsekai.gitnodes.widget.CiStatusWidgetProvider.saveSummary(
                context,
                latestWorkflow.title,
                latestWorkflow.subtitle
            )
        }

        return NotificationFeedResult(
            items = sorted,
            hasActiveWorkflows = hasActive,
            apiConfigured = true,
            rateLimited = rateLimited && sorted.isEmpty()
        )
    }

    private fun notifyNewItemsIfInitialized(items: List<NotificationItem>) {
        if (items.isEmpty()) return
        val initialized = seenPrefs.getBoolean(KEY_SEEN_INITIALIZED, false)
        val existingSet = seenPrefs.getStringSet(KEY_SEEN_IDS, emptySet()).orEmpty()

        if (initialized) {
            var posted = 0
            for (item in items) {
                if (posted >= 3) break
                if (item.id in existingSet) continue
                if (item.status == NotificationStatus.IN_PROGRESS || item.status == NotificationStatus.QUEUED) {
                    continue
                }
                val categoryAllowed = when (item.category) {
                    NotificationCategory.WORKFLOW -> configStore.isLiveWorkflowsEnabled
                    NotificationCategory.ISSUE -> configStore.isIssuesNotifEnabled
                    NotificationCategory.PULL_REQUEST -> configStore.isPrNotifEnabled
                    NotificationCategory.RELEASE -> configStore.isReleaseAlertsEnabled
                    NotificationCategory.COMMIT,
                    NotificationCategory.INBOX,
                    NotificationCategory.EVENT -> configStore.isOtherNotificationsEnabled
                }
                if (!categoryAllowed) continue

                postLocalNotification(
                    id = item.id.hashCode(),
                    title = item.title,
                    body = item.subtitle,
                    targetUri = item.targetUri,
                    ongoing = false
                )
                posted++
            }
        }

        val merged = (items.map { it.id } + existingSet).distinct().take(80).toSet()
        seenPrefs.edit()
            .putBoolean(KEY_SEEN_INITIALIZED, true)
            .putStringSet(KEY_SEEN_IDS, merged)
            .apply()
    }

    private fun fetchAuthenticatedUserReposSync(
        config: AppConfig,
        token: String,
        onRateLimited: () -> Unit = {}
    ): List<String> {
        val apiUri = config.buildAuthUserReposApiUri() ?: return emptyList()
        val body = httpGet(apiUri, token, onRateLimited) ?: return emptyList()
        return parseRepoFullNames(body)
    }

    private fun fetchPublicUserReposSync(
        config: AppConfig,
        username: String,
        onRateLimited: () -> Unit = {}
    ): List<String> {
        val apiUri = config.buildUserReposApiUri(username) ?: return emptyList()
        val body = httpGet(apiUri, "", onRateLimited) ?: return emptyList()
        return parseRepoFullNames(body)
    }

    private fun parseRepoFullNames(body: String): List<String> {
        return try {
            val arr = JSONArray(body)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val fullName = obj.optString("full_name", "").trim()
                    if (fullName.isNotEmpty()) add(fullName)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchWorkflowRuns(
        config: AppConfig,
        slug: String,
        token: String,
        onRateLimited: () -> Unit = {}
    ): List<NotificationItem> {
        val apiUri = config.buildWorkflowRunsApiUri(slug) ?: return emptyList()
        val body = httpGet(apiUri, token, onRateLimited) ?: return emptyList()
        return try {
            val root = JSONObject(body)
            val runs = root.optJSONArray("workflow_runs") ?: return emptyList()
            buildList {
                for (i in 0 until runs.length()) {
                    val run = runs.optJSONObject(i) ?: continue
                    val id = run.optLong("id", 0L).toString()
                    val name = run.optString("name", "Workflow").ifBlank { "Workflow" }
                    val displayTitle = run.optString("display_title", "").trim()
                    val runNumber = run.optInt("run_number", 0)
                    val branch = run.optString("head_branch", "")
                    val shortSha = run.optString("head_sha", "").take(7)
                    val actor = run.optJSONObject("actor")?.optString("login", "").orEmpty()
                    val rawStatus = run.optString("status", "")
                    val conclusion = run.optString("conclusion", "")
                    val updatedAt = run.optString("updated_at", "")
                    val htmlUrl = run.optString("html_url", "")
                    val targetUri = parseSafeUri(htmlUrl) ?: config.buildActionsPageUri(slug)

                    val mappedStatus = when {
                        rawStatus == "in_progress" -> NotificationStatus.IN_PROGRESS
                        rawStatus == "queued" || rawStatus == "waiting" || rawStatus == "pending" ->
                            NotificationStatus.QUEUED
                        conclusion == "success" -> NotificationStatus.SUCCESS
                        conclusion == "failure" || conclusion == "timed_out" || conclusion == "cancelled" ->
                            NotificationStatus.FAILURE
                        else -> NotificationStatus.INFO
                    }

                    val stateKey = "$slug:$id"
                    val previousState = knownWorkflowStates.put(stateKey, "$rawStatus:$conclusion")
                    if (mappedStatus == NotificationStatus.IN_PROGRESS || mappedStatus == NotificationStatus.QUEUED) {
                        val stepProgress = if (mappedStatus == NotificationStatus.IN_PROGRESS) {
                            fetchWorkflowStepProgress(config, slug, id, token)
                        } else {
                            null
                        }
                        val bodyText = when {
                            stepProgress != null -> context.getString(
                                R.string.notif_workflow_running_steps,
                                stepProgress.currentStepName,
                                stepProgress.completedSteps,
                                stepProgress.totalSteps
                            )
                            mappedStatus == NotificationStatus.QUEUED -> context.getString(
                                R.string.notif_workflow_queued,
                                branch.ifBlank { slug }
                            )
                            else -> branch.ifBlank { slug }
                        }
                        postLocalNotification(
                            id = stateKey.hashCode(),
                            title = "$slug • $name",
                            body = bodyText,
                            targetUri = targetUri,
                            ongoing = true,
                            progressMax = stepProgress?.totalSteps ?: 0,
                            progressCurrent = stepProgress?.completedSteps ?: 0,
                            indeterminate = stepProgress == null || stepProgress.totalSteps == 0
                        )
                    } else if (previousState != null &&
                        (previousState.startsWith("in_progress") || previousState.startsWith("queued")) &&
                        rawStatus == "completed"
                    ) {
                        postLocalNotification(
                            id = stateKey.hashCode(),
                            title = "$slug • $name",
                            body = if (conclusion == "success") {
                                context.getString(R.string.notif_workflow_succeeded, branch)
                            } else {
                                context.getString(R.string.notif_workflow_finished, conclusion.ifBlank { rawStatus }, branch)
                            },
                            targetUri = targetUri,
                            ongoing = false
                        )
                    }

                    val statusLabel = when (mappedStatus) {
                        NotificationStatus.IN_PROGRESS -> "LIVE"
                        NotificationStatus.QUEUED -> "QUEUED"
                        NotificationStatus.SUCCESS -> "PASSED"
                        NotificationStatus.FAILURE -> conclusion.uppercase().ifBlank { "FAILED" }
                        else -> rawStatus.uppercase()
                    }

                    val runLabel = if (runNumber > 0) "$name #$runNumber" else name
                    val titleText = displayTitle.ifBlank { runLabel }
                    val subtitleParts = buildList {
                        add(statusLabel)
                        add(runLabel)
                        add(if (branch.isNotBlank()) "$slug ($branch)" else slug)
                        if (shortSha.isNotBlank()) add(shortSha)
                        if (actor.isNotBlank()) add(actor)
                    }

                    add(
                        NotificationItem(
                            id = "wf_$stateKey",
                            category = NotificationCategory.WORKFLOW,
                            status = mappedStatus,
                            title = titleText,
                            subtitle = subtitleParts.joinToString(" • "),
                            repoSlug = slug,
                            timestamp = updatedAt,
                            targetUri = targetUri
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchInboxNotifications(config: AppConfig, token: String): List<NotificationItem> {
        val apiUri = config.buildNotificationsApiUri() ?: return emptyList()
        val body = httpGet(apiUri, token) ?: return emptyList()
        return try {
            val arr = JSONArray(body)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", i.toString())
                    val unread = obj.optBoolean("unread", false)
                    val reason = obj.optString("reason", "notification")
                    val updatedAt = obj.optString("updated_at", "")
                    val subject = obj.optJSONObject("subject")
                    val title = subject?.optString("title", "Notification").orEmpty()
                    val type = subject?.optString("type", "").orEmpty()
                    val subjectApiUrl = subject?.optString("url", "").orEmpty()
                    val repo = obj.optJSONObject("repository")?.optString("full_name", "").orEmpty()
                    val targetUri = convertApiSubjectToWebUri(config, subjectApiUrl, repo)
                        ?: config.buildPathUri(config.navPaths.notifications)

                    val category = when (type.lowercase()) {
                        "issue" -> NotificationCategory.ISSUE
                        "pullrequest" -> NotificationCategory.PULL_REQUEST
                        else -> NotificationCategory.INBOX
                    }
                    val enabled = when (category) {
                        NotificationCategory.ISSUE -> configStore.isIssuesNotifEnabled
                        NotificationCategory.PULL_REQUEST -> configStore.isPrNotifEnabled
                        else -> configStore.isOtherNotificationsEnabled
                    }
                    if (!enabled) continue

                    add(
                        NotificationItem(
                            id = "inbox_$id",
                            category = category,
                            status = if (unread) NotificationStatus.UNREAD else NotificationStatus.INFO,
                            title = title.ifBlank { reason },
                            subtitle = listOfNotNull(
                                type.takeIf { it.isNotBlank() },
                                repo.takeIf { it.isNotBlank() },
                                reason.takeIf { it.isNotBlank() }
                            ).joinToString(" • "),
                            repoSlug = repo,
                            timestamp = updatedAt,
                            targetUri = targetUri
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchRepoEvents(
        config: AppConfig,
        slug: String,
        token: String
    ): List<NotificationItem> {
        val apiUri = config.buildRepoEventsApiUri(slug) ?: return emptyList()
        val body = httpGet(apiUri, token) ?: return emptyList()
        return try {
            val arr = JSONArray(body)
            buildList {
                for (i in 0 until minOf(arr.length(), 10)) {
                    val ev = arr.optJSONObject(i) ?: continue
                    val id = ev.optString("id", "$slug-$i")
                    val rawType = ev.optString("type", "Event")
                    val type = rawType.removeSuffix("Event")
                    val actor = ev.optJSONObject("actor")?.optString("login", "").orEmpty()
                    val createdAt = ev.optString("created_at", "")
                    val payload = ev.optJSONObject("payload")
                    val action = payload?.optString("action", "").orEmpty()
                    val detail = payload?.optJSONObject("issue")?.optString("title")
                        ?: payload?.optJSONObject("pull_request")?.optString("title")
                        ?: ""

                    val category = when {
                        rawType.contains("Issue", ignoreCase = true) -> NotificationCategory.ISSUE
                        rawType.contains("PullRequest", ignoreCase = true) -> NotificationCategory.PULL_REQUEST
                        else -> NotificationCategory.EVENT
                    }
                    val enabled = when (category) {
                        NotificationCategory.ISSUE -> configStore.isIssuesNotifEnabled
                        NotificationCategory.PULL_REQUEST -> configStore.isPrNotifEnabled
                        else -> configStore.isOtherNotificationsEnabled
                    }
                    if (!enabled) continue

                    add(
                        NotificationItem(
                            id = "ev_$id",
                            category = category,
                            status = NotificationStatus.INFO,
                            title = if (detail.isNotBlank()) "$type: $detail" else "$type on $slug",
                            subtitle = listOfNotNull(
                                actor.takeIf { it.isNotBlank() },
                                action.takeIf { it.isNotBlank() },
                                slug
                            ).joinToString(" • "),
                            repoSlug = slug,
                            timestamp = createdAt,
                            targetUri = config.buildRepoUri(slug)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchRepoCommits(
        config: AppConfig,
        slug: String,
        token: String
    ): List<NotificationItem> {
        val apiUri = config.buildRepoCommitsApiUri(slug) ?: return emptyList()
        val body = httpGet(apiUri, token) ?: return emptyList()
        return try {
            val arr = JSONArray(body)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val sha = item.optString("sha", "")
                    val shortSha = sha.take(7)
                    val commit = item.optJSONObject("commit") ?: continue
                    val message = commit.optString("message", "").lineSequence().firstOrNull().orEmpty().trim()
                    val authorObj = commit.optJSONObject("author")
                    val author = item.optJSONObject("author")?.optString("login")
                        ?.takeIf { it.isNotBlank() }
                        ?: authorObj?.optString("name").orEmpty()
                    val date = authorObj?.optString("date", "").orEmpty()
                    val htmlUrl = item.optString("html_url", "")
                    val targetUri = parseSafeUri(htmlUrl) ?: config.buildRepoUri(slug)

                    add(
                        NotificationItem(
                            id = "cmt_${slug}_$sha",
                            category = NotificationCategory.COMMIT,
                            status = NotificationStatus.INFO,
                            title = message.ifBlank { "Commit $shortSha" },
                            subtitle = listOfNotNull(
                                shortSha.takeIf { it.isNotBlank() },
                                author.takeIf { it.isNotBlank() },
                                slug
                            ).joinToString(" • "),
                            repoSlug = slug,
                            timestamp = date,
                            targetUri = targetUri
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun fetchLatestRelease(
        config: AppConfig,
        slug: String,
        token: String
    ): NotificationItem? {
        val apiUri = config.buildLatestReleaseApiUri(slug) ?: return null
        val body = httpGet(apiUri, token) ?: return null
        return try {
            val obj = JSONObject(body)
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null
            val name = obj.optString("name", tag).ifBlank { tag }
            val publishedAt = obj.optString("published_at", "")
            val htmlUrl = obj.optString("html_url", "")
            val targetUri = parseSafeUri(htmlUrl) ?: config.buildReleasesPageUri(slug)

            NotificationItem(
                id = "rel_${slug}_$tag",
                category = NotificationCategory.RELEASE,
                status = NotificationStatus.SUCCESS,
                title = "$slug $tag",
                subtitle = "Release • $name",
                repoSlug = slug,
                timestamp = publishedAt,
                targetUri = targetUri
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(uri: Uri, token: String, onRateLimited: () -> Unit = {}): String? {
        val cacheKey = "${token.hashCode()}|$uri"
        val cached = etagCache[cacheKey]
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
                if (cached != null) {
                    setRequestProperty("If-None-Match", cached.etag)
                }
            }
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                return cached?.body
            }
            if (code == 403 || code == 429) {
                onRateLimited()
                return cached?.body
            }
            if (code !in 200..299) {
                return null
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val etag = connection.getHeaderField("ETag")?.trim()
            if (!etag.isNullOrEmpty()) {
                etagCache[cacheKey] = CachedHttpEntry(etag = etag, body = body)
            }
            body
        } catch (_: Exception) {
            cached?.body
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchWebHtmlWithSessionCookies(uri: Uri): String? {
        val cookieHeader = try {
            CookieManager.getInstance().getCookie(uri.toString())
        } catch (_: Exception) {
            null
        }
        if (cookieHeader.isNullOrBlank()) return null

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("Cookie", cookieHeader)
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
            }
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun fetchNotificationsFromWebSession(config: AppConfig): List<NotificationItem> {
        val uri = config.buildPathUri("notifications") ?: return emptyList()
        val html = fetchWebHtmlWithSessionCookies(uri) ?: return emptyList()
        val items = mutableListOf<NotificationItem>()
        val liMatches = WEB_NOTIF_ITEM_REGEX.findAll(html).take(25)
        for (match in liMatches) {
            val block = match.value
            val linkMatch = WEB_NOTIF_LINK_REGEX.find(block) ?: continue
            val href = linkMatch.groupValues[1].trim()
            val rawTitle = linkMatch.groupValues[2]
            val title = cleanHtmlText(rawTitle)
            if (title.isEmpty()) continue

            val pathSegments = href.trimStart('/').split("/").filter { it.isNotEmpty() }
            if (pathSegments.size < 2) continue
            val repoSlug = "${pathSegments[0]}/${pathSegments[1]}"
            val category = when {
                href.contains("/pull/") -> NotificationCategory.PULL_REQUEST
                href.contains("/issues/") -> NotificationCategory.ISSUE
                href.contains("/actions/") -> NotificationCategory.WORKFLOW
                href.contains("/releases/") -> NotificationCategory.RELEASE
                else -> NotificationCategory.INBOX
            }
            if (category == NotificationCategory.ISSUE && !configStore.isIssuesNotifEnabled) continue
            if (category == NotificationCategory.PULL_REQUEST && !configStore.isPrNotifEnabled) continue
            if ((category == NotificationCategory.INBOX || category == NotificationCategory.RELEASE) &&
                !configStore.isOtherNotificationsEnabled
            ) continue

            val isUnread = block.contains("notification-unread", ignoreCase = true)
            val status = if (isUnread) NotificationStatus.UNREAD else NotificationStatus.INFO
            val threadId = WEB_NOTIF_ID_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim()
                ?: href.hashCode().toString()
            val datetime = WEB_DATETIME_REGEX.find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val timestamp = datetime.ifEmpty { java.time.Instant.now().toString() }
            val targetUri = config.buildPathUri(href)

            items.add(
                NotificationItem(
                    id = "web_inbox_$threadId",
                    category = category,
                    status = status,
                    title = title,
                    subtitle = "$repoSlug • Web session",
                    repoSlug = repoSlug,
                    timestamp = timestamp,
                    targetUri = targetUri
                )
            )
        }
        return items
    }

    private fun fetchWorkflowRunsFromWebSession(config: AppConfig, slug: String): List<NotificationItem> {
        val actionsUri = config.buildActionsPageUri(slug) ?: return emptyList()
        val html = fetchWebHtmlWithSessionCookies(actionsUri) ?: return emptyList()
        val items = mutableListOf<NotificationItem>()
        val seenRunIds = mutableSetOf<String>()
        val runMatches = WEB_WORKFLOW_RUN_REGEX.findAll(html)
        for (match in runMatches) {
            if (items.size >= 10) break
            val runId = match.groupValues[1].trim()
            if (!seenRunIds.add(runId)) continue
            val title = cleanHtmlText(match.groupValues[2])
            if (title.isEmpty()) continue

            val startIdx = (match.range.first - 600).coerceAtLeast(0)
            val endIdx = (match.range.last + 400).coerceAtMost(html.length)
            val contextSlice = html.substring(startIdx, endIdx).lowercase()
            val status = when {
                contextSlice.contains("in progress") || contextSlice.contains("in_progress") -> NotificationStatus.IN_PROGRESS
                contextSlice.contains("queued") || contextSlice.contains("waiting") -> NotificationStatus.QUEUED
                contextSlice.contains("failed") || contextSlice.contains("failure") -> NotificationStatus.FAILURE
                contextSlice.contains("cancelled") -> NotificationStatus.INFO
                else -> NotificationStatus.SUCCESS
            }
            val datetime = WEB_DATETIME_REGEX.find(html.substring(match.range.first, endIdx))
                ?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val timestamp = datetime.ifEmpty { java.time.Instant.now().toString() }
            val targetUri = Uri.Builder()
                .scheme("https")
                .encodedAuthority(config.baseHost)
                .appendPath(slug.substringBefore('/'))
                .appendPath(slug.substringAfter('/'))
                .appendPath("actions")
                .appendPath("runs")
                .appendPath(runId)
                .build()

            items.add(
                NotificationItem(
                    id = "wf_web_${slug}_$runId",
                    category = NotificationCategory.WORKFLOW,
                    status = status,
                    title = title,
                    subtitle = "$slug • Web session",
                    repoSlug = slug,
                    timestamp = timestamp,
                    targetUri = targetUri
                )
            )
        }
        return items
    }

    private fun cleanHtmlText(rawHtml: String): String {
        val stripped = rawHtml.replace(HTML_TAG_REGEX, " ")
        return HtmlCompat.fromHtml(stripped, HtmlCompat.FROM_HTML_MODE_LEGACY)
            .toString()
            .replace(WHITESPACE_REGEX, " ")
            .trim()
    }

    private fun convertApiSubjectToWebUri(
        config: AppConfig,
        subjectApiUrl: String,
        repoSlug: String
    ): Uri? {
        if (!config.isConfigured() || subjectApiUrl.isBlank()) return null
        val path = Uri.parse(subjectApiUrl).path?.trimStart('/') ?: return null
        // Convert /repos/{owner}/{repo}/issues/{num} or /pulls/{num} or /commits/{sha}
        val segments = path.split("/").filter { it.isNotEmpty() }
        if (segments.size >= 5 && segments[0] == "repos") {
            val owner = segments[1]
            val repo = segments[2]
            val resource = when (segments[3]) {
                "pulls" -> "pull"
                "commits" -> "commit"
                else -> segments[3]
            }
            val id = segments[4]
            return Uri.Builder()
                .scheme("https")
                .encodedAuthority(config.baseHost)
                .appendPath(owner)
                .appendPath(repo)
                .appendPath(resource)
                .appendPath(id)
                .build()
        }
        return if (repoSlug.isNotBlank()) config.buildRepoUri(repoSlug) else null
    }

    private fun parseSafeUri(raw: String): Uri? {
        if (raw.isBlank()) return null
        val parsed = Uri.parse(raw)
        return if (UrlRouter.isSafeWebUri(parsed)) parsed else null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.notif_channel_desc)
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(channel)
        }
    }

    private data class StepProgress(
        val completedSteps: Int,
        val totalSteps: Int,
        val currentStepName: String
    )

    private fun fetchWorkflowStepProgress(
        config: AppConfig,
        slug: String,
        runId: String,
        token: String
    ): StepProgress? {
        val jobsUri = config.buildWorkflowJobsApiUri(slug, runId) ?: return null
        val body = httpGet(jobsUri, token) ?: return null
        return try {
            val root = JSONObject(body)
            val jobs = root.optJSONArray("jobs") ?: return null
            var totalSteps = 0
            var completedSteps = 0
            var activeStepName = ""
            for (i in 0 until jobs.length()) {
                val job = jobs.optJSONObject(i) ?: continue
                val steps = job.optJSONArray("steps") ?: continue
                for (j in 0 until steps.length()) {
                    val step = steps.optJSONObject(j) ?: continue
                    totalSteps++
                    val status = step.optString("status", "")
                    if (status == "completed") {
                        completedSteps++
                    } else if (status == "in_progress" && activeStepName.isEmpty()) {
                        activeStepName = step.optString("name", "")
                    }
                }
            }
            if (totalSteps <= 0) return null
            StepProgress(
                completedSteps = completedSteps,
                totalSteps = totalSteps,
                currentStepName = activeStepName.ifBlank { "Running" }
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun postLocalNotification(
        id: Int,
        title: String,
        body: String,
        targetUri: Uri?,
        ongoing: Boolean = false,
        progressMax: Int = 0,
        progressCurrent: Int = 0,
        indeterminate: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val intent = Intent(Intent.ACTION_VIEW, targetUri, context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            id,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_notifications)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(pendingIntent)

        if (ongoing) {
            builder.setProgress(progressMax, progressCurrent, indeterminate)
        } else {
            builder.setProgress(0, 0, false)
        }

        NotificationManagerCompat.from(context).notify(id, builder.build())
    }

    companion object {
        const val CHANNEL_ID = "gitnodes_live_events"
        private const val REPOS_CACHE_TTL_MS = 300_000L
        private const val PREFS_SEEN = "gitnodes_notif_seen"
        private const val KEY_SEEN_INITIALIZED = "seen_initialized"
        private const val KEY_SEEN_IDS = "seen_ids"
        private val WEB_NOTIF_ITEM_REGEX = Regex(
            "<li[^>]*class=\"[^\"]*notifications-list-item[^\"]*\"[\\s\\S]*?</li>",
            RegexOption.IGNORE_CASE
        )
        private val WEB_NOTIF_LINK_REGEX = Regex(
            "<a[^>]*href=\"(/[^\"#?]+(?:/issues/|/pull/|/discussions/|/actions/|/releases/)[^\"#?]*)\"[^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        private val WEB_NOTIF_ID_REGEX = Regex("data-notification-id=\"([^\"]+)\"")
        private val WEB_DATETIME_REGEX = Regex("datetime=\"([^\"]+)\"")
        private val WEB_WORKFLOW_RUN_REGEX = Regex(
            "href=\"/[^/]+/[^/]+/actions/runs/(\\d+)\"[^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        private val WEB_ARTIFACT_LINK_REGEX = Regex(
            "href=\"(/[^\"#?]+/actions/runs/\\d+/artifacts/(\\d+))\"[^>]*>([\\s\\S]*?)</a>",
            RegexOption.IGNORE_CASE
        )
        private val HTML_TAG_REGEX = Regex("<[^>]+>")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
