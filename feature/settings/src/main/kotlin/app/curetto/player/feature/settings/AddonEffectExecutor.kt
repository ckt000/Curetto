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
import android.os.Build
import android.os.PersistableBundle
import android.provider.Settings
import androidx.compose.material3.SnackbarHostState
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

internal suspend fun executeAddonEffect(
    effect: AddonEffect,
    context: Context,
    resources: Resources,
    packageName: String,
    allowedPermissionActivityClassName: String?,
    snackbarHostState: SnackbarHostState,
    onStartService: (String) -> Unit
) {
    when (effect) {
        is CopyToClipboard -> {
            copyToClipboard(context, effect.label, effect.text, effect.sensitive)
            snackbarHostState.showSnackbar(
                resources.getString(R.string.addon_copied, effect.label)
            )
        }
        is StartAddonForegroundService -> onStartService(effect.serviceClassName)
        is OpenAppDetails -> {
            val started = tryStartActivity(context, appDetailsIntent(packageName))
            if (!started) {
                snackbarHostState.showSnackbar(
                    resources.getString(R.string.addon_open_settings_failed)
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
                    resources.getString(R.string.addon_open_settings_failed)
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
                    resources.getString(R.string.addon_open_settings_failed)
                )
            }
        }
        is LaunchAddonPermissionActivity -> {
            val expectedClass = allowedPermissionActivityClassName?.takeIf { it.isNotBlank() }
            if (expectedClass == null || expectedClass != effect.activityClassName) {
                snackbarHostState.showSnackbar(
                    resources.getString(R.string.addon_permission_activity_failed)
                )
                return
            }
            val started = tryStartActivity(
                context,
                permissionActivityIntent(resources, packageName, effect)
            )
            if (!started) {
                snackbarHostState.showSnackbar(
                    resources.getString(R.string.addon_permission_activity_failed)
                )
            }
        }
        is ShowMessage -> snackbarHostState.showSnackbar(effect.message)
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
    putExtra(AddonContract.EXTRA_RESET_QUOTA, effect.resetQuota)
    putExtra(
        AddonContract.EXTRA_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        effect.requestIgnoreBatteryOptimizations
    )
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

internal fun copyToClipboard(context: Context, label: String, text: String, sensitive: Boolean) {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    if (sensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}

internal fun formatLogTime(timestampMs: Long): String =
    LOG_TIME_FORMATTER.format(Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()))
