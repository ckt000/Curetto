package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.AppThemeMode
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ArtworkColorMode
import app.curetto.player.core.model.GridDensity
import app.curetto.player.core.model.PlaylistSortField
import app.curetto.player.core.model.SortDirection
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.UserPreferences
import app.curetto.player.core.model.WhitelistPathPolicy
import java.io.InputStream
import java.io.OutputStream
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/**
 * Typed JSON schema persisted in `user_preferences.json`.
 *
 * Enum fields use fallback serializers so unknown names from future or downgraded builds never
 * fail deserialization. Sort directions remain nullable strings so an unknown or absent direction
 * resolves to the associated sort field's `defaultDirection` in [toUserPreferences].
 *
 * [repairedFromCorruption] is written only by the store's `ReplaceFileCorruptionHandler` (or when
 * migrating a corrupt legacy `.preferences_pb` file) so a repaired file stays distinguishable from
 * a fresh install until a non-empty whitelist is explicitly persisted.
 */
@Serializable
data class UserPreferencesData(
    val whitelistPaths: List<String> = listOf(WhitelistPathPolicy.DEFAULT_PATH),
    val audioOffloading: Boolean = true,
    @Serializable(with = ArtworkColorModeSerializer::class)
    val artworkColorMode: ArtworkColorMode = ArtworkColorMode.VIBRANT_FIRST,
    @Serializable(with = AppThemeModeSerializer::class)
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    @Serializable(with = GridDensitySerializer::class)
    val gridDensity: GridDensity = GridDensity.STANDARD,
    val pinyinFallbackForHan: Boolean = false,
    @Serializable(with = TrackSortFieldSerializer::class)
    val trackSortField: TrackSortField = TrackSortField.TITLE,
    val trackSortDirection: String? = null,
    @Serializable(with = AlbumSortFieldSerializer::class)
    val albumSortField: AlbumSortField = AlbumSortField.TITLE,
    val albumSortDirection: String? = null,
    @Serializable(with = ArtistSortFieldSerializer::class)
    val artistSortField: ArtistSortField = ArtistSortField.NAME,
    val artistSortDirection: String? = null,
    @Serializable(with = PlaylistSortFieldSerializer::class)
    val playlistSortField: PlaylistSortField = PlaylistSortField.NAME,
    val playlistSortDirection: String? = null,
    val repairedFromCorruption: Boolean = false
)

internal fun UserPreferencesData.toUserPreferences(): UserPreferences = UserPreferences(
    whitelistPaths = whitelistPaths,
    audioOffloading = audioOffloading,
    artworkColorMode = artworkColorMode,
    themeMode = themeMode,
    gridDensity = gridDensity,
    pinyinFallbackForHan = pinyinFallbackForHan,
    trackSortField = trackSortField,
    trackSortDirection = resolveSortDirection(trackSortDirection, trackSortField.defaultDirection),
    albumSortField = albumSortField,
    albumSortDirection = resolveSortDirection(albumSortDirection, albumSortField.defaultDirection),
    artistSortField = artistSortField,
    artistSortDirection = resolveSortDirection(
        artistSortDirection,
        artistSortField.defaultDirection
    ),
    playlistSortField = playlistSortField,
    playlistSortDirection = resolveSortDirection(
        playlistSortDirection,
        playlistSortField.defaultDirection
    )
)

internal fun resolveSortDirection(value: String?, fallback: SortDirection): SortDirection =
    SortDirection.entries.firstOrNull { it.name == value } ?: fallback

abstract class SafeEnumSerializer<E : Enum<E>>(
    serialName: String,
    private val entries: List<E>,
    private val defaultValue: E
) : KSerializer<E> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor(serialName, PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: E) {
        encoder.encodeString(value.name)
    }

    override fun deserialize(decoder: Decoder): E {
        val raw = decoder.decodeString()
        return entries.firstOrNull { it.name == raw } ?: defaultValue
    }
}

object ArtworkColorModeSerializer : SafeEnumSerializer<ArtworkColorMode>(
    serialName = "ArtworkColorMode",
    entries = ArtworkColorMode.entries,
    defaultValue = ArtworkColorMode.VIBRANT_FIRST
)

object AppThemeModeSerializer : SafeEnumSerializer<AppThemeMode>(
    serialName = "AppThemeMode",
    entries = AppThemeMode.entries,
    defaultValue = AppThemeMode.SYSTEM
)

object GridDensitySerializer : SafeEnumSerializer<GridDensity>(
    serialName = "GridDensity",
    entries = GridDensity.entries,
    defaultValue = GridDensity.STANDARD
)

object TrackSortFieldSerializer : SafeEnumSerializer<TrackSortField>(
    serialName = "TrackSortField",
    entries = TrackSortField.entries,
    defaultValue = TrackSortField.TITLE
)

object AlbumSortFieldSerializer : SafeEnumSerializer<AlbumSortField>(
    serialName = "AlbumSortField",
    entries = AlbumSortField.entries,
    defaultValue = AlbumSortField.TITLE
)

object ArtistSortFieldSerializer : SafeEnumSerializer<ArtistSortField>(
    serialName = "ArtistSortField",
    entries = ArtistSortField.entries,
    defaultValue = ArtistSortField.NAME
)

object PlaylistSortFieldSerializer : SafeEnumSerializer<PlaylistSortField>(
    serialName = "PlaylistSortField",
    entries = PlaylistSortField.entries,
    defaultValue = PlaylistSortField.NAME
)

internal object UserPreferencesDataSerializer : Serializer<UserPreferencesData> {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override val defaultValue: UserPreferencesData = UserPreferencesData()

    override suspend fun readFrom(input: InputStream): UserPreferencesData {
        val text = input.readBytes().toString(Charsets.UTF_8)
        return try {
            json.decodeFromString(UserPreferencesData.serializer(), text)
        } catch (exception: SerializationException) {
            throw CorruptionException("Unable to read user preferences JSON", exception)
        } catch (exception: IllegalArgumentException) {
            throw CorruptionException("Unable to read user preferences JSON", exception)
        }
    }

    override suspend fun writeTo(t: UserPreferencesData, output: OutputStream) {
        val encoded = json.encodeToString(UserPreferencesData.serializer(), t)
        output.write(encoded.toByteArray(Charsets.UTF_8))
    }
}
