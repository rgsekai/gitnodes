package moe.rgsekai.gitnodes.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore

class OrbitBottomBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    data class TabSpec(
        val id: Int,
        @DrawableRes val iconRes: Int,
        @StringRes val labelRes: Int
    )

    private val tabs = listOf(
        TabSpec(R.id.nav_home, R.drawable.ic_nav_home, R.string.nav_home),
        TabSpec(R.id.nav_quick, R.drawable.ic_nav_quick, R.string.nav_quick),
        TabSpec(R.id.nav_center, R.drawable.ic_nav_inbox, R.string.nav_center),
        TabSpec(R.id.nav_profile, R.drawable.ic_nav_profile, R.string.nav_profile),
        TabSpec(R.id.nav_settings, R.drawable.ic_nav_more_shapes, R.string.nav_more)
    )

    var selectedTabId: Int = R.id.nav_home
        private set

    var styleMode: Int = ConfigStore.NAV_STYLE_FLOATING_PILL
        private set

    var centerBadgeCount: Int = 0
        private set

    private var bottomInsetPx: Int = 0
    private var isOledDarkEnabled: Boolean = false
    private var isBarHidden: Boolean = false
    private var onTabSelectedListener: ((Int) -> Boolean)? = null
    private var onBarHiddenChangedListener: ((Boolean) -> Unit)? = null

    private val barContainer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
    }

    init {
        addView(barContainer)
        rebuild()
    }

    fun setOnTabSelectedListener(listener: (Int) -> Boolean) {
        onTabSelectedListener = listener
    }

    fun setOnBarHiddenChangedListener(listener: (Boolean) -> Unit) {
        onBarHiddenChangedListener = listener
    }

    fun selectTab(tabId: Int) {
        if (selectedTabId == tabId) return
        selectedTabId = tabId
        rebuild(animate = true)
    }

    fun setStyle(style: Int, bottomInset: Int, oledDark: Boolean = isOledDarkEnabled) {
        styleMode = style
        bottomInsetPx = bottomInset
        isOledDarkEnabled = oledDark
        rebuild(animate = false)
        if (!isOverlayStyle()) {
            setBarHidden(false, animate = false)
        }
    }

    fun setBarHidden(hidden: Boolean, animate: Boolean = true) {
        if (isBarHidden == hidden) return
        isBarHidden = hidden
        onBarHiddenChangedListener?.invoke(hidden)
        val d = resources.displayMetrics.density
        val targetY = if (hidden) {
            (height.takeIf { it > 0 } ?: (104 * d).toInt()).toFloat() + (24 * d)
        } else {
            0f
        }
        val targetAlpha = if (hidden) 0f else 1f
        animate().cancel()
        if (animate) {
            animate()
                .translationY(targetY)
                .alpha(targetAlpha)
                .setDuration(200L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        } else {
            translationY = targetY
            alpha = targetAlpha
        }
    }

    fun setCenterBadge(count: Int) {
        if (centerBadgeCount == count) return
        centerBadgeCount = count
        rebuild(animate = false)
    }

    fun isOverlayStyle(): Boolean = styleMode != ConfigStore.NAV_STYLE_DOCKED_BAR

    private fun rebuild(animate: Boolean = false) {
        if (animate) {
            TransitionManager.beginDelayedTransition(
                barContainer,
                AutoTransition().setDuration(180)
            )
        }

        val d = resources.displayMetrics.density
        val isDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val useOled = isDark && isOledDarkEnabled
        val surfaceContainer = if (useOled) {
            Color.rgb(10, 10, 10)
        } else {
            MaterialColors.getColor(
                this,
                com.google.android.material.R.attr.colorSurfaceContainer
            )
        }
        val scaffoldBg = if (useOled) {
            Color.BLACK
        } else {
            MaterialColors.getColor(
                this,
                android.R.attr.colorBackground
            )
        }
        val primary = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimary
        )
        val onSurface = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurface
        )
        val onSurfaceVariant = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        val outline = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOutlineVariant
        )

        barContainer.removeAllViews()
        background = null
        setPadding(0, 0, 0, 0)
        elevation = 0f

        val containerLp = barContainer.layoutParams as LayoutParams

        when (styleMode) {
            ConfigStore.NAV_STYLE_DOCKED_BAR -> {
                containerLp.width = LayoutParams.MATCH_PARENT
                containerLp.height = (66 * d).toInt()
                containerLp.gravity = Gravity.BOTTOM
                containerLp.setMargins(0, 0, 0, 0)
                setPadding(0, 0, 0, bottomInsetPx)
                setBackgroundColor(surfaceContainer)
                barContainer.setPadding((6 * d).toInt(), (4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt())
                barContainer.background = GradientDrawable().apply {
                    setColor(surfaceContainer)
                    setStroke((1 * d).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(outline, 140))
                }
            }

            ConfigStore.NAV_STYLE_TRANSLUCENT_FADE -> {
                containerLp.width = LayoutParams.MATCH_PARENT
                containerLp.height = (62 * d).toInt()
                containerLp.gravity = Gravity.BOTTOM
                containerLp.setMargins(0, 0, 0, 0)
                setPadding(0, (8 * d).toInt(), 0, bottomInsetPx)
                barContainer.background = null
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        ColorUtils.setAlphaComponent(scaffoldBg, 0),
                        ColorUtils.setAlphaComponent(scaffoldBg, 210),
                        ColorUtils.setAlphaComponent(scaffoldBg, 250)
                    )
                )
            }

            ConfigStore.NAV_STYLE_EXPANDING_PILL -> {
                containerLp.width = LayoutParams.WRAP_CONTENT
                containerLp.height = (58 * d).toInt()
                containerLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                val hMargin = (14 * d).toInt()
                val bMargin = (12 * d).toInt() + bottomInsetPx
                containerLp.setMargins(hMargin, 0, hMargin, bMargin)
                barContainer.setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                barContainer.background = GradientDrawable().apply {
                    setColor(surfaceContainer)
                    cornerRadius = 30 * d
                    setStroke((0.8f * d).toInt(), ColorUtils.setAlphaComponent(outline, 150))
                }
                barContainer.elevation = 10 * d
            }

            ConfigStore.NAV_STYLE_MINIMAL_GLOW -> {
                containerLp.width = LayoutParams.WRAP_CONTENT
                containerLp.height = (52 * d).toInt()
                containerLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                val bMargin = (14 * d).toInt() + bottomInsetPx
                containerLp.setMargins((16 * d).toInt(), 0, (16 * d).toInt(), bMargin)
                barContainer.setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
                barContainer.background = GradientDrawable().apply {
                    setColor(surfaceContainer)
                    cornerRadius = 28 * d
                    setStroke((0.8f * d).toInt(), ColorUtils.setAlphaComponent(outline, 150))
                }
                barContainer.elevation = 10 * d
            }

            else -> { // NAV_STYLE_FLOATING_PILL
                containerLp.width = LayoutParams.MATCH_PARENT
                containerLp.height = (66 * d).toInt()
                containerLp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                val hMargin = (14 * d).toInt()
                val bMargin = (12 * d).toInt() + bottomInsetPx
                containerLp.setMargins(hMargin, 0, hMargin, bMargin)
                barContainer.setPadding((6 * d).toInt(), (5 * d).toInt(), (6 * d).toInt(), (5 * d).toInt())
                barContainer.background = GradientDrawable().apply {
                    setColor(surfaceContainer)
                    cornerRadius = 33 * d
                    setStroke((1 * d).toInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(outline, 150))
                }
                barContainer.elevation = 10 * d
            }
        }
        barContainer.layoutParams = containerLp

        for (tab in tabs) {
            val isSelected = tab.id == selectedTabId
            val itemView = buildTabView(
                tab = tab,
                isSelected = isSelected,
                d = d,
                primary = primary,
                onSurface = onSurface,
                onSurfaceVariant = onSurfaceVariant
            )
            barContainer.addView(itemView)
        }
    }

    private fun buildTabView(
        tab: TabSpec,
        isSelected: Boolean,
        d: Float,
        primary: Int,
        onSurface: Int,
        onSurfaceVariant: Int
    ): View {
        val showBadge = tab.id == R.id.nav_center && centerBadgeCount > 0

        fun iconWithBadge(tintColor: Int, iconSizeDp: Int): FrameLayout {
            val frame = FrameLayout(context)
            val iv = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, tab.iconRes))
                setColorFilter(tintColor)
                val sz = (iconSizeDp * d).toInt()
                layoutParams = LayoutParams(sz, sz, Gravity.CENTER)
            }
            frame.addView(iv)
            if (showBadge) {
                val dot = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(primary)
                    }
                    val dotSize = (7 * d).toInt()
                    layoutParams = LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END)
                }
                frame.addView(dot)
            }
            return frame
        }

        val wrapper: View = when (styleMode) {
            ConfigStore.NAV_STYLE_EXPANDING_PILL -> {
                val fg = if (isSelected) primary else onSurfaceVariant
                LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    val hPad = if (isSelected) (14 * d).toInt() else (12 * d).toInt()
                    setPadding(hPad, (8 * d).toInt(), hPad, (8 * d).toInt())
                    background = if (isSelected) {
                        GradientDrawable().apply {
                            setColor(ColorUtils.setAlphaComponent(primary, 40))
                            cornerRadius = 22 * d
                        }
                    } else null
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.MATCH_PARENT
                    ).apply {
                        setMargins((2 * d).toInt(), 0, (2 * d).toInt(), 0)
                    }
                    layoutParams = lp
                    addView(iconWithBadge(fg, 22))
                    if (isSelected) {
                        val tv = TextView(context).apply {
                            text = context.getString(tab.labelRes)
                            textSize = 12f
                            maxLines = 1
                            setTextColor(fg)
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                            setPadding((6 * d).toInt(), 0, 0, 0)
                        }
                        addView(tv)
                    }
                }
            }

            ConfigStore.NAV_STYLE_MINIMAL_GLOW -> {
                val fg = if (isSelected) primary else onSurfaceVariant
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        (56 * d).toInt(),
                        LinearLayout.LayoutParams.MATCH_PARENT
                    )
                    addView(iconWithBadge(fg, 23))
                    val glowBar = View(context).apply {
                        background = GradientDrawable().apply {
                            setColor(if (isSelected) primary else Color.TRANSPARENT)
                            cornerRadius = 2 * d
                        }
                        val lp = LinearLayout.LayoutParams(
                            if (isSelected) (16 * d).toInt() else 0,
                            (3 * d).toInt()
                        ).apply {
                            topMargin = (4 * d).toInt()
                        }
                        layoutParams = lp
                    }
                    addView(glowBar)
                }
            }

            ConfigStore.NAV_STYLE_DOCKED_BAR -> {
                val fg = if (isSelected) onSurface else onSurfaceVariant
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        setMargins((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
                    }
                    background = if (isSelected) {
                        GradientDrawable().apply {
                            setColor(ColorUtils.setAlphaComponent(primary, 42))
                            cornerRadius = 18 * d
                        }
                    } else null
                    addView(iconWithBadge(if (isSelected) primary else fg, 21))
                    val tv = TextView(context).apply {
                        text = context.getString(tab.labelRes)
                        textSize = 11f
                        maxLines = 1
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        setTextColor(if (isSelected) primary else fg)
                        setTypeface(
                            typeface,
                            if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                        )
                        setPadding(0, (2 * d).toInt(), 0, 0)
                    }
                    addView(tv)
                }
            }

            ConfigStore.NAV_STYLE_TRANSLUCENT_FADE -> {
                val fg = if (isSelected) onSurface else onSurfaceVariant
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    )
                    addView(iconWithBadge(if (isSelected) primary else fg, 22))
                    val tv = TextView(context).apply {
                        text = context.getString(tab.labelRes)
                        textSize = 10.5f
                        maxLines = 1
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        setTextColor(if (isSelected) primary else fg)
                        setTypeface(
                            typeface,
                            if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                        )
                        setPadding(0, (3 * d).toInt(), 0, 0)
                    }
                    addView(tv)
                }
            }

            else -> { // NAV_STYLE_FLOATING_PILL
                val fg = if (isSelected) onSurface else onSurfaceVariant
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1f
                    ).apply {
                        setMargins((2 * d).toInt(), (1 * d).toInt(), (2 * d).toInt(), (1 * d).toInt())
                    }
                    background = if (isSelected) {
                        GradientDrawable().apply {
                            setColor(ColorUtils.setAlphaComponent(primary, 44))
                            cornerRadius = 24 * d
                        }
                    } else null
                    addView(iconWithBadge(if (isSelected) primary else fg, 20))
                    val tv = TextView(context).apply {
                        text = context.getString(tab.labelRes)
                        textSize = 10.5f
                        maxLines = 1
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        setTextColor(if (isSelected) primary else fg)
                        setTypeface(
                            typeface,
                            if (isSelected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
                        )
                        setPadding(0, (2 * d).toInt(), 0, 0)
                    }
                    addView(tv)
                }
            }
        }

        wrapper.isClickable = true
        wrapper.isFocusable = true
        wrapper.setOnClickListener { v ->
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            val consumed = onTabSelectedListener?.invoke(tab.id) ?: true
            if (consumed) {
                selectedTabId = tab.id
                rebuild(animate = true)
            }
        }
        return wrapper
    }
}
