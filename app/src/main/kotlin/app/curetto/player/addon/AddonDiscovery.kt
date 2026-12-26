package app.curetto.player.addon

import android.app.ForegroundServiceStartNotAllowedException
import android.os.Build
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonContract
import app.curetto.addon.api.AddonDescriptor
import app.curetto.addon.api.AddonStatus
import app.curetto.player.core.model.AddonStartFailureReason
import app.curetto.player.core.model.AddonStartResult
import app.curetto.player.core.model.InstalledAddon

/** One add-on observed from a verified provider package during discovery. */
internal data class DiscoveredAddon(
    val packageName: String,
    val descriptor: AddonDescriptor,
    val isForceStopped: Boolean = false,
    val status: AddonStatus? = null
)

/** Pure aggregation rules shared by discovery and unit tests. */
internal object AddonDiscovery {
    fun aggregate(
        discovered: List<DiscoveredAddon>,
        hostApiVersion: Int = AddonContract.ADDON_API_VERSION
    ): List<InstalledAddon> = discovered
        .filter { AddonCodec.isCompatible(hostApiVersion, it.descriptor) }
        .distinctBy { it.packageName to it.descriptor.addonId }
        .map { item ->
            InstalledAddon(
                packageName = item.packageName,
                addonId = item.descriptor.addonId,
                isForceStopped = item.isForceStopped,
                isAvailable = !item.isForceStopped,
                descriptor = item.descriptor,
                status = item.status
            )
        }
        .sortedWith(compareBy<InstalledAddon> { it.packageName }.thenBy { it.addonId })

    fun isDeclaredService(
        addons: List<InstalledAddon>,
        packageName: String,
        serviceClassName: String
    ): Boolean = addons.any { addon ->
        addon.packageName == packageName && addon.descriptor.serviceClassName == serviceClassName
    }
}

/** Maps a foreground-service start failure to the host-facing failure reason. */
internal fun mapStartFailure(throwable: Throwable): AddonStartResult.Failed {
    val reason = when {
        throwable is SecurityException -> AddonStartFailureReason.PERMISSION_DENIED
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            throwable is ForegroundServiceStartNotAllowedException ->
            AddonStartFailureReason.NOT_ALLOWED_IN_BACKGROUND
        throwable is IllegalStateException -> AddonStartFailureReason.INVALID_STATE
        else -> AddonStartFailureReason.UNKNOWN
    }
    return AddonStartResult.Failed(reason = reason, detail = throwable.message)
}
