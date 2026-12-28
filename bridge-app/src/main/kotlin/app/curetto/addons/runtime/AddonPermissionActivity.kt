package app.curetto.addons.runtime

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.net.toUri
import app.curetto.addon.api.AddonContract

/**
 * Transparent helper activity requested by the host to prompt for the notification permission,
 * request the local-network permission, and/or request battery-optimization exemption.
 */
class AddonPermissionActivity : Activity() {
    private var requestIgnoreBatteryOptimizations = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val requestNotifications = intent.getBooleanExtra(
            AddonContract.EXTRA_REQUEST_NOTIFICATIONS,
            false
        )
        requestIgnoreBatteryOptimizations = intent.getBooleanExtra(
            AddonContract.EXTRA_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            false
        )
        val requestedLocale = intent.getStringExtra(AddonContract.EXTRA_LOCALE_TAG)
            ?.takeIf { it.isNotBlank() }
        if (requestedLocale != null) {
            AddonHostPreferences.updateHostLocaleTagAsync(applicationContext, requestedLocale)
        }
        val needsNotificationPermission = requestNotifications &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        if (needsNotificationPermission) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_CODE_POST_NOTIFICATIONS
            )
        } else {
            proceedAfterNotifications()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQUEST_CODE_POST_NOTIFICATIONS -> proceedAfterNotifications()
            REQUEST_CODE_LOCAL_NETWORK -> proceedAfterLocalNetwork()
        }
    }

    private fun proceedAfterNotifications() {
        // The add-on's only function is a loopback endpoint, and Android 17 requires
        // ACCESS_LOCAL_NETWORK for accepting an incoming TCP connection. The request is made
        // whenever the permission is still missing, not only when the host forwarded the extra,
        // because a host that predates EXTRA_REQUEST_LOCAL_NETWORK never sends it.
        if (needsLocalNetworkPermission()) {
            requestPermissions(
                arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK),
                REQUEST_CODE_LOCAL_NETWORK
            )
        } else {
            proceedAfterLocalNetwork()
        }
    }

    private fun needsLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

    private fun proceedAfterLocalNetwork() {
        if (!requestIgnoreBatteryOptimizations) {
            finish()
            return
        }
        val requestStarted = try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    "package:$packageName".toUri()
                )
            )
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!requestStarted) {
            openAppDetailsFallback()
        }
        finish()
    }

    private fun openAppDetailsFallback() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    "package:$packageName".toUri()
                )
            )
        } catch (_: ActivityNotFoundException) {
            // No app-details screen is available to fall back to.
        } catch (_: SecurityException) {
            // The current package cannot open the app-details screen.
        }
    }

    companion object {
        private const val REQUEST_CODE_POST_NOTIFICATIONS = 1
        private const val REQUEST_CODE_LOCAL_NETWORK = 2
    }
}
