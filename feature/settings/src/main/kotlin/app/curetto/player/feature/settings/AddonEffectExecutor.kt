package app.curetto.player.feature.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.PersistableBundle
import android.provider.Settings
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarVisuals
import androidx.core.net.toUri
import app.curetto.addon.api.AddonContract
import app.curetto.addon.api.AddonEffect
import app.curetto.addon.api.CopyToClipboard
import app.curetto.addon.api.LaunchAddonPermissionActivity
import app.curetto.addon.api.OpenAppDetails
import app.curetto.addon.api.OpenBatterySettings
import app.curetto.addon.api.OpenNotificationSettings
import app.curetto.addon.api.ShowMessage
import app.curetto.addon.api.StartAddonForegroundService
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val LOG_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

private const val MIN_LOG_TIMESTAMP_MS = 0L
private const val MAX_LOG_TIMESTAMP_MS = 253_402_300_799_999L
private const val UNKNOWN_LOG_TIME = "--:--:--"

/** Snackbar visuals carrying the add-on's error flag so the host can style failures. */
internal data class AddonSnackbarVisuals(
    override val message: String,
    val isError: Boolean = false,
    override val actionLabel: String? = null,
    override val withDismissAction: Boolean = false,
    override val duration: SnackbarDuration = if (isError) {
        SnackbarDuration.Long
    } else {
        SnackbarDuration.Short
    }
) : SnackbarVisuals

internal suspend fun executeAddonEffect(
    effect: AddonEffect,
    context: Context,
    resources: Resources,
    packageName: String,
    allowedPermissionActivityClassName: String?,
    allowedServiceClassName: String?,
    snackbarHostState: SnackbarHostState,
    onStartService: (String) -> Unit,
    onPermissionActivityLaunched: (Boolean) -> Unit = {}
) {
    when (effect) {
        is CopyToClipboard -> {
            if (copyToClipboard(context, effect.label, effect.text, effect.sensitive)) {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(resources.getString(R.string.addon_copied, effect.label))
                )
            }
        }
        is StartAddonForegroundService -> onStartService(effect.serviceClassName)
        is OpenAppDetails -> {
            val started = tryStartActivity(context, appDetailsIntent(packageName))
            if (!started) {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(
                        message = resources.getString(R.string.addon_open_settings_failed),
                        isError = true
                    )
                )
            }
        }
        is OpenBatterySettings -> {
            val started = tryStartActivity(context, appDetailsIntent(packageName)) ||
                tryStartActivity(
                    context,
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                )
            if (!started) {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(
                        message = resources.getString(R.string.addon_open_settings_failed),
                        isError = true
                    )
                )
            }
        }
        is OpenNotificationSettings -> {
            val notificationIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            val started = tryStartActivity(context, notificationIntent) ||
                tryStartActivity(context, appDetailsIntent(packageName))
            if (!started) {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(
                        message = resources.getString(R.string.addon_open_settings_failed),
                        isError = true
                    )
                )
            }
        }
        is LaunchAddonPermissionActivity -> {
            val expectedClass = allowedPermissionActivityClassName?.takeIf { it.isNotBlank() }
            val expectedService = allowedServiceClassName?.takeIf { it.isNotBlank() }
            val requestedService = effect.startServiceClassName
            val serviceAllowed = requestedService == null ||
                (expectedService != null && requestedService == expectedService)
            if (expectedClass == null || expectedClass != effect.activityClassName ||
                !serviceAllowed
            ) {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(
                        message = resources.getString(R.string.addon_permission_activity_failed),
                        isError = true
                    )
                )
                return
            }
            val started = tryStartActivity(
                context,
                permissionActivityIntent(resources, packageName, effect)
            )
            if (started) {
                onPermissionActivityLaunched(requestedService != null)
            } else {
                snackbarHostState.showSnackbar(
                    AddonSnackbarVisuals(
                        message = resources.getString(R.string.addon_permission_activity_failed),
                        isError = true
                    )
                )
            }
        }
        is ShowMessage -> snackbarHostState.showSnackbar(
            AddonSnackbarVisuals(message = effect.message, isError = effect.isError)
        )
    }
}

private fun appDetailsIntent(packageName: String): Intent = Intent(
    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
    "package:$packageName".toUri()
)

private fun permissionActivityIntent(
    resources: Resources,
    packageName: String,
    effect: LaunchAddonPermissionActivity
): Intent = Intent().apply {
    component = ComponentName(packageName, effect.activityClassName)
    putExtra(AddonContract.EXTRA_REQUEST_NOTIFICATIONS, effect.requestNotifications)
    putExtra(
        AddonContract.EXTRA_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        effect.requestIgnoreBatteryOptimizations
    )
    putExtra(AddonContract.EXTRA_REQUEST_LOCAL_NETWORK, effect.requestLocalNetwork)
    val startServiceClassName = effect.startServiceClassName
    if (startServiceClassName != null) {
        putExtra(AddonContract.EXTRA_START_SERVICE_CLASS, startServiceClassName)
    }
    val locales = resources.configuration.locales
    if (!locales.isEmpty) {
        val localeTag = locales[0].toLanguageTag()
        if (localeTag.isNotBlank()) {
            putExtra(AddonContract.EXTRA_LOCALE_TAG, localeTag)
        }
    }
}

private fun tryStartActivity(context: Context, intent: Intent): Boolean {
    if (context !is Activity) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

internal fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean
): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText(label, text)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
    return true
}

internal fun formatLogTime(timestampMs: Long): String {
    val clamped = timestampMs.coerceIn(MIN_LOG_TIMESTAMP_MS, MAX_LOG_TIMESTAMP_MS)
    return runCatching {
        LOG_TIME_FORMATTER.format(Instant.ofEpochMilli(clamped).atZone(ZoneId.systemDefault()))
    }.getOrDefault(UNKNOWN_LOG_TIME)
}
