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
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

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

object DownloadHandler {

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var listener: ((DownloadUiState?) -> Unit)? = null
    @Volatile private var currentState: DownloadUiState? = null

    @Volatile private var activeTaskId: Long = 0L
    @Volatile private var activeUrl: String = ""
    @Volatile private var activeUserAgent: String? = null
    @Volatile private var activePartFile: File? = null
    @Volatile private var pauseRequested: Boolean = false
    @Volatile private var cancelRequested: Boolean = false
    @Volatile private var activeDmId: Long = -1L

    fun setListener(cb: ((DownloadUiState?) -> Unit)?) {
        listener = cb
        cb?.invoke(currentState)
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
        mimeType: String?
    ) {
        val appContext = context.applicationContext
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
                resume = false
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
                resume = true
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
        resume: Boolean
    ) {
        val taskId = if (resume && activeTaskId != 0L) activeTaskId else System.currentTimeMillis()
        activeTaskId = taskId
        activeUrl = url
        activeUserAgent = userAgent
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
            try {
                var currentUrl = url
                var redirects = 0
                while (true) {
                    val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false
                        connectTimeout = 15_000
                        readTimeout = 20_000
                        val cookies = CookieManager.getInstance().getCookie(currentUrl)
                        if (!cookies.isNullOrBlank()) {
                            setRequestProperty("Cookie", cookies)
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

                var downloaded = startOffset
                var lastUiPushMs = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(partFile, isRangeResume).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (cancelRequested) {
                                partFile.delete()
                                return@execute
                            }
                            if (pauseRequested) {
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
                    }
                }

                val savedUri = saveFileToMediaStoreDownloads(context, partFile, fileName, serverMime)
                partFile.delete()
                activePartFile = null

                publishState(
                    DownloadUiState(
                        id = taskId,
                        fileName = fileName,
                        mimeType = serverMime,
                        bytesDownloaded = downloaded,
                        totalBytes = downloaded,
                        phase = DownloadPhase.COMPLETED,
                        canPause = false,
                        savedUri = savedUri
                    )
                )
            } catch (_: Exception) {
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
            FileInputStream(sourceFile).use { input ->
                input.copyTo(out)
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
        mainHandler.post { listener?.invoke(state) }
    }
}
