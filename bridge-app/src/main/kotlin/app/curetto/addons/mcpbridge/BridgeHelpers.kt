package app.curetto.addons.mcpbridge

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import app.curetto.addons.R
import app.curetto.addons.mcpbridge.data.CurettoIpcClient
import app.curetto.addons.mcpbridge.data.IpcPing
import app.curetto.addons.runtime.AddonLocaleHelper
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun checkHealth(context: Context, localeTag: String? = null): BridgeHealth {
    val localizedContext = AddonLocaleHelper.localizedContext(context, localeTag)
    if (!CurettoIpcClient.isTargetInstalled(context)) {
        return BridgeHealth.Error(
            localizedContext.getString(
                R.string.health_error_target_missing,
                CurettoIpcClient.TARGET_PACKAGE
            )
        )
    }
    return CurettoIpcClient(context, localeTag).ping().fold(
        onSuccess = { ping: IpcPing ->
            if (ping.ok) {
                BridgeHealth.Ok(ping.appVersion, ping.missingSortKeyCount)
            } else {
                BridgeHealth.Error(
                    localizedContext.getString(R.string.health_error_not_ready)
                )
            }
        },
        onFailure = { error: Throwable ->
            BridgeHealth.Error(
                localizedContext.getString(
                    R.string.health_error_signature,
                    error.message ?: error.javaClass.simpleName
                )
            )
        }
    )
}

internal fun buildMcpClientConfig(port: Int, token: String): String = buildJsonObject {
    put(
        "mcpServers",
        buildJsonObject {
            put(
                "curetto",
                buildJsonObject {
                    put("url", "http://127.0.0.1:$port/mcp")
                    put(
                        "headers",
                        buildJsonObject {
                            put("Authorization", "Bearer $token")
                        }
                    )
                }
            )
        }
    )
}.toString()

/** Single source of truth for MCP sort-key instructions shared by discovery and UI copy prompt. */
internal const val SORT_KEY_INSTRUCTIONS: String =
    "Use get_missing_sort_keys to page through tracks missing a title sort key; upsert each " +
        "with trackFingerprint and a non-blank titleSortKey (artistSortKey is optional and does " +
        "not clear missing state). Provide accurate official full-width Katakana readings for " +
        "Japanese Kanji/ateji (e.g. 「涙×」->「ナミダジャナイ」); skip pure English or " +
        "already-kana titles. Query playback statistics for a time range with get_playback_stats."

internal fun buildSortKeyPrompt(): String =
    "Connect to the local Curetto Bridge MCP server using the configured URL and Bearer token.\n" +
        SORT_KEY_INSTRUCTIONS +
        "\nNever fabricate trackFingerprint and continue paging until hasMore is false."

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val powerManager = context.getSystemService(PowerManager::class.java) ?: return false
    return powerManager.isIgnoringBatteryOptimizations(context.packageName)
}

internal fun hasNotificationPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
    ) == PackageManager.PERMISSION_GRANTED
}

/**
 * Android 17 (API 37) gates "accepting an incoming TCP connection" behind the
 * `ACCESS_LOCAL_NETWORK` runtime permission. Older platforms do not know the permission at all
 * and would report it as denied, so they are treated as granted.
 */
internal fun hasLocalNetworkPermission(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return true
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_LOCAL_NETWORK
    ) == PackageManager.PERMISSION_GRANTED
}

internal sealed interface BridgeHealth {
    data object Checking : BridgeHealth

    data class Ok(val version: String, val missingSortKeyCount: Int?) : BridgeHealth

    data class Error(val message: String) : BridgeHealth
}

internal const val PORT_MIN = 1024

internal const val PORT_MAX = 65535
