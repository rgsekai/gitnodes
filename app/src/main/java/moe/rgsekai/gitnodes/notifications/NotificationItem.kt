package moe.rgsekai.gitnodes.notifications

import android.net.Uri

enum class NotificationCategory {
    WORKFLOW,
    COMMIT,
    ISSUE,
    PULL_REQUEST,
    INBOX,
    EVENT,
    RELEASE
}

enum class NotificationStatus {
    IN_PROGRESS,
    QUEUED,
    SUCCESS,
    FAILURE,
    UNREAD,
    INFO
}

data class NotificationItem(
    val id: String,
    val category: NotificationCategory,
    val status: NotificationStatus,
    val title: String,
    val subtitle: String,
    val repoSlug: String,
    val timestamp: String,
    val targetUri: Uri?
)
