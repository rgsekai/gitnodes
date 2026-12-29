package moe.rgsekai.gitnodes.tabs

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.databinding.ItemBrowserTabCardBinding
import moe.rgsekai.gitnodes.databinding.ItemBrowserTabThumbBinding

class TabSwitcherAdapter(
    private val onTabClick: (BrowserTab) -> Unit,
    private val onTabClose: (BrowserTab) -> Unit
) : RecyclerView.Adapter<TabSwitcherAdapter.ViewHolder>() {

    private var tabs: List<BrowserTab> = emptyList()
    private var activeTabId: String = ""

    fun submit(tabs: List<BrowserTab>, activeId: String) {
        this.tabs = tabs
        this.activeTabId = activeId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBrowserTabCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(tabs[position], tabs[position].id == activeTabId)
    }

    override fun getItemCount(): Int = tabs.size

    inner class ViewHolder(
        private val binding: ItemBrowserTabCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(tab: BrowserTab, isActive: Boolean) {
            val d = binding.root.resources.displayMetrics.density
            val primary = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimary)
            val outline = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutlineVariant)
            binding.tabCardRoot.strokeColor = if (isActive) primary else outline
            binding.tabCardRoot.strokeWidth = ((if (isActive) 2.2f else 1f) * d).toInt()

            binding.tabCardTitle.text = tab.title.ifBlank {
                tab.url.ifBlank { binding.root.context.getString(R.string.app_name) }
            }

            val bmp = tab.previewBitmap
            if (bmp != null && !bmp.isRecycled) {
                binding.tabCardPreview.visibility = View.VISIBLE
                binding.tabCardPreview.setImageBitmap(bmp)
                binding.tabCardFallbackUrl.visibility = View.GONE
            } else {
                binding.tabCardPreview.visibility = View.GONE
                binding.tabCardFallbackUrl.visibility = View.VISIBLE
                binding.tabCardFallbackUrl.text = tab.url
            }

            binding.tabCardRoot.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onTabClick(tab)
            }
            binding.tabCardClose.setOnClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onTabClose(tab)
            }
        }
    }
}

class TabThumbAdapter(
    private val onThumbClick: (Int) -> Unit
) : RecyclerView.Adapter<TabThumbAdapter.ViewHolder>() {

    private var tabs: List<BrowserTab> = emptyList()
    private var activeTabId: String = ""

    fun submit(tabs: List<BrowserTab>, activeId: String) {
        this.tabs = tabs
        this.activeTabId = activeId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemBrowserTabThumbBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(tabs[position], position, tabs[position].id == activeTabId)
    }

    override fun getItemCount(): Int = tabs.size

    inner class ViewHolder(
        private val binding: ItemBrowserTabThumbBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(tab: BrowserTab, position: Int, isActive: Boolean) {
            val d = binding.root.resources.displayMetrics.density
            val primary = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorPrimary)
            val outline = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutlineVariant)
            binding.tabThumbRoot.strokeColor = if (isActive) primary else outline
            binding.tabThumbRoot.strokeWidth = ((if (isActive) 2f else 1f) * d).toInt()

            val bmp = tab.previewBitmap
            if (bmp != null && !bmp.isRecycled) {
                binding.tabThumbImage.setImageBitmap(bmp)
            } else {
                binding.tabThumbImage.setImageResource(R.mipmap.ic_launcher_round)
            }
            binding.tabThumbRoot.setOnClickListener {
                onThumbClick(position)
            }
        }
    }
}
