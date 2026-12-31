package moe.rgsekai.gitnodes.config

import android.net.Uri
import org.json.JSONObject

data class NavPaths(
    val home: String = "",
    val repos: String = "repos",
    val issues: String = "issues",
    val pullRequests: String = "pulls",
    val discussions: String = "discussions",
    val organizations: String = "settings/organizations",
    val starred: String = "stars",
    val projects: String = "projects",
    val gists: String = "gist",
    val codespaces: String = "codespaces",
    val copilot: String = "copilot",
    val newRepo: String = "new",
    val notifications: String = "notifications",
    val newIssue: String = "issues/new",
    val explore: String = "explore",
    val search: String = "search",
    val profile: String = ""
) {
    fun toJsonString(): String {
        return JSONObject().apply {
            put("home", home)
            put("repos", repos)
            put("issues", issues)
            put("pullRequests", pullRequests)
            put("discussions", discussions)
            put("organizations", organizations)
            put("starred", starred)
            put("projects", projects)
            put("gists", gists)
            put("codespaces", codespaces)
            put("copilot", copilot)
            put("newRepo", newRepo)
            put("notifications", notifications)
            put("newIssue", newIssue)
            put("explore", explore)
            put("search", search)
            put("profile", profile)
        }.toString()
    }

    companion object {
        fun parse(raw: String?): NavPaths {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return NavPaths()

            if (trimmed.startsWith("{")) {
                return try {
                    val obj = JSONObject(trimmed)
                    val d = NavPaths()
                    NavPaths(
                        home = cleanPath(obj.optString("home", d.home)),
                        repos = cleanPath(obj.optString("repos", d.repos)),
                        issues = cleanPath(obj.optString("issues", d.issues)),
                        pullRequests = cleanPath(obj.optString("pullRequests", d.pullRequests)),
                        discussions = cleanPath(obj.optString("discussions", d.discussions)),
                        organizations = cleanPath(obj.optString("organizations", d.organizations)),
                        starred = cleanPath(obj.optString("starred", d.starred)),
                        projects = cleanPath(obj.optString("projects", d.projects)),
                        gists = cleanPath(obj.optString("gists", d.gists)),
                        codespaces = cleanPath(obj.optString("codespaces", d.codespaces)),
                        copilot = cleanPath(obj.optString("copilot", d.copilot)),
                        newRepo = cleanPath(obj.optString("newRepo", d.newRepo)),
                        notifications = cleanPath(obj.optString("notifications", d.notifications)),
                        newIssue = cleanPath(obj.optString("newIssue", d.newIssue)),
                        explore = cleanPath(obj.optString("explore", d.explore)),
                        search = cleanPath(obj.optString("search", d.search)),
                        profile = cleanPath(obj.optString("profile", d.profile))
                    )
                } catch (_: Exception) {
                    NavPaths()
                }
            }

            val parts = trimmed.split(",").map { cleanPath(it) }
            val defaults = NavPaths()
            return NavPaths(
                home = parts.getOrNull(0) ?: defaults.home,
                repos = parts.getOrNull(1)?.ifEmpty { defaults.repos } ?: defaults.repos,
                issues = parts.getOrNull(2)?.ifEmpty { defaults.issues } ?: defaults.issues,
                notifications = parts.getOrNull(3)?.ifEmpty { defaults.notifications } ?: defaults.notifications,
                newIssue = parts.getOrNull(4)?.ifEmpty { defaults.newIssue } ?: defaults.newIssue,
                profile = parts.getOrNull(5)?.ifEmpty { defaults.profile } ?: defaults.profile
            )
        }

        fun cleanPath(input: String): String {
            val trimmed = input.trim()
            val lower = trimmed.lowercase()
            if (lower.startsWith("javascript:") ||
                lower.startsWith("data:") ||
                lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("http:") ||
                lower.startsWith("https:") ||
                trimmed.startsWith("//")
            ) {
                return ""
            }
            return trimmed.trimStart('/')
        }
    }
}

data class AppConfig(
    val scheme: String,
    val baseHost: String,
    val allowedHosts: Set<String>,
    val docsHost: String,
    val apiHost: String,
    val repoSlug: String,
    val navPaths: NavPaths,
    val bannerSelectors: List<String>
) {
    fun isConfigured(): Boolean =
        scheme.equals("https", ignoreCase = true) && baseHost.isNotBlank()

    fun baseUri(): Uri? {
        if (!isConfigured()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .build()
    }

    fun baseOrigin(): String? {
        val uri = baseUri() ?: return null
        return uri.toString().trimEnd('/')
    }

    fun buildPathUri(relativePath: String): Uri? {
        if (!isConfigured()) return null
        val cleaned = NavPaths.cleanPath(relativePath)
        val builder = Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)

        if (cleaned.isEmpty()) {
            return builder.build()
        }

        val querySplit = cleaned.split("?", limit = 2)
        val pathPart = querySplit[0].trimStart('/')
        if (pathPart.isNotEmpty()) {
            pathPart.split("/")
                .filter { it.isNotEmpty() }
                .forEach { segment -> builder.appendPath(segment) }
        }
        if (querySplit.size == 2 && querySplit[1].isNotEmpty()) {
            builder.encodedQuery(querySplit[1])
        }
        return builder.build()
    }

    fun buildSearchUri(query: String, searchType: String? = null): Uri? {
        if (!isConfigured()) return null
        val builder = buildPathUri(navPaths.search)?.buildUpon() ?: return null
        if (query.isNotBlank()) {
            builder.appendQueryParameter("q", query.trim())
        }
        if (!searchType.isNullOrBlank()) {
            builder.appendQueryParameter("type", searchType.trim())
        }
        return builder.build()
    }

    fun buildUserProfileUri(username: String): Uri? {
        if (!isConfigured()) return null
        val cleaned = username.trim().trimStart('@', '/')
        if (cleaned.isEmpty() || cleaned.contains("/")) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(cleaned)
            .build()
    }

    fun buildSearchRepositoriesApiUri(query: String, perPage: Int = 10): Uri? {
        if (apiHost.isBlank() || query.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("search")
            .appendPath("repositories")
            .appendQueryParameter("q", query.trim())
            .appendQueryParameter("per_page", perPage.coerceIn(1, 30).toString())
            .build()
    }

    fun buildSearchUsersApiUri(query: String, perPage: Int = 10): Uri? {
        if (apiHost.isBlank() || query.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("search")
            .appendPath("users")
            .appendQueryParameter("q", query.trim())
            .appendQueryParameter("per_page", perPage.coerceIn(1, 30).toString())
            .build()
    }

    fun buildCopilotUri(prompt: String): Uri? {
        if (!isConfigured()) return null
        val builder = buildPathUri(navPaths.copilot)?.buildUpon() ?: return null
        if (prompt.isNotBlank()) {
            builder.appendQueryParameter("prompt", prompt.trim())
        }
        return builder.build()
    }

    fun parseRepoSlug(slug: String = repoSlug): Pair<String, String>? {
        val parts = slug.trim().split("/")
        if (parts.size != 2) return null
        val owner = parts[0].trim()
        val repo = parts[1].trim()
        if (owner.isEmpty() || repo.isEmpty()) return null
        return owner to repo
    }

    fun buildRepoUri(slug: String = repoSlug): Uri? {
        if (!isConfigured()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .build()
    }

    fun buildReleasesPageUri(slug: String = repoSlug): Uri? {
        if (!isConfigured()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("releases")
            .build()
    }

    fun buildActionsPageUri(slug: String = repoSlug): Uri? {
        if (!isConfigured()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .build()
    }

    fun buildLatestReleaseApiUri(slug: String = repoSlug): Uri? {
        if (apiHost.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("releases")
            .appendPath("latest")
            .build()
    }

    fun buildWorkflowRunsApiUri(slug: String): Uri? {
        if (apiHost.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .appendPath("runs")
            .appendQueryParameter("per_page", "12")
            .build()
    }

    fun buildWorkflowJobsApiUri(slug: String, runId: String): Uri? {
        if (apiHost.isBlank() || runId.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .appendPath("runs")
            .appendPath(runId)
            .appendPath("jobs")
            .build()
    }

    fun buildWorkflowRerunApiUri(slug: String, runId: String): Uri? {
        if (apiHost.isBlank() || runId.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .appendPath("runs")
            .appendPath(runId)
            .appendPath("rerun")
            .build()
    }

    fun buildWorkflowArtifactsApiUri(slug: String, runId: String): Uri? {
        if (apiHost.isBlank() || runId.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("actions")
            .appendPath("runs")
            .appendPath(runId)
            .appendPath("artifacts")
            .build()
    }

    fun buildRepoEventsApiUri(slug: String): Uri? {
        if (apiHost.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("events")
            .appendQueryParameter("per_page", "12")
            .build()
    }

    fun buildRepoCommitsApiUri(slug: String): Uri? {
        if (apiHost.isBlank()) return null
        val (owner, repo) = parseRepoSlug(slug) ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("repos")
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("commits")
            .appendQueryParameter("per_page", "6")
            .build()
    }

    fun buildNotificationsApiUri(): Uri? {
        if (apiHost.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("notifications")
            .appendQueryParameter("all", "false")
            .build()
    }

    fun buildUserReposApiUri(username: String): Uri? {
        if (apiHost.isBlank() || username.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("users")
            .appendPath(username.trim())
            .appendPath("repos")
            .appendQueryParameter("sort", "updated")
            .appendQueryParameter("per_page", "20")
            .build()
    }

    fun buildAuthUserReposApiUri(): Uri? {
        if (apiHost.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("user")
            .appendPath("repos")
            .appendQueryParameter("sort", "updated")
            .appendQueryParameter("per_page", "20")
            .build()
    }

    fun buildUserStarredApiUri(username: String): Uri? {
        if (apiHost.isBlank() || username.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("users")
            .appendPath(username.trim())
            .appendPath("starred")
            .appendQueryParameter("per_page", "30")
            .build()
    }

    fun buildAuthUserStarredApiUri(): Uri? {
        if (apiHost.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("user")
            .appendPath("starred")
            .appendQueryParameter("per_page", "30")
            .build()
    }

    fun buildProfileUri(username: String): Uri? {
        if (!isConfigured()) return null
        val cleaned = username.trim().trimStart('/')
        return if (cleaned.isNotEmpty() && !cleaned.contains("/")) {
            Uri.Builder()
                .scheme("https")
                .encodedAuthority(baseHost)
                .appendPath(cleaned)
                .build()
        } else {
            buildPathUri(navPaths.profile)
        }
    }

    fun buildUserRepositoriesWebUri(username: String): Uri? {
        if (!isConfigured()) return null
        val cleaned = username.trim().trimStart('/')
        return if (cleaned.isNotEmpty() && !cleaned.contains("/")) {
            Uri.Builder()
                .scheme("https")
                .encodedAuthority(baseHost)
                .appendPath(cleaned)
                .appendQueryParameter("tab", "repositories")
                .build()
        } else {
            buildPathUri(navPaths.repos)
        }
    }

    fun buildDeviceCodeUri(): Uri? {
        if (!isConfigured()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath("login")
            .appendPath("device")
            .appendPath("code")
            .build()
    }

    fun buildDeviceAccessTokenUri(): Uri? {
        if (!isConfigured()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath("login")
            .appendPath("oauth")
            .appendPath("access_token")
            .build()
    }

    fun buildMarkThreadReadApiUri(threadId: String): Uri? {
        if (apiHost.isBlank() || threadId.isBlank()) return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(apiHost)
            .appendPath("notifications")
            .appendPath("threads")
            .appendPath(threadId.trim())
            .build()
    }

    fun canCheckUpdates(): Boolean = apiHost.isNotBlank() && parseRepoSlug() != null
}
