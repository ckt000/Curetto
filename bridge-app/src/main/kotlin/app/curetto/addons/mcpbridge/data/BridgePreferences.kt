package app.curetto.addons.mcpbridge.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import app.curetto.addons.mcpbridge.PORT_MAX
import app.curetto.addons.mcpbridge.PORT_MIN
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

@Serializable
internal data class BridgePreferencesData(
    val port: Int = BridgePreferences.DEFAULT_PORT,
    val bearerToken: String = "",
    val idleTimeoutMinutes: Int = BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES
)

private object BridgePreferencesDataSerializer : Serializer<BridgePreferencesData> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: BridgePreferencesData = BridgePreferencesData()

    override suspend fun readFrom(input: InputStream): BridgePreferencesData {
        val text = input.readBytes().toString(Charsets.UTF_8)
        return try {
            json.decodeFromString(BridgePreferencesData.serializer(), text)
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to read bridge preferences JSON", exception)
        } catch (exception: IllegalArgumentException) {
            throw CorruptionException("Unable to read bridge preferences JSON", exception)
        }
    }

    override suspend fun writeTo(t: BridgePreferencesData, output: OutputStream) {
        val encoded = json.encodeToString(BridgePreferencesData.serializer(), t)
        output.write(encoded.toByteArray(Charsets.UTF_8))
    }
}

private val Context.bridgeDataStore: DataStore<BridgePreferencesData> by dataStore(
    fileName = "curetto_bridge_preferences.json",
    serializer = BridgePreferencesDataSerializer,
    corruptionHandler = ReplaceFileCorruptionHandler { BridgePreferencesData() }
)

/** Persistent bridge configuration: loopback port, bearer token and idle timeout. */
class BridgePreferences(context: Context) {
    private val appContext = context.applicationContext

    val port: Flow<Int> = appContext.bridgeDataStore.data.map(BridgePreferencesData::port)

    val bearerToken: Flow<String> =
        appContext.bridgeDataStore.data.map(BridgePreferencesData::bearerToken)

    val idleTimeoutMinutes: Flow<Int> = appContext.bridgeDataStore.data.map { data ->
        sanitizeIdleTimeoutMinutes(data.idleTimeoutMinutes)
    }

    suspend fun currentPort(): Int = port.first()

    suspend fun currentIdleTimeoutMinutes(): Int = idleTimeoutMinutes.first()

    suspend fun setPort(port: Int) {
        val clamped = port.coerceIn(PORT_MIN, PORT_MAX)
        appContext.bridgeDataStore.updateData { current -> current.copy(port = clamped) }
    }

    suspend fun setIdleTimeoutMinutes(minutes: Int) {
        val sanitized = sanitizeIdleTimeoutMinutes(minutes)
        appContext.bridgeDataStore.updateData { current ->
            current.copy(idleTimeoutMinutes = sanitized)
        }
    }

    suspend fun ensureBearerToken(): String {
        val existing = appContext.bridgeDataStore.data.first().bearerToken
        if (existing.isNotBlank()) return existing
        var resolved = ""
        appContext.bridgeDataStore.updateData { current ->
            if (current.bearerToken.isNotBlank()) {
                resolved = current.bearerToken
                current
            } else {
                val generated = UUID.randomUUID().toString()
                resolved = generated
                current.copy(bearerToken = generated)
            }
        }
        return resolved
    }

    suspend fun resetBearerToken(): String {
        val generated = UUID.randomUUID().toString()
        appContext.bridgeDataStore.updateData { current ->
            current.copy(bearerToken = generated)
        }
        return generated
    }

    companion object {
        const val DEFAULT_PORT = 38420
        const val DEFAULT_IDLE_TIMEOUT_MINUTES = 10
        val IDLE_TIMEOUT_OPTIONS = listOf(10, 30, 60)
    }
}

private fun sanitizeIdleTimeoutMinutes(minutes: Int): Int =
    BridgePreferences.IDLE_TIMEOUT_OPTIONS.minByOrNull { option -> abs(option - minutes) }
        ?: BridgePreferences.DEFAULT_IDLE_TIMEOUT_MINUTES
