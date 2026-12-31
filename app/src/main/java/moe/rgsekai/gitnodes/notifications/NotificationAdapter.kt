package moe.rgsekai.gitnodes.notifications

import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.databinding.ItemNotificationBinding

class NotificationAdapter(
    private val onItemClick: (NotificationItem) -> Unit,
    private val onRerunClick: (NotificationItem, String) -> Unit = { _, _ -> },
    private val onDownloadArtifactsClick: (NotificationItem, String) -> Unit = { _, _ -> },
    private val onViewDiffClick: (NotificationItem) -> Unit = {}
) : ListAdapter<NotificationItem, NotificationAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemNotificationBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemNotificationBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: NotificationItem) {
            val ctx = binding.root.context
            binding.notifTitle.text = item.title
            binding.notifSubtitle.text = item.subtitle
            binding.notifTimestamp.text = formatShortTimestamp(item.timestamp)

            val badgeColorRes = when (item.status) {
                NotificationStatus.IN_PROGRESS -> R.color.gn_status_live
                NotificationStatus.QUEUED -> R.color.gn_status_queued
                NotificationStatus.SUCCESS -> R.color.gn_status_success
                NotificationStatus.FAILURE -> R.color.gn_status_failure
                NotificationStatus.UNREAD -> R.color.gn_primary
                NotificationStatus.INFO -> R.color.gn_badge_slate
            }
            val dotDrawable = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(ContextCompat.getColor(ctx, badgeColorRes))
            }
            binding.statusDot.background = dotDrawable

            binding.categoryChip.text = when (item.category) {
                NotificationCategory.WORKFLOW -> ctx.getString(R.string.notif_chip_workflow)
                NotificationCategory.COMMIT -> ctx.getString(R.string.notif_chip_commit)
                NotificationCategory.ISSUE -> ctx.getString(R.string.notif_chip_issue)
                NotificationCategory.PULL_REQUEST -> ctx.getString(R.string.notif_chip_pr)
                NotificationCategory.INBOX -> ctx.getString(R.string.notif_chip_inbox)
                NotificationCategory.EVENT -> ctx.getString(R.string.notif_chip_event)
                NotificationCategory.RELEASE -> ctx.getString(R.string.notif_chip_release)
            }

            binding.root.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onItemClick(item)
            }

            bindActionButtons(item)
        }

        private fun bindActionButtons(item: NotificationItem) {
            val ctx = binding.root.context
            binding.notifBtnPrimary.visibility = View.GONE
            binding.notifBtnSecondary.visibility = View.GONE
            binding.notifBtnTertiary.visibility = View.GONE
            binding.notifBtnPrimary.icon = null
            binding.notifBtnSecondary.icon = null
            binding.notifBtnTertiary.icon = null

            val runId = extractWorkflowRunId(item)
            when {
                item.category == NotificationCategory.WORKFLOW && runId != null -> {
                    binding.notifActionsRow.visibility = View.VISIBLE

                    binding.notifBtnPrimary.visibility = View.VISIBLE
                    binding.notifBtnPrimary.text = ctx.getString(R.string.center_action_rerun)
                    binding.notifBtnPrimary.setIconResource(R.drawable.ic_action_refresh)
                    binding.notifBtnPrimary.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onRerunClick(item, runId)
                    }

                    binding.notifBtnSecondary.visibility = View.VISIBLE
                    binding.notifBtnSecondary.text = ctx.getString(R.string.center_action_download)
                    binding.notifBtnSecondary.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onDownloadArtifactsClick(item, runId)
                    }

                    if (item.targetUri != null) {
                        binding.notifBtnTertiary.visibility = View.VISIBLE
                        binding.notifBtnTertiary.text = ctx.getString(R.string.center_action_github)
                        binding.notifBtnTertiary.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onItemClick(item)
                        }
                    }
                }

                (item.category == NotificationCategory.COMMIT || item.category == NotificationCategory.PULL_REQUEST) &&
                    item.targetUri != null -> {
                    binding.notifActionsRow.visibility = View.VISIBLE

                    binding.notifBtnPrimary.visibility = View.VISIBLE
                    binding.notifBtnPrimary.text = ctx.getString(R.string.center_action_view_diff)
                    binding.notifBtnPrimary.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onViewDiffClick(item)
                    }

                    binding.notifBtnTertiary.visibility = View.VISIBLE
                    binding.notifBtnTertiary.text = ctx.getString(R.string.center_action_github)
                    binding.notifBtnTertiary.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onItemClick(item)
                    }
                }

                item.targetUri != null -> {
                    binding.notifActionsRow.visibility = View.VISIBLE
                    binding.notifBtnTertiary.visibility = View.VISIBLE
                    binding.notifBtnTertiary.text = ctx.getString(R.string.center_action_github)
                    binding.notifBtnTertiary.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onItemClick(item)
                    }
                }

                else -> {
                    binding.notifActionsRow.visibility = View.GONE
                }
            }
        }

        private fun extractWorkflowRunId(item: NotificationItem): String? {
            val segments = item.targetUri?.pathSegments.orEmpty()
            val runsIdx = segments.indexOf("runs")
            if (runsIdx >= 0 && runsIdx + 1 < segments.size) {
                val candidate = segments[runsIdx + 1].trim()
                if (candidate.all { it.isDigit() } && candidate.isNotEmpty()) {
                    return candidate
                }
            }
            if (item.id.startsWith("wf_web_")) {
                val tail = item.id.substringAfterLast('_')
                if (tail.all { it.isDigit() } && tail.isNotEmpty()) return tail
            }
            return null
        }

        private fun formatShortTimestamp(raw: String): String {
            if (raw.length >= 16 && raw.contains("T")) {
                return raw.substring(5, 16).replace("T", " ")
            }
            return raw
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<NotificationItem>() {
            override fun areItemsTheSame(oldItem: NotificationItem, newItem: NotificationItem): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: NotificationItem, newItem: NotificationItem): Boolean =
                oldItem == newItem
        }
    }
}
