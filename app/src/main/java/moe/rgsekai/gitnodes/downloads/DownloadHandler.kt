package moe.rgsekai.gitnodes.downloads

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast
import moe.rgsekai.gitnodes.R

object DownloadHandler {

    fun enqueueDownload(
        context: Context,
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
            Toast.makeText(context, R.string.download_blob_unsupported, Toast.LENGTH_LONG).show()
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
}
