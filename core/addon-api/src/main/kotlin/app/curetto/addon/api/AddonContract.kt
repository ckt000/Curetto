package app.curetto.addon.api

/**
 * Wire-level constants for the single-APK multi-addon provider protocol.
 *
 * One add-on APK may host several add-ons behind a single provider endpoint. `list_addons`
 * returns the descriptors for every add-on in the package, while `describe`, `status`,
 * `action`, and `stop` route to one add-on by its `addonId`.
 */
object AddonContract {
    const val ADDON_API_VERSION = 1
    const val ACTION_ADDON = "app.curetto.player.action.ADDON"
    const val PERMISSION_ADDON_ACCESS = "app.curetto.player.permission.ADDON_ACCESS"
    const val EXTRA_OPEN_ADDON_PACKAGE = "app.curetto.player.extra.OPEN_ADDON_PACKAGE"
    const val EXTRA_OPEN_ADDON_ID = "app.curetto.player.extra.OPEN_ADDON_ID"
    const val METHOD_LIST_ADDONS = "list_addons"
    const val METHOD_DESCRIBE = "describe"
    const val METHOD_STATUS = "status"
    const val METHOD_ACTION = "action"
    const val METHOD_STOP = "stop"
    const val EXTRA_ADDON_ID = "addonId"
    const val EXTRA_LOCALE_TAG = "localeTag"
    const val EXTRA_ACTION_ID = "actionId"
    const val EXTRA_INPUT = "input"
    const val RESULT_JSON = "result"
    const val EXTRA_REQUEST_NOTIFICATIONS = "requestNotifications"
    const val EXTRA_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS =
        "requestIgnoreBatteryOptimizations"

    /**
     * Asks the add-on's permission activity to request `ACCESS_LOCAL_NETWORK`. Hosts that predate
     * this constant simply omit the extra; the add-on must therefore still prompt for it.
     */
    const val EXTRA_REQUEST_LOCAL_NETWORK = "requestLocalNetwork"

    /**
     * Optional service class name forwarded to the add-on's permission activity so that it can
     * start that service after the required runtime permissions have been granted. The permission
     * activity must still verify the live permission state and enforce its own class allowlist.
     */
    const val EXTRA_START_SERVICE_CLASS = "startServiceClassName"

    const val META_ADDON_ID = "app.curetto.addon.ID"
    const val META_ADDON_NAME = "app.curetto.addon.NAME"
    const val META_ADDON_SUMMARY = "app.curetto.addon.SUMMARY"
    const val META_PERMISSION_ACTIVITY = "app.curetto.addon.PERMISSION_ACTIVITY"
}
