package app.curetto.player.navigation

import android.view.WindowInsetsController
import androidx.activity.compose.LocalActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.graphics.drawable.toDrawable
import app.curetto.player.core.designsystem.theme.LocalTargetColorScheme

@Composable
internal fun WindowAppearanceSync(darkTheme: Boolean) {
    // Reading LocalConfiguration re-invokes only this helper on in-place config changes; its
    // SideEffect re-applies after enableEdgeToEdge()'s onConfigurationChanged hook, which follows
    // system night mode rather than the in-app theme override.
    LocalConfiguration.current
    val activity = LocalActivity.current
    val background = (LocalTargetColorScheme.current ?: MaterialTheme.colorScheme).background
    val windowBackground = remember(background) { background.toArgb().toDrawable() }
    SideEffect {
        val window = activity?.window ?: return@SideEffect
        window.setBackgroundDrawable(windowBackground)
        val appearanceMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(
            if (darkTheme) 0 else appearanceMask,
            appearanceMask
        )
    }
}
