package app.curetto.addons.runtime

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
internal data class AddonHostPreferencesData(val hostLocaleTag: String? = null)

private object AddonHostPreferencesDataSerializer : Serializer<AddonHostPreferencesData> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: AddonHostPreferencesData = AddonHostPreferencesData()

    override suspend fun readFrom(input: InputStream): AddonHostPreferencesData {
        val text = input.readBytes().toString(Charsets.UTF_8)
        return try {
            json.decodeFromString(AddonHostPreferencesData.serializer(), text)
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to read addon host preferences JSON", exception)
        } catch (exception: IllegalArgumentException) {
            throw CorruptionException("Unable to read addon host preferences JSON", exception)
        }
    }

    override suspend fun writeTo(t: AddonHostPreferencesData, output: OutputStream) {
        val encoded = json.encodeToString(AddonHostPreferencesData.serializer(), t)
        output.write(encoded.toByteArray(Charsets.UTF_8))
    }
}

private val Context.addonHostDataStore: DataStore<AddonHostPreferencesData> by dataStore(
    fileName = "curetto_addons_host_preferences.json",
    serializer = AddonHostPreferencesDataSerializer,
    corruptionHandler = ReplaceFileCorruptionHandler { AddonHostPreferencesData() }
)

/**
 * Process-scoped cache and DataStore persistence for the host UI locale shared across add-ons.
 */
object AddonHostPreferences {
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val persistenceMutex = Mutex()

    @Volatile
    private var cachedLocaleTag: String? = null

    @Volatile
    private var cacheInitialized = false

    private var lastPersistedLocaleTag: String? = null

    fun hostLocaleTagFlow(context: Context): Flow<String?> =
        context.applicationContext.addonHostDataStore.data
            .map { data ->
                data.hostLocaleTag?.takeIf { it.isNotBlank() }
            }
            .map { tag ->
                cacheInitialHostLocaleTag(tag)
                tag
            }

    suspend fun currentHostLocaleTag(context: Context): String? =
        if (cacheInitialized) cachedLocaleTag else hostLocaleTagFlow(context).first()

    /** Last known locale tag without touching DataStore; safe on main/Binder threads. */
    fun cachedHostLocaleTag(): String? = if (cacheInitialized) cachedLocaleTag else null

    /**
     * Updates the in-memory cache immediately and persists the tag asynchronously.
     * Safe to call from main and Binder threads.
     */
    fun updateHostLocaleTagAsync(context: Context, localeTag: String) {
        val normalized = localeTag.trim()
        if (normalized.isEmpty()) return
        if (!updateCachedHostLocaleTagIfChanged(normalized)) return
        val appContext = context.applicationContext
        persistenceScope.launch {
            try {
                persistLatestHostLocaleTag(appContext)
            } catch (_: Exception) {
                // Locale persistence is best-effort; the cached tag remains usable.
            }
        }
    }

    private suspend fun persistLatestHostLocaleTag(appContext: Context) {
        persistenceMutex.withLock {
            val latest = cachedLocaleTag ?: return@withLock
            if (lastPersistedLocaleTag == latest) return@withLock
            appContext.addonHostDataStore.updateData { current ->
                current.copy(hostLocaleTag = latest)
            }
            lastPersistedLocaleTag = latest
        }
    }

    @Synchronized
    private fun cacheInitialHostLocaleTag(localeTag: String?) {
        if (!cacheInitialized) {
            cachedLocaleTag = localeTag
            cacheInitialized = true
        }
    }

    @Synchronized
    private fun updateCachedHostLocaleTagIfChanged(localeTag: String): Boolean {
        if (cacheInitialized && cachedLocaleTag == localeTag) return false
        cachedLocaleTag = localeTag
        cacheInitialized = true
        return true
    }
}
