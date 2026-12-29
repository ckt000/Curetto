package app.curetto.player.addon

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import app.curetto.addon.api.AddonCodec
import app.curetto.addon.api.AddonDescriptor
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

private object AddonDescriptorMapSerializer : Serializer<Map<String, List<AddonDescriptor>>> {
    private val mapSerializer =
        MapSerializer(String.serializer(), ListSerializer(AddonDescriptor.serializer()))

    override val defaultValue: Map<String, List<AddonDescriptor>> = emptyMap()

    override suspend fun readFrom(input: InputStream): Map<String, List<AddonDescriptor>> {
        val text = input.readBytes().toString(Charsets.UTF_8)
        return try {
            AddonCodec.json.decodeFromString(mapSerializer, text)
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to read addon discovery JSON", exception)
        } catch (exception: IllegalArgumentException) {
            throw CorruptionException("Unable to read addon discovery JSON", exception)
        }
    }

    override suspend fun writeTo(t: Map<String, List<AddonDescriptor>>, output: OutputStream) {
        val encoded = AddonCodec.json.encodeToString(mapSerializer, t)
        output.write(encoded.toByteArray(Charsets.UTF_8))
    }
}

private val Context.addonDiscoveryDataStore: DataStore<Map<String, List<AddonDescriptor>>> by
    dataStore(
        fileName = "curetto_addon_discovery.json",
        serializer = AddonDescriptorMapSerializer,
        corruptionHandler = ReplaceFileCorruptionHandler { emptyMap() }
    )

/**
 * Asynchronous typed DataStore-backed cache of last-known add-on descriptors per package so
 * force-stopped companion packages remain visible without synchronous SharedPreferences reads on
 * construction.
 */
@Singleton
class AddonDescriptorStore @Inject constructor(@ApplicationContext private val context: Context) {
    private val dataStore = context.addonDiscoveryDataStore

    suspend fun loadAll(): HashMap<String, List<AddonDescriptor>> {
        val stored = dataStore.data.first()
        val result = HashMap<String, List<AddonDescriptor>>()
        for ((packageName, descriptors) in stored) {
            if (packageName.isNotBlank() && descriptors.isNotEmpty()) {
                result[packageName] = descriptors
            }
        }
        return result
    }

    suspend fun put(packageName: String, descriptors: List<AddonDescriptor>) {
        dataStore.updateData { current ->
            val updated = current.toMutableMap()
            updated[packageName] = descriptors
            updated
        }
    }

    suspend fun remove(packageName: String) {
        dataStore.updateData { current ->
            if (packageName !in current) return@updateData current
            val updated = current.toMutableMap()
            updated.remove(packageName)
            updated
        }
    }
}
