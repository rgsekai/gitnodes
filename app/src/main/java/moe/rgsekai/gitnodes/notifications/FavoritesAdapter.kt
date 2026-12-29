package moe.rgsekai.gitnodes.notifications

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import moe.rgsekai.gitnodes.databinding.ItemFavoriteRepoBinding

class FavoritesAdapter(
    private val showRemoveButton: Boolean = true,
    private val showPinButton: Boolean = false,
    private val onRepoClick: (String) -> Unit,
    private val onRepoLongClick: (String) -> Unit = {},
    private val onRemoveClick: (String) -> Unit = {},
    private val onPinClick: (String) -> Unit = {}
) : ListAdapter<String, FavoritesAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemFavoriteRepoBinding.inflate(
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
        private val binding: ItemFavoriteRepoBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(slug: String) {
            val parts = slug.split("/", limit = 2)
            binding.repoOwner.text = parts.getOrElse(0) { "" }
            binding.repoName.text = parts.getOrElse(1) { slug }

            binding.root.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onRepoClick(slug)
            }
            binding.root.setOnLongClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onRepoLongClick(slug)
                true
            }

            binding.pinFavoriteButton.visibility = if (showPinButton) View.VISIBLE else View.GONE
            binding.pinFavoriteButton.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onPinClick(slug)
            }

            binding.removeFavoriteButton.visibility = if (showRemoveButton) View.VISIBLE else View.GONE
            binding.removeFavoriteButton.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onRemoveClick(slug)
            }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<String>() {
            override fun areItemsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
            override fun areContentsTheSame(oldItem: String, newItem: String): Boolean = oldItem == newItem
        }
    }
}
