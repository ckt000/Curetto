package app.curetto.addons.runtime

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.curetto.addon.api.AddonContract
import app.curetto.addons.mcpbridge.service.BridgeMcpService

/**
 * Transparent helper activity requested by the host to prompt for the notification permission,
 * request the local-network permission, and/or request battery-optimization exemption.
 *
 * Runtime permissions use the Activity Result API. The flow moves through three stages:
 * [STAGE_NOTIFICATIONS] -> [STAGE_LOCAL_NETWORK] -> [STAGE_AFTER_PERMISSIONS]. Stage transitions
 * are idempotent, so a result redelivered by ActivityResultRegistry after a configuration change
 * cannot re-run a stage that has already advanced.
 */
class AddonPermissionActivity : ComponentActivity() {
    private var requestNotifications = false
    private var requestIgnoreBatteryOptimizations = false
    private var stage = STAGE_NOTIFICATIONS
    private var awaitingPermissionResult = false
    private var serviceStartHandled = false

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Continue the chain whether notifications were granted or denied.
        proceedAfterNotifications()
    }

    private val localNetworkPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // proceedAfterLocalNetwork checks the live permission grant before starting the service.
        proceedAfterLocalNetwork()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotifications = intent.getBooleanExtra(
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
        if (savedInstanceState == null) {
            if (needsNotificationPermission()) {
                launchNotificationPermissionRequest()
            } else {
                proceedAfterNotifications()
            }
        } else {
            stage = savedInstanceState.getInt(STATE_STAGE, STAGE_NOTIFICATIONS)
            awaitingPermissionResult = savedInstanceState.getBoolean(
                STATE_AWAITING_PERMISSION_RESULT,
                false
            )
            serviceStartHandled = savedInstanceState.getBoolean(
                STATE_SERVICE_START_HANDLED,
                false
            )
            resumeAfterRecreation()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_STAGE, stage)
        outState.putBoolean(STATE_AWAITING_PERMISSION_RESULT, awaitingPermissionResult)
        outState.putBoolean(STATE_SERVICE_START_HANDLED, serviceStartHandled)
    }

    /**
     * Continues the saved stage after a configuration change without blindly launching again:
     * - If the permission is already granted, advance immediately. Any result that
     *   ActivityResultRegistry redelivers afterwards is a no-op thanks to the stage guards.
     * - If the permission is still missing and a request launched before the change has not called
     *   back yet ([awaitingPermissionResult]), wait for ActivityResultRegistry to redeliver the
     *   in-flight result to our registered launcher instead of stacking a second dialog.
     * - Otherwise no request is in flight (rotation between stages); launch it now.
     */
    private fun resumeAfterRecreation() {
        when (stage) {
            STAGE_NOTIFICATIONS -> when {
                !needsNotificationPermission() -> proceedAfterNotifications()
                !awaitingPermissionResult -> launchNotificationPermissionRequest()
            }
            STAGE_LOCAL_NETWORK -> when {
                !needsLocalNetworkPermission() -> proceedAfterLocalNetwork()
                !awaitingPermissionResult -> launchLocalNetworkPermissionRequest()
            }
            // STAGE_AFTER_PERMISSIONS already ran to completion and called finish().
            else -> finish()
        }
    }

    // Constant is inlined into the bytecode; the request is gated by a live SDK check.
    @SuppressLint("InlinedApi")
    private fun launchNotificationPermissionRequest() {
        awaitingPermissionResult = true
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    // Constant is inlined into the bytecode; the request is gated by a live SDK check.
    @SuppressLint("InlinedApi")
    private fun launchLocalNetworkPermissionRequest() {
        awaitingPermissionResult = true
        localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    private fun needsNotificationPermission(): Boolean = requestNotifications &&
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED

    private fun proceedAfterNotifications() {
        if (stage != STAGE_NOTIFICATIONS) return
        stage = STAGE_LOCAL_NETWORK
        awaitingPermissionResult = false
        // The add-on's only function is a loopback endpoint, and Android 17 requires
        // ACCESS_LOCAL_NETWORK for accepting an incoming TCP connection. The request is made
        // whenever the permission is still missing, not only when the host forwarded the extra,
        // because a host that predates EXTRA_REQUEST_LOCAL_NETWORK never sends it.
        if (needsLocalNetworkPermission()) {
            launchLocalNetworkPermissionRequest()
        } else {
            proceedAfterLocalNetwork()
        }
    }

    private fun needsLocalNetworkPermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

    // Intentional: this add-on is sideload-only and is not distributed on Google Play.
    @SuppressLint("BatteryLife")
    private fun proceedAfterLocalNetwork() {
        if (stage == STAGE_AFTER_PERMISSIONS) return
        stage = STAGE_AFTER_PERMISSIONS
        awaitingPermissionResult = false
        startRequestedBridgeServiceIfAllowed()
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

    private fun startRequestedBridgeServiceIfAllowed() {
        val shouldStart = shouldStartServiceAfterPermission(
            requestedServiceClassName = intent.getStringExtra(
                AddonContract.EXTRA_START_SERVICE_CLASS
            ),
            bridgeServiceClassName = BridgeMcpService::class.java.name,
            localNetworkGranted = !needsLocalNetworkPermission(),
            alreadyStarted = serviceStartHandled
        )
        if (!shouldStart) return
        serviceStartHandled = true
        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, BridgeMcpService::class.java)
            )
        } catch (_: RuntimeException) {
            // ForegroundServiceStartNotAllowedException (IllegalStateException) or
            // SecurityException must never crash this transparent activity when the system
            // refuses a foreground service start.
        }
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
        private const val STAGE_NOTIFICATIONS = 0
        private const val STAGE_LOCAL_NETWORK = 1
        private const val STAGE_AFTER_PERMISSIONS = 2
        private const val STATE_STAGE = "addon_permission_stage"
        private const val STATE_AWAITING_PERMISSION_RESULT = "addon_permission_awaiting_result"
        private const val STATE_SERVICE_START_HANDLED = "addon_permission_service_started"
    }
}
