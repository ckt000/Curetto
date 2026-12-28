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

/**
 * Resolves whether `ACCESS_LOCAL_NETWORK` should be requested. Older hosts predate
 * `EXTRA_REQUEST_LOCAL_NETWORK` and omit the extra, so omission defaults to `true`.
 * Modern hosts that explicitly pass `false` are respected unless a service start was requested.
 */
internal fun shouldRequestLocalNetworkPermission(
    hasExtra: Boolean,
    extraValue: Boolean,
    requestedServiceClassName: String?
): Boolean = !requestedServiceClassName.isNullOrBlank() || if (hasExtra) extraValue else true

/**
 * Detects a silent permanent denial of `ACCESS_LOCAL_NETWORK`, where the system denies the
 * request without showing a prompt (`shouldShowRequestPermissionRationale` is `false` both
 * before and after the request).
 */
internal fun shouldOpenAppDetailsOnLocalNetworkDenial(
    rationaleBeforeRequest: Boolean,
    rationaleAfterDenial: Boolean,
    granted: Boolean
): Boolean = !granted && !rationaleBeforeRequest && !rationaleAfterDenial
