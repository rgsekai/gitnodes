package moe.rgsekai.gitnodes.search

import android.net.Uri
import android.os.Handler
import android.os.Looper
import moe.rgsekai.gitnodes.BuildConfig
import moe.rgsekai.gitnodes.config.AppConfig
import moe.rgsekai.gitnodes.config.ConfigStore
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class SearchScope {
    ALL,
    REPOS,
    PEOPLE
}

enum class DirectKind {
    URL,
    REPOSITORY,
    PERSON
}

sealed class UniversalSearchItem {
    data class DirectTarget(
        val title: String,
        val subtitle: String,
        val uri: Uri,
        val kind: DirectKind,
        val repoSlug: String? = null
    ) : UniversalSearchItem()

    data class PersonResult(
        val login: String,
        val accountType: String,
        val htmlUrl: String
    ) : UniversalSearchItem()

    data class RepoResult(
        val fullName: String,
        val description: String,
        val language: String,
        val stars: Int,
        val htmlUrl: String,
        val isPrivate: Boolean
    ) : UniversalSearchItem()

    data class WebSearchFallback(
        val query: String,
        val scope: SearchScope
    ) : UniversalSearchItem()
}

data class UniversalSearchResponse(
    val query: String,
    val scope: SearchScope,
    val items: List<UniversalSearchItem>,
    val rateLimited: Boolean = false
)

class UniversalSearchRepository(
    private val configStore: ConfigStore
) {
    private val executor = Executors.newFixedThreadPool(2)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val requestCounter = AtomicLong(0L)

    fun resolveDirectTarget(rawInput: String): UniversalSearchItem.DirectTarget? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty() || trimmed.contains(" ")) return null

        val config = configStore.getConfig()

        // 1. Explicit http(s) URL
        if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return parseUrlTarget(trimmed, config)
        }

        // 2. Host-prefixed URL without scheme (e.g. github.com/owner/repo or baseHost/user)
        val firstSegment = trimmed.substringBefore('/').lowercase()
        val looksLikeHost = firstSegment.contains('.') &&
            (firstSegment == config.baseHost.lowercase() ||
                config.allowedHosts.any { firstSegment == it.substringBefore(':').lowercase() } ||
                firstSegment == "github.com" ||
                firstSegment == "gist.github.com")
        if (looksLikeHost) {
            return parseUrlTarget("https://$trimmed", config)
        }

        // 3. @username handle
        if (trimmed.startsWith("@")) {
            val handle = trimmed.removePrefix("@").trim()
            if (USERNAME_REGEX.matches(handle)) {
                val uri = config.buildUserProfileUri(handle) ?: return null
                return UniversalSearchItem.DirectTarget(
                    title = "@$handle",
                    subtitle = uri.toString(),
                    uri = uri,
                    kind = DirectKind.PERSON
                )
            }
            return null
        }

        // 4. owner/repo slug
        if (trimmed.contains('/')) {
            val slug = ConfigStore.sanitizeRepoSlug(trimmed)
            if (!slug.isNullOrBlank()) {
                val uri = config.buildRepoUri(slug) ?: return null
                return UniversalSearchItem.DirectTarget(
                    title = slug,
                    subtitle = uri.toString(),
                    uri = uri,
                    kind = DirectKind.REPOSITORY,
                    repoSlug = slug
                )
            }
        }

        return null
    }

    fun search(
        rawQuery: String,
        scope: SearchScope,
        callback: (UniversalSearchResponse) -> Unit
    ) {
        val query = rawQuery.trim()
        val requestId = requestCounter.incrementAndGet()
        if (query.isEmpty()) {
            mainHandler.post {
                callback(UniversalSearchResponse(query, scope, emptyList()))
            }
            return
        }

        val direct = resolveDirectTarget(query)
        val config = configStore.getConfig()
        val token = configStore.apiToken

        // If user pasted a full URL, no need to spam search APIs with the URL string;
        // show the direct target immediately.
        if (direct != null && direct.kind == DirectKind.URL) {
            mainHandler.post {
                if (requestCounter.get() == requestId) {
                    callback(UniversalSearchResponse(query, scope, listOf(direct)))
                }
            }
            return
        }

        val apiQuery = when {
            direct?.kind == DirectKind.PERSON -> direct.title.removePrefix("@")
            else -> query
        }

        executor.execute {
            if (requestCounter.get() != requestId) return@execute

            val items = mutableListOf<UniversalSearchItem>()
            if (direct != null) {
                items.add(direct)
            }

            var rateLimited = false
            val people = mutableListOf<UniversalSearchItem.PersonResult>()
            val repos = mutableListOf<UniversalSearchItem.RepoResult>()

            if (scope == SearchScope.ALL || scope == SearchScope.PEOPLE) {
                val perPage = if (scope == SearchScope.PEOPLE) 15 else 6
                val usersUri = config.buildSearchUsersApiUri(apiQuery, perPage)
                if (usersUri != null) {
                    val result = httpGet(usersUri, token)
                    if (result.rateLimited) rateLimited = true
                    if (result.body != null) {
                        people.addAll(parseUsers(result.body))
                    }
                }
            }

            if (requestCounter.get() != requestId) return@execute

            if (scope == SearchScope.ALL || scope == SearchScope.REPOS) {
                val perPage = if (scope == SearchScope.REPOS) 15 else 8
                val reposUri = config.buildSearchRepositoriesApiUri(apiQuery, perPage)
                if (reposUri != null) {
                    val result = httpGet(reposUri, token)
                    if (result.rateLimited) rateLimited = true
                    if (result.body != null) {
                        repos.addAll(parseRepositories(result.body))
                    }
                }
            }

            if (requestCounter.get() != requestId) return@execute

            when (scope) {
                SearchScope.PEOPLE -> items.addAll(people)
                SearchScope.REPOS -> items.addAll(repos)
                SearchScope.ALL -> {
                    if (query.startsWith("@")) {
                        items.addAll(people)
                        items.addAll(repos)
                    } else {
                        // Show top people and top repos cleanly
                        val maxPeople = people.take(4)
                        items.addAll(maxPeople)
                        items.addAll(repos)
                        if (people.size > maxPeople.size) {
                            items.addAll(people.drop(maxPeople.size))
                        }
                    }
                }
            }

            items.add(UniversalSearchItem.WebSearchFallback(query, scope))

            mainHandler.post {
                if (requestCounter.get() == requestId) {
                    callback(
                        UniversalSearchResponse(
                            query = query,
                            scope = scope,
                            items = items,
                            rateLimited = rateLimited
                        )
                    )
                }
            }
        }
    }

    fun cancelPending() {
        requestCounter.incrementAndGet()
    }

    private fun parseUrlTarget(
        urlText: String,
        config: AppConfig
    ): UniversalSearchItem.DirectTarget? {
        val parsed = Uri.parse(urlText)
        val host = parsed.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null

        val isConfiguredHost = host == config.baseHost.substringBefore(':').lowercase() ||
            config.allowedHosts.any { host == it.substringBefore(':').lowercase() }

        if (isConfiguredHost) {
            val segments = parsed.pathSegments.orEmpty()
            if (segments.size == 2) {
                val slug = ConfigStore.sanitizeRepoSlug("${segments[0]}/${segments[1]}")
                if (!slug.isNullOrBlank() && !RESERVED_TOP_SEGMENTS.contains(segments[0].lowercase())) {
                    return UniversalSearchItem.DirectTarget(
                        title = slug,
                        subtitle = parsed.toString(),
                        uri = parsed,
                        kind = DirectKind.REPOSITORY,
                        repoSlug = slug
                    )
                }
            } else if (segments.size == 1) {
                val user = segments[0]
                if (USERNAME_REGEX.matches(user) && !RESERVED_TOP_SEGMENTS.contains(user.lowercase())) {
                    return UniversalSearchItem.DirectTarget(
                        title = "@$user",
                        subtitle = parsed.toString(),
                        uri = parsed,
                        kind = DirectKind.PERSON
                    )
                }
            }
        }

        return UniversalSearchItem.DirectTarget(
            title = host + (parsed.path?.takeIf { it.isNotBlank() && it != "/" }.orEmpty()),
            subtitle = parsed.toString(),
            uri = parsed,
            kind = DirectKind.URL
        )
    }

    private data class HttpResult(val body: String?, val rateLimited: Boolean = false)

    private fun httpGet(uri: Uri, token: String): HttpResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(uri.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 7_000
                readTimeout = 7_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GitNodes/${BuildConfig.VERSION_NAME}")
                if (token.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            val code = connection.responseCode
            if (code in 200..299) {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                HttpResult(text)
            } else if (code == 403 || code == 429) {
                HttpResult(null, rateLimited = true)
            } else {
                HttpResult(null)
            }
        } catch (_: Exception) {
            HttpResult(null)
        } finally {
            connection?.disconnect()
        }
    }

    private fun parseUsers(jsonBody: String): List<UniversalSearchItem.PersonResult> {
        return try {
            val root = JSONObject(jsonBody)
            val arr = root.optJSONArray("items") ?: return emptyList()
            val out = ArrayList<UniversalSearchItem.PersonResult>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val login = obj.optString("login", "").trim()
                if (login.isEmpty()) continue
                val type = obj.optString("type", "User").trim().ifEmpty { "User" }
                val htmlUrl = obj.optString("html_url", "").trim()
                out.add(
                    UniversalSearchItem.PersonResult(
                        login = login,
                        accountType = type,
                        htmlUrl = htmlUrl
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseRepositories(jsonBody: String): List<UniversalSearchItem.RepoResult> {
        return try {
            val root = JSONObject(jsonBody)
            val arr = root.optJSONArray("items") ?: return emptyList()
            val out = ArrayList<UniversalSearchItem.RepoResult>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fullName = obj.optString("full_name", "").trim()
                if (fullName.isEmpty()) continue
                val description = obj.optString("description", "").let {
                    if (it == "null") "" else it.trim()
                }
                val language = obj.optString("language", "").let {
                    if (it == "null") "" else it.trim()
                }
                val stars = obj.optInt("stargazers_count", 0)
                val htmlUrl = obj.optString("html_url", "").trim()
                val isPrivate = obj.optBoolean("private", false)
                out.add(
                    UniversalSearchItem.RepoResult(
                        fullName = fullName,
                        description = description,
                        language = language,
                        stars = stars,
                        htmlUrl = htmlUrl,
                        isPrivate = isPrivate
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private val USERNAME_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
        private val RESERVED_TOP_SEGMENTS = setOf(
            "about", "copilot", "discussions", "explore", "features", "gists",
            "issues", "login", "marketplace", "new", "notifications", "orgs",
            "organizations", "pricing", "projects", "pulls", "search",
            "settings", "signup", "sponsors", "starred", "topics", "trending"
        )
    }
}
