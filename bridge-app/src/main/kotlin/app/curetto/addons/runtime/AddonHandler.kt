package app.curetto.addons.runtime

import android.content.Context
import app.curetto.addon.api.AddonActionResponse
import app.curetto.addon.api.AddonDescriptor
import app.curetto.addon.api.AddonStatus

/**
 * One headless add-on hosted by this package.
 *
 * Every entry point suspends so an implementation can do nested IPC and disk reads without
 * blocking a thread; [AddonsControlProvider] runs them on its own worker dispatcher and bounds
 * how long the Binder caller waits.
 */
interface AddonHandler {
    val addonId: String

    suspend fun describe(context: Context, localeTag: String?): AddonDescriptor

    suspend fun status(context: Context, localeTag: String?): AddonStatus

    suspend fun performAction(
        context: Context,
        actionId: String,
        input: String?,
        localeTag: String?
    ): AddonActionResponse

    suspend fun stop(context: Context)
}
