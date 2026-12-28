package app.curetto.addons.runtime

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import app.curetto.addon.api.AddonContract
import app.curetto.addons.R
import app.curetto.addons.mcpbridge.service.BridgeMcpService
import app.curetto.addons.mcpbridge.service.BridgeRuntime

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
    private var requestLocalNetwork = true
    private var requestIgnoreBatteryOptimizations = false
    private var stage = STAGE_NOTIFICATIONS
    private var awaitingPermissionResult = false
    private var localNetworkRationaleBefore = false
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
        val granted = !needsLocalNetworkPermission()
        val rationaleAfter = shouldShowRequestPermissionRationale(
            Manifest.permission.ACCESS_LOCAL_NETWORK
        )
        val permanentlyDenied = shouldOpenAppDetailsOnLocalNetworkDenial(
            rationaleBeforeRequest = localNetworkRationaleBefore,
            rationaleAfterDenial = rationaleAfter,
            granted = granted
        )
        proceedAfterLocalNetwork(localNetworkPermanentlyDenied = permanentlyDenied)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotifications = intent.getBooleanExtra(
            AddonContract.EXTRA_REQUEST_NOTIFICATIONS,
            false
        )
        requestLocalNetwork = shouldRequestLocalNetworkPermission(
            hasExtra = intent.hasExtra(AddonContract.EXTRA_REQUEST_LOCAL_NETWORK),
            extraValue = intent.getBooleanExtra(
                AddonContract.EXTRA_REQUEST_LOCAL_NETWORK,
                false
            ),
            requestedServiceClassName = intent.getStringExtra(
                AddonContract.EXTRA_START_SERVICE_CLASS
            )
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
            localNetworkRationaleBefore = savedInstanceState.getBoolean(
                STATE_LOCAL_NETWORK_RATIONALE_BEFORE,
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
        outState.putBoolean(STATE_LOCAL_NETWORK_RATIONALE_BEFORE, localNetworkRationaleBefore)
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
                !shouldPromptLocalNetwork() -> proceedAfterLocalNetwork()
                !awaitingPermissionResult -> launchLocalNetworkPermissionRequest()
            }
            // STAGE_AFTER_PERMISSIONS already ran to completion and called finish().
            else -> finish()
        }
    }

    private fun launchNotificationPermissionRequest() {
        awaitingPermissionResult = true
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun launchLocalNetworkPermissionRequest() {
        localNetworkRationaleBefore = shouldShowRequestPermissionRationale(
            Manifest.permission.ACCESS_LOCAL_NETWORK
        )
        awaitingPermissionResult = true
        localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }

    private fun needsNotificationPermission(): Boolean = requestNotifications &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED

    private fun proceedAfterNotifications() {
        if (stage != STAGE_NOTIFICATIONS) return
        stage = STAGE_LOCAL_NETWORK
        awaitingPermissionResult = false
        if (shouldPromptLocalNetwork()) {
            launchLocalNetworkPermissionRequest()
        } else {
            proceedAfterLocalNetwork()
        }
    }

    private fun shouldPromptLocalNetwork(): Boolean =
        requestLocalNetwork && needsLocalNetworkPermission()

    private fun needsLocalNetworkPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) !=
            PackageManager.PERMISSION_GRANTED

    // Intentional: this add-on is sideload-only and is not distributed on Google Play.
    @SuppressLint("BatteryLife")
    private fun proceedAfterLocalNetwork(localNetworkPermanentlyDenied: Boolean = false) {
        if (stage == STAGE_AFTER_PERMISSIONS) return
        stage = STAGE_AFTER_PERMISSIONS
        awaitingPermissionResult = false
        startRequestedBridgeServiceIfAllowed()
        if (localNetworkPermanentlyDenied) {
            openAppDetailsFallback()
            finish()
            return
        }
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
        } catch (error: RuntimeException) {
            // ForegroundServiceStartNotAllowedException (IllegalStateException) or
            // SecurityException must never crash this transparent activity when the system
            // refuses a foreground service start.
            val fallback = AddonLocaleHelper.localizedContext(
                this,
                AddonHostPreferences.cachedHostLocaleTag()
            ).getString(R.string.service_error_start_failed)
            BridgeRuntime.onError(BridgeRuntime.acquireGeneration(), error.message ?: fallback)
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
        private const val STATE_LOCAL_NETWORK_RATIONALE_BEFORE =
            "addon_permission_local_network_rationale_before"
        private const val STATE_SERVICE_START_HANDLED = "addon_permission_service_started"
    }
}
