package app.curetto.player.addon

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.os.Bundle
import androidx.core.net.toUri
import app.curetto.addon.api.AddonActionResponse
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonContract
import app.curetto.addon.api.AddonDescriptor
import app.curetto.addon.api.AddonStatus
import app.curetto.player.core.model.AddonGateway
import app.curetto.player.core.model.AddonStartFailureReason
import app.curetto.player.core.model.AddonStartResult
import app.curetto.player.core.model.AppLanguageGateway
import app.curetto.player.core.model.InstalledAddon
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Discovers signature-verified companion add-on providers and drives them over the
 * ContentProvider `call` protocol defined by [AddonContract].
 */
@Singleton
class AddonGatewayImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val signatureVerifier: AddonSignatureVerifier,
    private val packageMonitor: AddonPackageMonitor,
    private val appLanguageGateway: AppLanguageGateway,
    private val descriptorStore: AddonDescriptorStore,
    @AddonScope private val scope: CoroutineScope,
    @AddonIoDispatcher private val ioDispatcher: CoroutineDispatcher
) : AddonGateway {
    private val refreshMutex = Mutex()

    @Volatile
    private var cacheLoaded = false
    private val lastKnownDescriptors = HashMap<String, List<AddonDescriptor>>()

    @Volatile
    private var cachedDescriptorsSnapshot: Map<String, List<AddonDescriptor>> = emptyMap()
    private val _addons = MutableStateFlow<List<InstalledAddon>>(emptyList())

    override val addons: StateFlow<List<InstalledAddon>> = _addons.asStateFlow()

    init {
        packageMonitor.start { packageName ->
            if (!shouldRefreshForPackage(packageName)) return@start
            scope.launch {
                refreshAddons()
            }
        }
    }

    override suspend fun refreshAddons() {
        withContext(ioDispatcher) {
            refreshMutex.withLock {
                ensureCacheLoadedLocked()
                refreshAddonsLocked()
            }
        }
    }

    override suspend fun getStatus(packageName: String, addonId: String): Result<AddonStatus> =
        withContext(ioDispatcher) {
            runProviderCall(packageName) { authority ->
                val extras = Bundle().apply {
                    putString(AddonContract.EXTRA_ADDON_ID, addonId)
                    putString(AddonContract.EXTRA_LOCALE_TAG, resolveLocaleTag(null))
                }
                val json = callForJson(authority, AddonContract.METHOD_STATUS, extras)
                AddonCodec.decode<AddonStatus>(json)
            }
        }

    override suspend fun performAction(
        packageName: String,
        addonId: String,
        actionId: String,
        input: String?
    ): Result<AddonActionResponse> = withContext(ioDispatcher) {
        runProviderCall(packageName) { authority ->
            val extras = Bundle().apply {
                putString(AddonContract.EXTRA_ADDON_ID, addonId)
                putString(AddonContract.EXTRA_LOCALE_TAG, resolveLocaleTag(null))
                putString(AddonContract.EXTRA_ACTION_ID, actionId)
                if (input != null) {
                    putString(AddonContract.EXTRA_INPUT, input)
                }
            }
            val json = callForJson(authority, AddonContract.METHOD_ACTION, extras)
            AddonCodec.decode<AddonActionResponse>(json)
        }
    }

    override suspend fun stopAddon(packageName: String, addonId: String): Result<Unit> =
        withContext(ioDispatcher) {
            runProviderCall(packageName) { authority ->
                val extras = Bundle().apply {
                    putString(AddonContract.EXTRA_ADDON_ID, addonId)
                    putString(AddonContract.EXTRA_LOCALE_TAG, resolveLocaleTag(null))
                }
                callProvider(authority, AddonContract.METHOD_STOP, extras)
                    ?: throw IllegalStateException(
                        nullResultMessage(AddonContract.METHOD_STOP, authority)
                    )
                Unit
            }
        }

    override suspend fun startAddonService(
        packageName: String,
        serviceClassName: String,
        localeTag: String?
    ): AddonStartResult {
        if (!signatureVerifier.isTrustedPackage(packageName)) {
            return AddonStartResult.Failed(
                reason = AddonStartFailureReason.PERMISSION_DENIED,
                detail = "Add-on package is not signed with the host certificate: $packageName"
            )
        }
        val declaredInLiveList =
            AddonDiscovery.isDeclaredService(_addons.value, packageName, serviceClassName)
        var declaredInCache = serviceClassName.isNotBlank() &&
            cachedDescriptorsSnapshot[packageName].orEmpty().any { descriptor ->
                descriptor.serviceClassName == serviceClassName
            }
        if (!declaredInLiveList &&
            !declaredInCache &&
            !cacheLoaded &&
            serviceClassName.isNotBlank()
        ) {
            withContext(ioDispatcher) {
                refreshMutex.withLock {
                    ensureCacheLoadedLocked()
                }
            }
            declaredInCache = cachedDescriptorsSnapshot[packageName].orEmpty().any { descriptor ->
                descriptor.serviceClassName == serviceClassName
            }
        }
        if (!declaredInLiveList && !declaredInCache) {
            return AddonStartResult.Failed(
                reason = AddonStartFailureReason.INVALID_STATE,
                detail = "Service is not declared by discovered add-on: $serviceClassName"
            )
        }
        val intent = Intent()
            .setComponent(ComponentName(packageName, serviceClassName))
            .putExtra(AddonContract.EXTRA_LOCALE_TAG, resolveLocaleTag(localeTag))
        return try {
            context.startForegroundService(intent)
            AddonStartResult.Started
        } catch (error: RuntimeException) {
            mapStartFailure(error)
        }
    }

    private suspend fun ensureCacheLoadedLocked() {
        if (cacheLoaded) return
        val loaded = try {
            descriptorStore.loadAll()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        lastKnownDescriptors.clear()
        for ((packageName, descriptors) in loaded) {
            val compatible = compatibleDescriptors(descriptors)
            if (compatible.isNotEmpty()) {
                lastKnownDescriptors[packageName] = compatible
            }
        }
        cachedDescriptorsSnapshot = lastKnownDescriptors.toMap()
        cacheLoaded = true
    }

    private suspend fun refreshAddonsLocked() {
        val endpoints = try {
            queryProviderEndpoints()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            return
        }
        val localeTag = resolveLocaleTag(null)
        val discovered = mutableListOf<DiscoveredAddon>()
        val activePackages = HashSet<String>()
        for (endpoint in endpoints) {
            val packageName = endpoint.packageName
            activePackages += packageName
            try {
                if (!signatureVerifier.isTrustedPackage(packageName)) {
                    removeDescriptors(packageName)
                    continue
                }
                val forceStoppedBeforeFetch = readForceStopped(packageName)
                if (forceStoppedBeforeFetch == null) {
                    removeDescriptors(packageName)
                    continue
                }
                if (forceStoppedBeforeFetch) {
                    // Do not wake force-stopped companion packages during background refreshes.
                    appendCachedEntries(
                        discovered = discovered,
                        packageName = packageName,
                        isForceStopped = true
                    )
                    if (lastKnownDescriptors[packageName].isNullOrEmpty()) {
                        val fallback = endpoint.fallbackDescriptor
                        if (fallback != null) {
                            discovered += DiscoveredAddon(
                                packageName = packageName,
                                descriptor = fallback,
                                isForceStopped = true,
                                status = null
                            )
                        }
                    }
                    continue
                }
                val descriptors = fetchDescriptors(endpoint.authority, localeTag)
                if (descriptors == null) {
                    // Retain cached descriptors on transient IPC failures so force-stopped or
                    // briefly unavailable companions do not vanish from the list.
                    appendCachedEntries(
                        discovered = discovered,
                        packageName = packageName,
                        isForceStopped = false
                    )
                    continue
                }
                val compatibleDescriptors = compatibleDescriptors(descriptors)
                val forceStopped = readForceStopped(packageName)
                if (forceStopped == null) {
                    removeDescriptors(packageName)
                    continue
                }
                storeDescriptors(packageName, compatibleDescriptors)
                for (descriptor in compatibleDescriptors) {
                    val status = if (forceStopped) {
                        null
                    } else {
                        fetchStatus(endpoint.authority, descriptor.addonId, localeTag)
                    }
                    discovered += DiscoveredAddon(
                        packageName = packageName,
                        descriptor = descriptor,
                        isForceStopped = forceStopped,
                        status = status
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val forceStopped = readForceStopped(packageName)
                if (forceStopped == null) {
                    removeDescriptors(packageName)
                } else {
                    appendCachedEntries(discovered, packageName, isForceStopped = forceStopped)
                }
            }
        }
        for (packageName in lastKnownDescriptors.keys.toList()) {
            if (packageName in activePackages) continue
            if (!signatureVerifier.isTrustedPackage(packageName)) {
                removeDescriptors(packageName)
                continue
            }
            when (readForceStopped(packageName)) {
                true -> {
                    appendCachedEntries(discovered, packageName, isForceStopped = true)
                    activePackages += packageName
                }
                null, false -> removeDescriptors(packageName)
            }
        }
        lastKnownDescriptors.keys.retainAll(activePackages)
        cachedDescriptorsSnapshot = lastKnownDescriptors.toMap()
        _addons.value = AddonDiscovery.aggregate(discovered)
    }

    private fun appendCachedEntries(
        discovered: MutableList<DiscoveredAddon>,
        packageName: String,
        isForceStopped: Boolean
    ) {
        val cached = lastKnownDescriptors[packageName] ?: return
        for (descriptor in cached) {
            discovered += DiscoveredAddon(
                packageName = packageName,
                descriptor = descriptor,
                isForceStopped = isForceStopped,
                status = null
            )
        }
    }

    private fun queryProviderEndpoints(): List<ProviderEndpoint> {
        val intent = Intent(AddonContract.ACTION_ADDON)
        val resolveInfos = context.packageManager.queryIntentContentProviders(
            intent,
            PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong())
        )
        val endpointByPackage = LinkedHashMap<String, ProviderEndpoint>()
        for (resolveInfo in resolveInfos) {
            val providerInfo = resolveInfo.providerInfo ?: continue
            val packageName = providerInfo.packageName ?: continue
            val rawAuthority = providerInfo.authority ?: continue
            if (packageName.isBlank() || rawAuthority.isBlank()) continue
            val authority = rawAuthority.substringBefore(';').trim()
            if (authority.isEmpty()) continue
            if (packageName !in endpointByPackage) {
                endpointByPackage[packageName] = ProviderEndpoint(
                    packageName = packageName,
                    authority = authority,
                    fallbackDescriptor = buildFallbackDescriptor(providerInfo, packageName)
                )
            }
        }
        return endpointByPackage.values.toList()
    }

    private fun buildFallbackDescriptor(
        providerInfo: ProviderInfo,
        packageName: String
    ): AddonDescriptor {
        val pm = context.packageManager
        val metaData = providerInfo.metaData
        val addonId = metaData?.getString(AddonContract.META_ADDON_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: packageName
        val name = metaData?.getString(AddonContract.META_ADDON_NAME)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: providerInfo.applicationInfo
                ?.loadLabel(pm)
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: addonId
        val summary = metaData?.getString(AddonContract.META_ADDON_SUMMARY)
            ?.trim()
            .orEmpty()
        val version = try {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
                .versionName
                .orEmpty()
        } catch (_: PackageManager.NameNotFoundException) {
            ""
        }
        val rawPermissionActivity = metaData?.getString(AddonContract.META_PERMISSION_ACTIVITY)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val permissionActivityClassName = rawPermissionActivity?.let { raw ->
            if (raw.startsWith(".")) "$packageName$raw" else raw
        }
        return AddonDescriptor(
            addonId = addonId,
            name = name,
            summary = summary,
            version = version,
            serviceClassName = null,
            permissionActivityClassName = permissionActivityClassName
        )
    }

    private fun readForceStopped(packageName: String): Boolean? {
        val applicationInfo = try {
            context.packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(0L)
            )
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        }
        return (applicationInfo.flags and ApplicationInfo.FLAG_STOPPED) != 0
    }

    private fun shouldRefreshForPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in cachedDescriptorsSnapshot) return true
        return try {
            queryProviderEndpoints().any { endpoint -> endpoint.packageName == packageName }
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun compatibleDescriptors(descriptors: List<AddonDescriptor>): List<AddonDescriptor> =
        descriptors.filter { AddonCodec.isCompatible(AddonContract.ADDON_API_VERSION, it) }

    private suspend fun fetchDescriptors(
        authority: String,
        localeTag: String
    ): List<AddonDescriptor>? = try {
        val extras = Bundle().apply {
            putString(AddonContract.EXTRA_LOCALE_TAG, localeTag)
        }
        val json = callForJson(authority, AddonContract.METHOD_LIST_ADDONS, extras)
        AddonCodec.decodeDescriptorList(json)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun fetchStatus(
        authority: String,
        addonId: String,
        localeTag: String
    ): AddonStatus? = try {
        val extras = Bundle().apply {
            putString(AddonContract.EXTRA_ADDON_ID, addonId)
            putString(AddonContract.EXTRA_LOCALE_TAG, localeTag)
        }
        val json = callForJson(authority, AddonContract.METHOD_STATUS, extras)
        AddonCodec.decode<AddonStatus>(json)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun resolveAuthority(packageName: String): String? =
        queryProviderEndpoints().firstOrNull { it.packageName == packageName }?.authority

    private suspend fun <T> runProviderCall(
        packageName: String,
        block: suspend (String) -> T
    ): Result<T> {
        if (!signatureVerifier.isTrustedPackage(packageName)) {
            return Result.failure(
                SecurityException(
                    "Add-on package is not signed with the host certificate: $packageName"
                )
            )
        }
        val authority = try {
            resolveAuthority(packageName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return Result.failure(error)
        }
        if (authority == null) {
            return Result.failure(
                IllegalStateException("No add-on provider found for package $packageName")
            )
        }
        return try {
            Result.success(block(authority))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private suspend fun callForJson(authority: String, method: String, extras: Bundle): String {
        val result = callProvider(authority, method, extras)
            ?: throw IllegalStateException(nullResultMessage(method, authority))
        return result.getString(AddonContract.RESULT_JSON)
            ?: throw IllegalStateException(
                "Add-on provider returned no payload for $method ($authority)"
            )
    }

    private suspend fun callProvider(authority: String, method: String, extras: Bundle): Bundle? {
        val deferred = CompletableDeferred<Bundle?>()
        val job = scope.launch(ioDispatcher) {
            try {
                val response = context.contentResolver.call(
                    "content://$authority".toUri(),
                    method,
                    null,
                    extras
                )
                deferred.complete(response)
            } catch (cancelled: CancellationException) {
                deferred.cancel(cancelled)
                throw cancelled
            } catch (error: Throwable) {
                deferred.completeExceptionally(error)
            }
        }
        val wrapped = withTimeoutOrNull(PROVIDER_IPC_TIMEOUT_MS) {
            ProviderCallResult(deferred.await())
        } ?: run {
            job.cancel()
            throw TimeoutException("Add-on provider call timed out: $method ($authority)")
        }
        return wrapped.value
    }

    private class ProviderCallResult(val value: Bundle?)

    private fun nullResultMessage(method: String, authority: String): String =
        "Add-on provider returned no result for $method ($authority)"

    private fun resolveLocaleTag(explicitLocaleTag: String?): String {
        val explicit = explicitLocaleTag?.takeIf { it.isNotBlank() }
        if (explicit != null) return explicit
        val appLocaleTag = appLanguageGateway.currentLocaleTag()
        if (!appLocaleTag.isNullOrBlank()) return appLocaleTag
        val locales = context.resources.configuration.locales
        if (!locales.isEmpty) {
            val tag = locales[0].toLanguageTag()
            if (!tag.isNullOrBlank()) return tag
        }
        return Locale.getDefault().toLanguageTag()
    }

    private suspend fun storeDescriptors(packageName: String, descriptors: List<AddonDescriptor>) {
        if (descriptors.isEmpty()) {
            removeDescriptors(packageName)
            return
        }
        lastKnownDescriptors[packageName] = descriptors
        cachedDescriptorsSnapshot = lastKnownDescriptors.toMap()
        try {
            descriptorStore.put(packageName, descriptors)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    private suspend fun removeDescriptors(packageName: String) {
        lastKnownDescriptors.remove(packageName)
        cachedDescriptorsSnapshot = lastKnownDescriptors.toMap()
        try {
            descriptorStore.remove(packageName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    private data class ProviderEndpoint(
        val packageName: String,
        val authority: String,
        val fallbackDescriptor: AddonDescriptor? = null
    )

    private companion object {
        const val PROVIDER_IPC_TIMEOUT_MS = 12_000L
    }
}
