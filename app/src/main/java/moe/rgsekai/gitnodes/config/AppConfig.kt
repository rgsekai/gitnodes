package moe.rgsekai.gitnodes.config

import android.net.Uri
import org.json.JSONObject

data class NavPaths(
    val home: String = "",
    val repos: String = "repositories",
    val issues: String = "issues",
    val notifications: String = "notifications",
    val newIssue: String = "issues/new",
    val profile: String = "settings/profile"
) {
    fun toJsonString(): String {
        return JSONObject().apply {
            put("home", home)
            put("repos", repos)
            put("issues", issues)
            put("notifications", notifications)
            put("newIssue", newIssue)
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
                    NavPaths(
                        home = cleanPath(obj.optString("home", "")),
                        repos = cleanPath(obj.optString("repos", "repositories")),
                        issues = cleanPath(obj.optString("issues", "issues")),
                        notifications = cleanPath(obj.optString("notifications", "notifications")),
                        newIssue = cleanPath(obj.optString("newIssue", "issues/new")),
                        profile = cleanPath(obj.optString("profile", "settings/profile"))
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

    fun parseRepoSlug(): Pair<String, String>? {
        val parts = repoSlug.trim().split("/")
        if (parts.size != 2) return null
        val owner = parts[0].trim()
        val repo = parts[1].trim()
        if (owner.isEmpty() || repo.isEmpty()) return null
        return owner to repo
    }

    fun buildRepoUri(): Uri? {
        if (!isConfigured()) return null
        val (owner, repo) = parseRepoSlug() ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .build()
    }

    fun buildReleasesPageUri(): Uri? {
        if (!isConfigured()) return null
        val (owner, repo) = parseRepoSlug() ?: return null
        return Uri.Builder()
            .scheme("https")
            .encodedAuthority(baseHost)
            .appendPath(owner)
            .appendPath(repo)
            .appendPath("releases")
            .build()
    }

    fun buildLatestReleaseApiUri(): Uri? {
        if (apiHost.isBlank()) return null
        val (owner, repo) = parseRepoSlug() ?: return null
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

    fun canCheckUpdates(): Boolean = apiHost.isNotBlank() && parseRepoSlug() != null
}
