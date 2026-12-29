package moe.rgsekai.gitnodes.ui

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import moe.rgsekai.gitnodes.GitNodesApp
import moe.rgsekai.gitnodes.R
import moe.rgsekai.gitnodes.config.ConfigStore
import moe.rgsekai.gitnodes.databinding.ActivityNavbarStyleBinding

class NavBarStyleActivity : AppCompatActivity() {

    private lateinit var binding: ActivityNavbarStyleBinding
    private lateinit var configStore: ConfigStore

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityNavbarStyleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.navbarStyleRoot) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        configStore = (application as GitNodesApp).configStore
        val isDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (isDark && configStore.isOledDarkEnabled) {
            binding.navbarStyleRoot.setBackgroundColor(android.graphics.Color.BLACK)
        }

        binding.toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        binding.toolbar.setNavigationOnClickListener { finish() }

        val currentStyle = configStore.navbarStyle
        binding.previewBottomBar.setStyle(currentStyle, 0)
        binding.previewBottomBar.setOnTabSelectedListener { true }

        val checkedId = when (currentStyle) {
            ConfigStore.NAV_STYLE_EXPANDING_PILL -> R.id.radioExpandingPill
            ConfigStore.NAV_STYLE_DOCKED_BAR -> R.id.radioDockedBar
            ConfigStore.NAV_STYLE_MINIMAL_GLOW -> R.id.radioMinimalGlow
            ConfigStore.NAV_STYLE_TRANSLUCENT_FADE -> R.id.radioTranslucentFade
            else -> R.id.radioFloatingPill
        }
        binding.styleRadioGroup.check(checkedId)

        binding.styleRadioGroup.setOnCheckedChangeListener { _, id ->
            val style = when (id) {
                R.id.radioExpandingPill -> ConfigStore.NAV_STYLE_EXPANDING_PILL
                R.id.radioDockedBar -> ConfigStore.NAV_STYLE_DOCKED_BAR
                R.id.radioMinimalGlow -> ConfigStore.NAV_STYLE_MINIMAL_GLOW
                R.id.radioTranslucentFade -> ConfigStore.NAV_STYLE_TRANSLUCENT_FADE
                else -> ConfigStore.NAV_STYLE_FLOATING_PILL
            }
            configStore.navbarStyle = style
            binding.previewBottomBar.setStyle(style, 0)
            setResult(RESULT_OK)
        }
    }
}
