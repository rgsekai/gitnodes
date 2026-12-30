package moe.rgsekai.gitnodes.downloads

import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.databinding.ItemDownloadHistoryBinding

class DownloadHistoryAdapter(
    private val onPauseResumeClick: () -> Unit,
    private val onCancelActiveClick: () -> Unit,
    private val onOpenClick: (DownloadHistoryItem) -> Unit,
    private val onDeleteClick: (DownloadHistoryItem) -> Unit,
    private val onRetryClick: (DownloadHistoryItem) -> Unit
) : ListAdapter<DownloadHistoryAdapter.UiRow, DownloadHistoryAdapter.ViewHolder>(DIFF_CALLBACK) {

    data class UiRow(
        val item: DownloadHistoryItem,
        val isAvailableOnDevice: Boolean
    )

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemDownloadHistoryBinding.inflate(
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
        private val binding: ItemDownloadHistoryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(row: UiRow) {
            val ctx = binding.root.context
            val item = row.item
            binding.historyFileName.text = item.fileName

            val downloadedText = Formatter.formatShortFileSize(ctx, item.bytesDownloaded.coerceAtLeast(0L))
            val totalText = if (item.totalBytes > 0L) {
                Formatter.formatShortFileSize(ctx, item.totalBytes)
            } else {
                null
            }

            when (item.phase) {
                DownloadPhase.DOWNLOADING, DownloadPhase.PAUSED -> {
                    binding.historyProgressBar.visibility = View.VISIBLE
                    if (item.totalBytes > 0L) {
                        val pct = ((item.bytesDownloaded * 100L) / item.totalBytes).toInt().coerceIn(0, 100)
                        binding.historyProgressBar.isIndeterminate = false
                        binding.historyProgressBar.setProgressCompat(pct, true)
                    } else {
                        binding.historyProgressBar.isIndeterminate = true
                    }

                    val sizeLine = if (totalText != null) "$downloadedText / $totalText" else downloadedText
                    binding.historyStatusText.text = if (item.phase == DownloadPhase.PAUSED) {
                        "${ctx.getString(R.string.download_paused)} • $sizeLine"
                    } else {
                        sizeLine
                    }

                    binding.historyActionsRow.visibility = View.VISIBLE
                    if (item.canPause) {
                        binding.historyPrimaryBtn.visibility = View.VISIBLE
                        binding.historyPrimaryBtn.text = if (item.phase == DownloadPhase.PAUSED) {
                            ctx.getString(R.string.download_resume)
                        } else {
                            ctx.getString(R.string.download_pause)
                        }
                        binding.historyPrimaryBtn.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onPauseResumeClick()
                        }
                    } else {
                        binding.historyPrimaryBtn.visibility = View.GONE
                    }

                    binding.historySecondaryBtn.visibility = View.VISIBLE
                    binding.historySecondaryBtn.text = ctx.getString(R.string.cancel)
                    binding.historySecondaryBtn.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onCancelActiveClick()
                    }
                }

                DownloadPhase.COMPLETED -> {
                    binding.historyProgressBar.visibility = View.GONE
                    val timeAgo = if (item.timestampMs > 0L) {
                        DateUtils.getRelativeTimeSpanString(
                            item.timestampMs,
                            System.currentTimeMillis(),
                            DateUtils.MINUTE_IN_MILLIS
                        ).toString()
                    } else {
                        ""
                    }
                    val parts = mutableListOf(downloadedText)
                    if (timeAgo.isNotEmpty()) parts.add(timeAgo)
                    if (!row.isAvailableOnDevice) {
                        parts.add(ctx.getString(R.string.download_removed_from_device))
                    }
                    binding.historyStatusText.text = parts.joinToString(" • ")

                    binding.historyActionsRow.visibility = View.VISIBLE
                    if (row.isAvailableOnDevice) {
                        binding.historyPrimaryBtn.visibility = View.VISIBLE
                        binding.historyPrimaryBtn.text = ctx.getString(R.string.download_open)
                        binding.historyPrimaryBtn.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onOpenClick(item)
                        }
                    } else if (item.url.startsWith("https://", ignoreCase = true)) {
                        binding.historyPrimaryBtn.visibility = View.VISIBLE
                        binding.historyPrimaryBtn.text = ctx.getString(R.string.download_retry)
                        binding.historyPrimaryBtn.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onRetryClick(item)
                        }
                    } else {
                        binding.historyPrimaryBtn.visibility = View.GONE
                    }

                    binding.historySecondaryBtn.visibility = View.VISIBLE
                    binding.historySecondaryBtn.text = if (row.isAvailableOnDevice) {
                        ctx.getString(R.string.download_delete)
                    } else {
                        ctx.getString(R.string.remove)
                    }
                    binding.historySecondaryBtn.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onDeleteClick(item)
                    }
                }

                DownloadPhase.FAILED, DownloadPhase.CANCELLED -> {
                    binding.historyProgressBar.visibility = View.GONE
                    binding.historyStatusText.text = if (item.phase == DownloadPhase.CANCELLED) {
                        ctx.getString(R.string.download_cancelled)
                    } else {
                        ctx.getString(R.string.download_failed)
                    }
                    binding.historyActionsRow.visibility = View.VISIBLE
                    if (item.url.startsWith("https://", ignoreCase = true)) {
                        binding.historyPrimaryBtn.visibility = View.VISIBLE
                        binding.historyPrimaryBtn.text = ctx.getString(R.string.download_retry)
                        binding.historyPrimaryBtn.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onRetryClick(item)
                        }
                    } else {
                        binding.historyPrimaryBtn.visibility = View.GONE
                    }

                    binding.historySecondaryBtn.visibility = View.VISIBLE
                    binding.historySecondaryBtn.text = ctx.getString(R.string.remove)
                    binding.historySecondaryBtn.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onDeleteClick(item)
                    }
                }
            }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<UiRow>() {
            override fun areItemsTheSame(oldItem: UiRow, newItem: UiRow): Boolean =
                oldItem.item.id == newItem.item.id

            override fun areContentsTheSame(oldItem: UiRow, newItem: UiRow): Boolean =
                oldItem == newItem
        }
    }
}
