package moe.rgsekai.gitnodes.search

import android.content.res.ColorStateList
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.databinding.ItemUniversalSearchBinding
import java.util.Locale

class UniversalSearchAdapter(
    private val onItemClick: (UniversalSearchItem) -> Unit,
    private val onPinRepoClick: (String) -> Unit
) : ListAdapter<UniversalSearchItem, UniversalSearchAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemUniversalSearchBinding.inflate(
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
        private val binding: ItemUniversalSearchBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: UniversalSearchItem) {
            val ctx = binding.root.context
            binding.searchItemPinButton.visibility = View.GONE
            binding.searchItemSubtitle.visibility = View.GONE
            binding.searchItemMeta.visibility = View.GONE

            when (item) {
                is UniversalSearchItem.DirectTarget -> {
                    val (badgeColor, iconRes, typeLabel) = when (item.kind) {
                        DirectKind.URL -> Triple(
                            R.color.gn_badge_blue,
                            R.drawable.ic_nav_explore,
                            ctx.getString(R.string.quick_search_type_url)
                        )
                        DirectKind.REPOSITORY -> Triple(
                            R.color.gn_badge_green,
                            R.drawable.ic_nav_repos,
                            ctx.getString(R.string.quick_search_type_repo)
                        )
                        DirectKind.PERSON -> Triple(
                            R.color.gn_badge_purple,
                            R.drawable.ic_nav_profile,
                            ctx.getString(R.string.quick_search_type_person)
                        )
                    }
                    binding.searchItemBadge.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, badgeColor))
                    binding.searchItemIcon.setImageResource(iconRes)
                    binding.searchItemTitle.text = item.title
                    binding.searchItemTypeBadge.text = typeLabel
                    binding.searchItemSubtitle.text = item.subtitle
                    binding.searchItemSubtitle.visibility = View.VISIBLE
                    binding.searchItemMeta.text = ctx.getString(R.string.quick_search_direct_open)
                    binding.searchItemMeta.visibility = View.VISIBLE

                    val slug = item.repoSlug
                    if (!slug.isNullOrBlank()) {
                        binding.searchItemPinButton.visibility = View.VISIBLE
                        binding.searchItemPinButton.setOnClickListener { view ->
                            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            onPinRepoClick(slug)
                        }
                    }
                }

                is UniversalSearchItem.PersonResult -> {
                    val isOrg = item.accountType.equals("Organization", ignoreCase = true)
                    val badgeColor = if (isOrg) R.color.gn_badge_orange else R.color.gn_badge_purple
                    val iconRes = if (isOrg) R.drawable.ic_work_orgs else R.drawable.ic_nav_profile
                    val typeLabel = if (isOrg) {
                        ctx.getString(R.string.quick_search_type_org)
                    } else {
                        ctx.getString(R.string.quick_search_type_dev)
                    }

                    binding.searchItemBadge.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, badgeColor))
                    binding.searchItemIcon.setImageResource(iconRes)
                    binding.searchItemTitle.text = "@${item.login}"
                    binding.searchItemTypeBadge.text = typeLabel
                    if (item.htmlUrl.isNotEmpty()) {
                        binding.searchItemSubtitle.text = item.htmlUrl
                        binding.searchItemSubtitle.visibility = View.VISIBLE
                    }
                }

                is UniversalSearchItem.RepoResult -> {
                    binding.searchItemBadge.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.gn_badge_slate))
                    binding.searchItemIcon.setImageResource(R.drawable.ic_nav_repos)
                    binding.searchItemTitle.text = item.fullName
                    binding.searchItemTypeBadge.text = if (item.isPrivate) {
                        ctx.getString(R.string.quick_search_type_private_repo)
                    } else {
                        ctx.getString(R.string.quick_search_type_repo)
                    }

                    if (item.description.isNotEmpty()) {
                        binding.searchItemSubtitle.text = item.description
                        binding.searchItemSubtitle.visibility = View.VISIBLE
                    }

                    val metaParts = mutableListOf<String>()
                    if (item.language.isNotEmpty()) metaParts.add(item.language)
                    metaParts.add("★ ${formatCount(item.stars)}")
                    binding.searchItemMeta.text = metaParts.joinToString("  •  ")
                    binding.searchItemMeta.visibility = View.VISIBLE

                    binding.searchItemPinButton.visibility = View.VISIBLE
                    binding.searchItemPinButton.setOnClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onPinRepoClick(item.fullName)
                    }
                }

                is UniversalSearchItem.WebSearchFallback -> {
                    binding.searchItemBadge.backgroundTintList =
                        ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.gn_badge_blue))
                    binding.searchItemIcon.setImageResource(R.drawable.ic_action_search)
                    binding.searchItemTitle.text =
                        ctx.getString(R.string.quick_search_web_fallback, item.query)
                    binding.searchItemTypeBadge.text = ctx.getString(R.string.quick_search_type_web)
                }
            }

            binding.searchItemCard.setOnClickListener { view ->
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onItemClick(item)
            }
        }

        private fun formatCount(count: Int): String {
            return when {
                count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
                count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000.0)
                else -> count.toString()
            }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<UniversalSearchItem>() {
            override fun areItemsTheSame(
                oldItem: UniversalSearchItem,
                newItem: UniversalSearchItem
            ): Boolean = oldItem == newItem

            override fun areContentsTheSame(
                oldItem: UniversalSearchItem,
                newItem: UniversalSearchItem
            ): Boolean = oldItem == newItem
        }
    }
}
