package app.curetto.addons.runtime

/**
 * Pure decision for whether the transparent permission activity should start the bridge service
 * once the permission flow reaches completion. Kept free of Android dependencies so it can be
 * verified directly by plain JVM unit tests.
 *
 * The service may start only when:
 * - the requested class name is non-blank and exactly matches [bridgeServiceClassName] (allowlist);
 * - [localNetworkGranted] reflects a live system check of `ACCESS_LOCAL_NETWORK`; and
 * - this request has not already been started ([alreadyStarted] is false).
 */
internal fun shouldStartServiceAfterPermission(
    requestedServiceClassName: String?,
    bridgeServiceClassName: String,
    localNetworkGranted: Boolean,
    alreadyStarted: Boolean
): Boolean = localNetworkGranted &&
    !alreadyStarted &&
    !requestedServiceClassName.isNullOrBlank() &&
    requestedServiceClassName == bridgeServiceClassName
