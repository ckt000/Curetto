package app.curetto.player.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** One-shot request to open a specific add-on in Settings, produced by an external intent. */
data class OpenAddonEvent(val token: Long, val packageName: String, val addonId: String)

@Serializable
data object LibraryHomeKey : NavKey

@Serializable
data object StatsHomeKey : NavKey

@Serializable
data object SettingsHomeKey : NavKey

/**
 * Root destination that renders the whole app shell: the Material 3
 * [androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold] with its own
 * Navigation 3 [androidx.navigation3.ui.NavDisplay] for the three top-level back stacks.
 */
@Serializable
data object ShellKey : NavKey

/**
 * Root destination for the full-screen Now Playing sheet. It is rendered by
 * [NowPlayingOverlaySceneStrategy] as an [androidx.navigation3.scene.OverlayScene] above the
 * shell, so it covers the navigation rail as well as the content.
 */
@Serializable
data object NowPlayingKey : NavKey

internal const val SHELL_CONTENT_KEY = "root:shell"
internal const val NOW_PLAYING_CONTENT_KEY = "root:now_playing"
