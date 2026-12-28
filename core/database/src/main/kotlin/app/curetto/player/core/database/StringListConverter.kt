package app.curetto.player.core.database

import androidx.room3.ColumnTypeConverter
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Room 3 converter registration uses the @ColumnTypeConverter annotation. */
object StringListConverter {
    private val serializer = ListSerializer(String.serializer())

    @ColumnTypeConverter
    fun fromList(value: List<String>): String = Json.encodeToString(serializer, value)

    @ColumnTypeConverter
    fun toList(value: String): List<String> = decodeStringList(value)

    internal fun decodeStringList(raw: String): List<String> = try {
        Json.decodeFromString(serializer, raw)
    } catch (_: SerializationException) {
        emptyList()
    } catch (_: IllegalArgumentException) {
        emptyList()
    }
}
