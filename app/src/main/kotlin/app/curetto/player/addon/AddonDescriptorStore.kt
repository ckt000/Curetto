package app.curetto.player.addon

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException

private val Context.addonDiscoveryDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "curetto_addon_discovery"
)

/**
 * Asynchronous DataStore-backed cache of last-known add-on descriptors per package so force-stopped
 * companion packages remain visible without synchronous SharedPreferences reads on construction.
 */
@Singleton
class AddonDescriptorStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val dataStore = context.addonDiscoveryDataStore

    suspend fun loadAll(): HashMap<String, List<AddonDescriptor>> {
        val preferences = dataStore.data.first()
        val result = HashMap<String, List<AddonDescriptor>>()
        for ((key, value) in preferences.asMap()) {
            val packageName = key.name
            if (packageName.isBlank() || value !is String) continue
            val descriptors = try {
                AddonCodec.decodeDescriptorList(value)
            } catch (_: SerializationException) {
                continue
            } catch (_: IllegalArgumentException) {
                continue
            }
            if (descriptors.isNotEmpty()) {
                result[packageName] = descriptors
            }
        }
        return result
    }

    suspend fun put(packageName: String, descriptors: List<AddonDescriptor>) {
        val key = stringPreferencesKey(packageName)
        val encoded = AddonCodec.encodeDescriptorList(descriptors)
        dataStore.edit { preferences ->
            preferences[key] = encoded
        }
    }

    suspend fun remove(packageName: String) {
        val key = stringPreferencesKey(packageName)
        dataStore.edit { preferences ->
            preferences.remove(key)
        }
    }
}
