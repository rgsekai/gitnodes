package moe.rgsekai.gitnodes.tabs

import android.graphics.Bitmap
import android.webkit.WebView

data class BrowserTab(
    val id: String,
    var url: String,
    var title: String,
    var scrollY: Int = 0,
    var previewBitmap: Bitmap? = null,
    var webView: WebView? = null,
    var pendingRestoreScrollY: Int = -1
)
