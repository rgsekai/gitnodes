package moe.rgsekai.gitnodes.downloads

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import moe.rgsekai.gitnodes.R
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

object DownloadHandler {

    fun enqueueDownload(
        context: Context,
        webView: WebView?,
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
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
        val request = DownloadManager.Request(uri).apply {
            setTitle(fileName)
            setDescription(context.getString(R.string.app_name))
            setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            if (!mimeType.isNullOrBlank()) {
                setMimeType(mimeType)
            }
            val cookies = CookieManager.getInstance().getCookie(rawUrl)
            if (!cookies.isNullOrBlank()) {
                addRequestHeader("Cookie", cookies)
            }
            if (!userAgent.isNullOrBlank()) {
                addRequestHeader("User-Agent", userAgent)
            }
        }

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (dm == null) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
            return
        }

        try {
            dm.enqueue(request)
            Toast.makeText(
                context,
                context.getString(R.string.download_started, fileName),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: Exception) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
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
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { it.write(bytes) }
            }

            Toast.makeText(
                context,
                context.getString(R.string.download_started, fileName),
                Toast.LENGTH_SHORT
            ).show()
        } catch (_: Exception) {
            Toast.makeText(context, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }
}
