package app.curetto.addons.runtime

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonContract
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch

/**
 * Signature-protected ContentProvider exposing every add-on hosted by this package to the
 * Curetto host through the multi-addon provider protocol.
 */
class AddonsControlProvider : ContentProvider() {
    private val workScope = CoroutineScope(SupervisorJob() + worker.asCoroutineDispatcher())

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val callerUid = Binder.getCallingUid()
        val appContext = context?.applicationContext ?: return null
        if (callerUid != Process.myUid() &&
            appContext.packageManager.checkSignatures(callerUid, Process.myUid()) !=
            PackageManager.SIGNATURE_MATCH
        ) {
            throw SecurityException(
                "Caller UID $callerUid is not signed with the Curetto certificate"
            )
        }
        val requestedLocale = extras?.getString(AddonContract.EXTRA_LOCALE_TAG)
            ?.takeIf { it.isNotBlank() }
        if (requestedLocale != null) {
            AddonHostPreferences.updateHostLocaleTagAsync(appContext, requestedLocale)
        }
        val effectiveLocaleTag = requestedLocale ?: AddonHostPreferences.cachedHostLocaleTag()
        // Handlers are suspending and perform nested IPC and bounded disk reads, so they run on a
        // coroutine scope backed by a small worker pool; the Binder thread only waits and never
        // propagates a handler failure as a Binder error.
        val outcome = AtomicReference<DispatchOutcome?>(null)
        val finished = CountDownLatch(1)
        val job = workScope.launch {
            try {
                val result = dispatch(appContext, method, extras, effectiveLocaleTag)
                outcome.set(DispatchOutcome(result))
            } catch (error: Throwable) {
                // Captured instead of rethrown so a failing call never reaches the scope's
                // uncaught-exception handler; the caller still sees no result.
                outcome.set(DispatchOutcome(error = error))
            } finally {
                finished.countDown()
            }
        }
        return try {
            if (!finished.await(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                job.cancel()
                null
            } else {
                val result = outcome.get()
                if (result == null || result.error != null) null else result.value
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            job.cancel()
            null
        }
    }

    private suspend fun dispatch(
        appContext: Context,
        method: String,
        extras: Bundle?,
        localeTag: String?
    ): Bundle? {
        return when (method) {
            AddonContract.METHOD_LIST_ADDONS -> {
                val descriptors = AddonRegistry.handlers.map { handler ->
                    handler.describe(appContext, localeTag)
                }
                jsonBundle(AddonCodec.encodeDescriptorList(descriptors))
            }
            AddonContract.METHOD_DESCRIBE -> {
                val handler = AddonRegistry.find(addonId(extras)) ?: return null
                jsonBundle(AddonCodec.encode(handler.describe(appContext, localeTag)))
            }
            AddonContract.METHOD_STATUS -> {
                val handler = AddonRegistry.find(addonId(extras)) ?: return null
                jsonBundle(AddonCodec.encode(handler.status(appContext, localeTag)))
            }
            AddonContract.METHOD_ACTION -> {
                val handler = AddonRegistry.find(addonId(extras)) ?: return null
                val actionId = extras?.getString(AddonContract.EXTRA_ACTION_ID)
                if (actionId.isNullOrBlank()) return null
                val input = extras?.getString(AddonContract.EXTRA_INPUT)
                val response = handler.performAction(
                    appContext,
                    actionId,
                    input,
                    localeTag
                )
                jsonBundle(AddonCodec.encode(response))
            }
            AddonContract.METHOD_STOP -> {
                val handler = AddonRegistry.find(addonId(extras)) ?: return null
                handler.stop(appContext)
                jsonBundle("{}")
            }
            else -> null
        }
    }

    private fun addonId(extras: Bundle?): String? = extras?.getString(AddonContract.EXTRA_ADDON_ID)

    private fun jsonBundle(json: String): Bundle = Bundle().apply {
        putString(AddonContract.RESULT_JSON, json)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    private class DispatchOutcome(val value: Bundle? = null, val error: Throwable? = null)

    private companion object {
        // The handler's own bound is 8 s; wait slightly longer before giving up.
        const val CALL_TIMEOUT_MS = 10_000L
        const val WORKER_THREADS = 2
        val worker: ExecutorService = Executors.newFixedThreadPool(WORKER_THREADS) { runnable ->
            Thread(runnable, "curetto-addons-provider").apply { isDaemon = true }
        }
    }
}
