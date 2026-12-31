package moe.rgsekai.gitnodes.downloads

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import moe.rgsekai.gitnodes.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class DownloadPhase {
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadUiState(
    val id: Long,
    val fileName: String,
    val mimeType: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val phase: DownloadPhase,
    val canPause: Boolean,
    val savedUri: Uri? = null
)

data class DownloadHistoryItem(
    val id: Long,
    val fileName: String,
    val mimeType: String,
    val url: String,
    val savedUri: String?,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val phase: DownloadPhase,
    val timestampMs: Long,
    val canPause: Boolean = false
)

object DownloadHandler {

    private val executor = Executors.newSingleThreadExecutor()
    private val parallelPool = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var listener: ((DownloadUiState?) -> Unit)? = null
    @Volatile private var historyListener: ((List<DownloadHistoryItem>) -> Unit)? = null
    @Volatile private var appContextRef: Context? = null
    @Volatile private var currentState: DownloadUiState? = null

    @Volatile private var activeTaskId: Long = 0L
    @Volatile private var activeUrl: String = ""
    @Volatile private var activeUserAgent: String? = null
    @Volatile private var activeAuthToken: String? = null
    @Volatile private var activePartFile: File? = null
    @Volatile private var pauseRequested: Boolean = false
    @Volatile private var cancelRequested: Boolean = false
    @Volatile private var activeDmId: Long = -1L

    fun setListener(cb: ((DownloadUiState?) -> Unit)?) {
        listener = cb
        cb?.invoke(currentState)
    }

    fun setHistoryListener(context: Context, cb: ((List<DownloadHistoryItem>) -> Unit)?) {
        appContextRef = context.applicationContext
        historyListener = cb
        if (cb != null) {
            cb.invoke(getCombinedDownloadItems(context.applicationContext))
        }
    }

    fun getCombinedDownloadItems(context: Context): List<DownloadHistoryItem> {
        val appCtx = context.applicationContext
        val history = loadHistory(appCtx)
        val active = currentState
        if (active != null && (active.phase == DownloadPhase.DOWNLOADING || active.phase == DownloadPhase.PAUSED)) {
            val activeItem = DownloadHistoryItem(
                id = active.id,
                fileName = active.fileName,
                mimeType = active.mimeType,
                url = activeUrl,
                savedUri = active.savedUri?.toString(),
                bytesDownloaded = active.bytesDownloaded,
                totalBytes = active.totalBytes,
                phase = active.phase,
                timestampMs = active.id,
                canPause = active.canPause
            )
            return listOf(activeItem) + history.filterNot { it.id == active.id }
        }
        return history
    }

    fun isUriAvailableOnDevice(context: Context, savedUri: String?): Boolean {
        if (savedUri.isNullOrBlank()) return false
        val uri = Uri.parse(savedUri)
        return try {
            when (uri.scheme?.lowercase()) {
                "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                "file" -> uri.path?.let { File(it).exists() } ?: false
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun openHistoryItem(context: Context, item: DownloadHistoryItem) {
        val uriStr = item.savedUri
        if (uriStr.isNullOrBlank() || !isUriAvailableOnDevice(context, uriStr)) {
            Toast.makeText(context, R.string.download_file_missing, Toast.LENGTH_SHORT).show()
            notifyHistoryChanged(context.applicationContext)
            return
        }
        val uri = Uri.parse(uriStr)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallback)
            } catch (_: Exception) {
                Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun deleteHistoryItem(context: Context, item: DownloadHistoryItem) {
        val appCtx = context.applicationContext
        val uriStr = item.savedUri
        if (!uriStr.isNullOrBlank()) {
            val uri = Uri.parse(uriStr)
            try {
                when (uri.scheme?.lowercase()) {
                    "content" -> appCtx.contentResolver.delete(uri, null, null)
                    "file" -> uri.path?.let { File(it).delete() }
                }
            } catch (_: Exception) {
                // Even if system deletion fails or file was already removed, still remove from history.
            }
        }
        val updated = loadHistory(appCtx).filterNot { it.id == item.id }
        saveHistory(appCtx, updated)
        if (currentState?.id == item.id && currentState?.phase != DownloadPhase.DOWNLOADING) {
            dismissCard()
        }
        Toast.makeText(context, context.getString(R.string.download_deleted_toast, item.fileName), Toast.LENGTH_SHORT).show()
        notifyHistoryChanged(appCtx)
    }

    fun retryHistoryItem(context: Context, item: DownloadHistoryItem) {
        if (!item.url.startsWith("https://", ignoreCase = true)) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }
        enqueueDownload(
            context = context,
            webView = null,
            url = item.url,
            userAgent = activeUserAgent,
            contentDisposition = null,
            mimeType = item.mimeType
        )
    }

    fun clearHistory(context: Context) {
        val appCtx = context.applicationContext
        saveHistory(appCtx, emptyList())
        notifyHistoryChanged(appCtx)
    }

    fun dismissCard() {
        currentState = null
        mainHandler.post { listener?.invoke(null) }
    }

    fun enqueueDownload(
        context: Context,
        webView: WebView?,
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        authToken: String? = null
    ) {
        val appContext = context.applicationContext
        appContextRef = appContext
        val rawUrl = url?.trim().orEmpty()
        if (rawUrl.isEmpty()) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }

        val uri = Uri.parse(rawUrl)
        val scheme = uri.scheme?.lowercase()
        if (scheme == "blob") {
            if (webView != null) {
                triggerBlobDownload(webView, rawUrl, contentDisposition, mimeType)
            } else {
                Toast.makeText(context, R.string.download_blob_unsupported, Toast.LENGTH_LONG).show()
            }
            return
        }
        if (scheme != "https") {
            Toast.makeText(context, R.string.download_blocked_non_https, Toast.LENGTH_SHORT).show()
            return
        }

        val fileName = URLUtil.guessFileName(rawUrl, contentDisposition, mimeType)
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startStreamDownload(
                context = appContext,
                url = rawUrl,
                userAgent = userAgent,
                fileName = fileName,
                mimeType = resolvedMime,
                resume = false,
                authToken = authToken
            )
        } else {
            startLegacyDownloadManager(
                context = appContext,
                uri = uri,
                rawUrl = rawUrl,
                userAgent = userAgent,
                fileName = fileName,
                mimeType = resolvedMime
            )
        }
    }

    fun togglePauseResume(context: Context) {
        val state = currentState ?: return
        if (!state.canPause) return
        if (state.phase == DownloadPhase.DOWNLOADING) {
            pauseRequested = true
        } else if (state.phase == DownloadPhase.PAUSED && activeUrl.isNotBlank()) {
            startStreamDownload(
                context = context.applicationContext,
                url = activeUrl,
                userAgent = activeUserAgent,
                fileName = state.fileName,
                mimeType = state.mimeType,
                resume = true,
                authToken = activeAuthToken
            )
        }
    }

    fun cancelActiveDownload(context: Context) {
        val state = currentState ?: return
        cancelRequested = true
        pauseRequested = false

        if (activeDmId != -1L) {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            dm?.remove(activeDmId)
            activeDmId = -1L
        }
        activePartFile?.delete()
        activePartFile = null

        publishState(state.copy(phase = DownloadPhase.CANCELLED))
        Toast.makeText(context, R.string.download_cancelled, Toast.LENGTH_SHORT).show()
        mainHandler.postDelayed({
            if (currentState?.id == state.id && currentState?.phase == DownloadPhase.CANCELLED) {
                dismissCard()
            }
        }, 1200L)
    }

    fun openCompletedFile(context: Context) {
        val state = currentState ?: return
        val uri = state.savedUri
        if (uri == null) {
            openDownloadsFolder(context)
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, state.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallback)
            } catch (_: Exception) {
                Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openDownloadsFolder(context: Context) {
        val intent = Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.download_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startStreamDownload(
        context: Context,
        url: String,
        userAgent: String?,
        fileName: String,
        mimeType: String,
        resume: Boolean,
        authToken: String? = null
    ) {
        val taskId = if (resume && activeTaskId != 0L) activeTaskId else System.currentTimeMillis()
        activeTaskId = taskId
        activeUrl = url
        activeUserAgent = userAgent
        activeAuthToken = authToken
        pauseRequested = false
        cancelRequested = false
        activeDmId = -1L

        val partFile = if (resume && activePartFile != null) {
            activePartFile!!
        } else {
            activePartFile?.delete()
            File(context.cacheDir, "dl_$taskId.part").also { activePartFile = it }
        }
        val existingBytes = if (resume && partFile.exists()) partFile.length() else 0L

        publishState(
            DownloadUiState(
                id = taskId,
                fileName = fileName,
                mimeType = mimeType,
                bytesDownloaded = existingBytes,
                totalBytes = currentState?.totalBytes ?: -1L,
                phase = DownloadPhase.DOWNLOADING,
                canPause = true
            )
        )

        executor.execute {
            var connection: HttpURLConnection? = null
            val chunkFiles = mutableListOf<File>()
            try {
                val initialHost = Uri.parse(url).host?.lowercase()
                var currentUrl = url
                var redirects = 0
                while (true) {
                    val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        setRequestProperty("Accept-Encoding", "identity")
                        val currentHost = Uri.parse(currentUrl).host?.lowercase()
                        if (currentHost != null && currentHost == initialHost) {
                            val cookies = CookieManager.getInstance().getCookie(currentUrl)
                            if (!cookies.isNullOrBlank()) {
                                setRequestProperty("Cookie", cookies)
                            }
                            if (!authToken.isNullOrBlank()) {
                                setRequestProperty("Authorization", "Bearer $authToken")
                            }
                        }
                        if (!userAgent.isNullOrBlank()) {
                            setRequestProperty("User-Agent", userAgent)
                        }
                        if (existingBytes > 0L) {
                            setRequestProperty("Range", "bytes=$existingBytes-")
                        }
                    }
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 6) {
                        val next = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (next.isNullOrBlank()) throw IllegalStateException("Empty redirect")
                        val nextUri = Uri.parse(next)
                        if (nextUri.scheme?.lowercase() != "https") {
                            throw SecurityException("Blocked non-HTTPS redirect")
                        }
                        currentUrl = next
                        redirects++
                        continue
                    }
                    connection = conn
                    break
                }

                val conn = connection ?: throw IllegalStateException("Connection null")
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("HTTP $code")
                }

                val isRangeResume = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                val startOffset = if (isRangeResume) existingBytes else 0L
                val contentLen = conn.contentLengthLong
                val totalBytes = if (contentLen > 0L) startOffset + contentLen else -1L
                val serverMime = conn.contentType?.substringBefore(';')?.trim()
                    ?.takeIf { it.isNotBlank() } ?: mimeType
                val acceptRanges = conn.getHeaderField("Accept-Ranges")?.lowercase().orEmpty()
                val canParallel = !resume &&
                    existingBytes == 0L &&
                    code == HttpURLConnection.HTTP_OK &&
                    contentLen >= PARALLEL_MIN_BYTES &&
                    acceptRanges.contains("bytes")

                val savedUri: Uri?
                val downloadedBytes: Long

                if (canParallel) {
                    publishState(
                        DownloadUiState(
                            id = taskId,
                            fileName = fileName,
                            mimeType = serverMime,
                            bytesDownloaded = 0L,
                            totalBytes = totalBytes,
                            phase = DownloadPhase.DOWNLOADING,
                            canPause = true
                        )
                    )
                    downloadedBytes = downloadInParallel(
                        context = context,
                        taskId = taskId,
                        finalUrl = currentUrl,
                        initialHost = initialHost,
                        userAgent = userAgent,
                        firstConn = conn,
                        totalBytes = totalBytes,
                        fileName = fileName,
                        serverMime = serverMime,
                        chunkFiles = chunkFiles
                    )
                    if (pauseRequested) {
                        val prefixFile = chunkFiles.firstOrNull()
                        if (prefixFile != null && prefixFile.exists()) {
                            partFile.delete()
                            prefixFile.renameTo(partFile)
                        }
                        chunkFiles.forEach { it.delete() }
                        val pausedBytes = if (partFile.exists()) partFile.length() else 0L
                        publishState(
                            DownloadUiState(
                                id = taskId,
                                fileName = fileName,
                                mimeType = serverMime,
                                bytesDownloaded = pausedBytes,
                                totalBytes = totalBytes,
                                phase = DownloadPhase.PAUSED,
                                canPause = true
                            )
                        )
                        return@execute
                    }
                    savedUri = saveFilesToMediaStoreDownloads(context, chunkFiles, fileName, serverMime)
                    chunkFiles.forEach { it.delete() }
                    partFile.delete()
                    activePartFile = null
                } else {
                    var downloaded = startOffset
                    var lastUiPushMs = 0L

                    BufferedInputStream(conn.inputStream, IO_BUFFER_SIZE).use { input ->
                        BufferedOutputStream(FileOutputStream(partFile, isRangeResume), IO_BUFFER_SIZE).use { output ->
                            val buffer = ByteArray(IO_BUFFER_SIZE)
                            while (true) {
                                if (cancelRequested) {
                                    partFile.delete()
                                    return@execute
                                }
                                if (pauseRequested) {
                                    output.flush()
                                    publishState(
                                        DownloadUiState(
                                            id = taskId,
                                            fileName = fileName,
                                            mimeType = serverMime,
                                            bytesDownloaded = downloaded,
                                            totalBytes = totalBytes,
                                            phase = DownloadPhase.PAUSED,
                                            canPause = true
                                        )
                                    )
                                    return@execute
                                }
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                if (now - lastUiPushMs >= 150L) {
                                    lastUiPushMs = now
                                    publishState(
                                        DownloadUiState(
                                            id = taskId,
                                            fileName = fileName,
                                            mimeType = serverMime,
                                            bytesDownloaded = downloaded,
                                            totalBytes = totalBytes,
                                            phase = DownloadPhase.DOWNLOADING,
                                            canPause = true
                                        )
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    downloadedBytes = downloaded
                    savedUri = saveFileToMediaStoreDownloads(context, partFile, fileName, serverMime)
                    partFile.delete()
                    activePartFile = null
                }

                publishState(
                    DownloadUiState(
                        id = taskId,
                        fileName = fileName,
                        mimeType = serverMime,
                        bytesDownloaded = downloadedBytes,
                        totalBytes = downloadedBytes,
                        phase = DownloadPhase.COMPLETED,
                        canPause = false,
                        savedUri = savedUri
                    )
                )
            } catch (_: Exception) {
                chunkFiles.forEach { it.delete() }
                if (cancelRequested || pauseRequested) return@execute
                publishState(
                    DownloadUiState(
                        id = taskId,
                        fileName = fileName,
                        mimeType = mimeType,
                        bytesDownloaded = currentState?.bytesDownloaded ?: 0L,
                        totalBytes = currentState?.totalBytes ?: -1L,
                        phase = DownloadPhase.FAILED,
                        canPause = false
                    )
                )
                mainHandler.post {
                    Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun downloadInParallel(
        context: Context,
        taskId: Long,
        finalUrl: String,
        initialHost: String?,
        userAgent: String?,
        firstConn: HttpURLConnection,
        totalBytes: Long,
        fileName: String,
        serverMime: String,
        chunkFiles: MutableList<File>
    ): Long {
        val partCount = PARALLEL_CHUNKS
        val chunkSize = totalBytes / partCount
        val totalDownloaded = AtomicLong(0L)
        val lastUiPushMs = AtomicLong(0L)

        for (i in 0 until partCount) {
            chunkFiles.add(File(context.cacheDir, "dl_${taskId}_$i.part"))
        }

        fun maybePushProgress() {
            val now = System.currentTimeMillis()
            val prev = lastUiPushMs.get()
            if (now - prev >= 150L && lastUiPushMs.compareAndSet(prev, now)) {
                publishState(
                    DownloadUiState(
                        id = taskId,
                        fileName = fileName,
                        mimeType = serverMime,
                        bytesDownloaded = totalDownloaded.get().coerceAtMost(totalBytes),
                        totalBytes = totalBytes,
                    phase = DownloadPhase.DOWNLOADING,
                    canPause = true
                )
            )
        }
    }

    val futures = (1 until partCount).map { index ->
        val start = index * chunkSize
        val end = if (index == partCount - 1) totalBytes - 1 else (index + 1) * chunkSize - 1
        val targetFile = chunkFiles[index]
        parallelPool.submit(Callable {
            var chunkConn: HttpURLConnection? = null
            try {
                val finalHost = Uri.parse(finalUrl).host?.lowercase()
                chunkConn = (URL(finalUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("Accept-Encoding", "identity")
                    setRequestProperty("Range", "bytes=$start-$end")
                    if (finalHost != null && finalHost == initialHost) {
                        val cookies = CookieManager.getInstance().getCookie(finalUrl)
                        if (!cookies.isNullOrBlank()) setRequestProperty("Cookie", cookies)
                    }
                    if (!userAgent.isNullOrBlank()) setRequestProperty("User-Agent", userAgent)
                }
                val code = chunkConn.responseCode
                if (code != HttpURLConnection.HTTP_PARTIAL && code != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("Chunk HTTP $code")
                }
                BufferedInputStream(chunkConn.inputStream, IO_BUFFER_SIZE).use { input ->
                    BufferedOutputStream(FileOutputStream(targetFile), IO_BUFFER_SIZE).use { output ->
                        val buffer = ByteArray(IO_BUFFER_SIZE)
                        var remaining = (end - start) + 1L
                        while (remaining > 0L) {
                            if (cancelRequested) throw IllegalStateException("Cancelled")
                            if (pauseRequested) break
                            val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                            val read = input.read(buffer, 0, toRead)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            remaining -= read
                            totalDownloaded.addAndGet(read.toLong())
                            maybePushProgress()
                        }
                        output.flush()
                    }
                }
            } finally {
                chunkConn?.disconnect()
            }
        })
    }

    // Read chunk 0 from the already-open connection
    val firstEnd = chunkSize - 1
    BufferedInputStream(firstConn.inputStream, IO_BUFFER_SIZE).use { input ->
        BufferedOutputStream(FileOutputStream(chunkFiles[0]), IO_BUFFER_SIZE).use { output ->
            val buffer = ByteArray(IO_BUFFER_SIZE)
            var remaining = firstEnd + 1L
            while (remaining > 0L) {
                if (cancelRequested) throw IllegalStateException("Cancelled")
                if (pauseRequested) break
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read == -1) break
                output.write(buffer, 0, read)
                remaining -= read
                totalDownloaded.addAndGet(read.toLong())
                maybePushProgress()
            }
            output.flush()
        }
    }
        firstConn.disconnect()

        futures.forEach { it.get() }
        return totalDownloaded.get()
    }

    private fun saveFilesToMediaStoreDownloads(
        context: Context,
        sourceFiles: List<File>,
        fileName: String,
        mimeType: String
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert failed")
        resolver.openOutputStream(uri)?.use { out ->
            BufferedOutputStream(out, IO_BUFFER_SIZE).use { bufferedOut ->
                sourceFiles.forEach { sourceFile ->
                    BufferedInputStream(FileInputStream(sourceFile), IO_BUFFER_SIZE).use { input ->
                        input.copyTo(bufferedOut, IO_BUFFER_SIZE)
                    }
                }
                bufferedOut.flush()
            }
        }
        val done = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        resolver.update(uri, done, null, null)
        return uri
    }

    private fun saveFileToMediaStoreDownloads(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("MediaStore insert failed")
        resolver.openOutputStream(uri)?.use { out ->
            BufferedOutputStream(out, IO_BUFFER_SIZE).use { bufferedOut ->
                BufferedInputStream(FileInputStream(sourceFile), IO_BUFFER_SIZE).use { input ->
                    input.copyTo(bufferedOut, IO_BUFFER_SIZE)
                }
                bufferedOut.flush()
            }
        }
        val done = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        resolver.update(uri, done, null, null)
        return uri
    }

    private fun startLegacyDownloadManager(
        context: Context,
        uri: Uri,
        rawUrl: String,
        userAgent: String?,
        fileName: String,
        mimeType: String
    ) {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (dm == null) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val request = DownloadManager.Request(uri).apply {
            setTitle(fileName)
            setDescription(context.getString(R.string.app_name))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            setMimeType(mimeType)
            val cookies = CookieManager.getInstance().getCookie(rawUrl)
            if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
            if (!userAgent.isNullOrBlank()) addRequestHeader("User-Agent", userAgent)
        }
        try {
            val dmId = dm.enqueue(request)
            activeDmId = dmId
            cancelRequested = false
            publishState(
                DownloadUiState(
                    id = dmId,
                    fileName = fileName,
                    mimeType = mimeType,
                    bytesDownloaded = 0L,
                    totalBytes = -1L,
                    phase = DownloadPhase.DOWNLOADING,
                    canPause = false
                )
            )
            pollLegacyDownloadProgress(context, dm, dmId, fileName, mimeType)
        } catch (_: Exception) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun pollLegacyDownloadProgress(
        context: Context,
        dm: DownloadManager,
        dmId: Long,
        fileName: String,
        mimeType: String
    ) {
        val poller = object : Runnable {
            override fun run() {
                if (cancelRequested || activeDmId != dmId) return
                val cursor = dm.query(DownloadManager.Query().setFilterById(dmId))
                if (cursor != null && cursor.moveToFirst()) {
                    val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    val soFarIdx = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    val totalIdx = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val status = if (statusIdx >= 0) cursor.getInt(statusIdx) else -1
                    val soFar = if (soFarIdx >= 0) cursor.getLong(soFarIdx) else 0L
                    val total = if (totalIdx >= 0) cursor.getLong(totalIdx) else -1L
                    cursor.close()

                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            activeDmId = -1L
                            publishState(
                                DownloadUiState(
                                    id = dmId,
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    bytesDownloaded = soFar,
                                    totalBytes = total,
                                    phase = DownloadPhase.COMPLETED,
                                    canPause = false,
                                    savedUri = dm.getUriForDownloadedFile(dmId)
                                )
                            )
                            return
                        }
                        DownloadManager.STATUS_FAILED -> {
                            activeDmId = -1L
                            publishState(
                                DownloadUiState(
                                    id = dmId,
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    bytesDownloaded = soFar,
                                    totalBytes = total,
                                    phase = DownloadPhase.FAILED,
                                    canPause = false
                                )
                            )
                            return
                        }
                        else -> {
                            publishState(
                                DownloadUiState(
                                    id = dmId,
                                    fileName = fileName,
                                    mimeType = mimeType,
                                    bytesDownloaded = soFar,
                                    totalBytes = total,
                                    phase = DownloadPhase.DOWNLOADING,
                                    canPause = false
                                )
                            )
                        }
                    }
                } else {
                    cursor?.close()
                    return
                }
                mainHandler.postDelayed(this, 300L)
            }
        }
        mainHandler.postDelayed(poller, 250L)
    }

    private fun triggerBlobDownload(
        webView: WebView,
        blobUrl: String,
        contentDisposition: String?,
        mimeType: String?
    ) {
        val suggestedName = URLUtil.guessFileName(blobUrl, contentDisposition, mimeType)
        val safeUrl = JSONObject.quote(blobUrl)
        val safeName = JSONObject.quote(suggestedName)
        val safeMime = JSONObject.quote(mimeType ?: "application/octet-stream")
        val js = """
            (function() {
                if (!window.gitnodesBridge) return;
                fetch($safeUrl)
                    .then(function(r) { return r.blob(); })
                    .then(function(blob) {
                        var reader = new FileReader();
                        reader.onloadend = function() {
                            window.gitnodesBridge.postMessage(JSON.stringify({
                                type: 'blob_download',
                                fileName: $safeName,
                                mimeType: blob.type || $safeMime,
                                dataUrl: reader.result
                            }));
                        };
                        reader.readAsDataURL(blob);
                    });
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    fun saveBlobPayload(context: Context, jsonPayload: String) {
        try {
            val obj = JSONObject(jsonPayload)
            if (obj.optString("type") != "blob_download") return
            val fileName = obj.optString("fileName", "download.bin").ifBlank { "download.bin" }
            val mimeType = obj.optString("mimeType", "application/octet-stream")
            val dataUrl = obj.optString("dataUrl", "")
            val base64Part = dataUrl.substringAfter("base64,", "")
            if (base64Part.isEmpty()) return

            val bytes = Base64.decode(base64Part, Base64.DEFAULT)
            var savedUri: Uri? = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore insert failed")
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                savedUri = uri
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { it.write(bytes) }
            }

            publishState(
                DownloadUiState(
                    id = System.currentTimeMillis(),
                    fileName = fileName,
                    mimeType = mimeType,
                    bytesDownloaded = bytes.size.toLong(),
                    totalBytes = bytes.size.toLong(),
                    phase = DownloadPhase.COMPLETED,
                    canPause = false,
                    savedUri = savedUri
                )
            )
        } catch (_: Exception) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun publishState(state: DownloadUiState) {
        currentState = state
        val appCtx = appContextRef
        if (appCtx != null && (state.phase == DownloadPhase.COMPLETED ||
                state.phase == DownloadPhase.FAILED ||
                state.phase == DownloadPhase.CANCELLED)
        ) {
            val item = DownloadHistoryItem(
                id = state.id,
                fileName = state.fileName,
                mimeType = state.mimeType,
                url = activeUrl,
                savedUri = state.savedUri?.toString(),
                bytesDownloaded = state.bytesDownloaded,
                totalBytes = state.totalBytes,
                phase = state.phase,
                timestampMs = System.currentTimeMillis(),
                canPause = false
            )
            upsertHistory(appCtx, item)
        }
        mainHandler.post {
            listener?.invoke(state)
            appCtx?.let { historyListener?.invoke(getCombinedDownloadItems(it)) }
        }
    }

    private fun notifyHistoryChanged(appCtx: Context) {
        val items = getCombinedDownloadItems(appCtx)
        mainHandler.post { historyListener?.invoke(items) }
    }

    private fun upsertHistory(appCtx: Context, item: DownloadHistoryItem) {
        synchronized(this) {
            val existing = loadHistory(appCtx).filterNot { it.id == item.id }
            val updated = (listOf(item) + existing).take(MAX_HISTORY_ITEMS)
            saveHistory(appCtx, updated)
        }
    }

    private fun loadHistory(appCtx: Context): List<DownloadHistoryItem> {
        val raw = appCtx.getSharedPreferences(PREFS_DOWNLOADS, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY_JSON, null)
            ?.trim()
            .orEmpty()
        if (raw.isEmpty()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<DownloadHistoryItem>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val phaseName = obj.optString("phase", DownloadPhase.COMPLETED.name)
                val phase = runCatching { DownloadPhase.valueOf(phaseName) }
                    .getOrDefault(DownloadPhase.COMPLETED)
                val fileName = obj.optString("fileName", "").trim()
                if (fileName.isEmpty()) continue
                list.add(
                    DownloadHistoryItem(
                        id = obj.optLong("id", 0L),
                        fileName = fileName,
                        mimeType = obj.optString("mimeType", "application/octet-stream"),
                        url = obj.optString("url", ""),
                        savedUri = obj.optString("savedUri", "").ifEmpty { null },
                        bytesDownloaded = obj.optLong("bytesDownloaded", 0L),
                        totalBytes = obj.optLong("totalBytes", -1L),
                        phase = phase,
                        timestampMs = obj.optLong("timestampMs", 0L),
                        canPause = false
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveHistory(appCtx: Context, items: List<DownloadHistoryItem>) {
        val arr = JSONArray()
        items.take(MAX_HISTORY_ITEMS).forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("fileName", item.fileName)
                    put("mimeType", item.mimeType)
                    put("url", item.url)
                    put("savedUri", item.savedUri.orEmpty())
                    put("bytesDownloaded", item.bytesDownloaded)
                    put("totalBytes", item.totalBytes)
                    put("phase", item.phase.name)
                    put("timestampMs", item.timestampMs)
                }
            )
        }
        appCtx.getSharedPreferences(PREFS_DOWNLOADS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY_JSON, arr.toString())
            .apply()
    }

    private const val PREFS_DOWNLOADS = "gitnodes_downloads"
    private const val KEY_HISTORY_JSON = "history_json"
    private const val MAX_HISTORY_ITEMS = 50
    private const val IO_BUFFER_SIZE = 256 * 1024
    private const val PARALLEL_MIN_BYTES = 2L * 1024L * 1024L
    private const val PARALLEL_CHUNKS = 4
}
