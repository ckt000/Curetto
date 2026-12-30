package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import app.curetto.player.core.datastore.di.UserPreferencesDataStore
import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.AppThemeMode
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ArtworkColorMode
import app.curetto.player.core.model.GridDensity
import app.curetto.player.core.model.PlaylistSortField
import app.curetto.player.core.model.PreferencesRepository
import app.curetto.player.core.model.SortDirection
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.UserPreferences
import app.curetto.player.core.model.WhitelistPathPolicy
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Preferences repository backed by the `user_preferences.json` typed DataStore file. */
class PreferencesRepositoryImpl @Inject constructor(
    @UserPreferencesDataStore private val dataStore: DataStore<UserPreferencesData>
) : PreferencesRepository {
    override fun observePreferences(): Flow<UserPreferences> = dataStore.data
        .catch { exception ->
            // CorruptionException extends IOException, so it must be rethrown before the
            // IOException branch: the store is configured with a ReplaceFileCorruptionHandler that
            // repairs the file, and masking a corruption that survived it as default preferences
            // would hide a still-broken file.
            if (exception is CorruptionException) {
                throw exception
            }
            if (exception is IOException) {
                emit(UserPreferencesData())
            } else {
                throw exception
            }
        }
        .map { data -> data.toUserPreferences() }

    override fun observePreferencesRepaired(): Flow<Boolean> =
        dataStore.data.map { data -> data.repairedFromCorruption }

    override suspend fun readPreferences(): UserPreferences =
        dataStore.data.first().toUserPreferences()

    override suspend fun updateWhitelistPaths(
        forcePersist: Boolean,
        transform: (List<String>) -> List<String>
    ): List<String> {
        var result = emptyList<String>()
        dataStore.updateData { current ->
            val normalized = WhitelistPathPolicy.normalizeList(transform(current.whitelistPaths))
            val shouldWrite =
                normalized != current.whitelistPaths || (forcePersist && normalized.isNotEmpty())
            if (shouldWrite) {
                result = normalized
                current.copy(
                    whitelistPaths = normalized,
                    repairedFromCorruption = if (normalized.isNotEmpty()) {
                        false
                    } else {
                        current.repairedFromCorruption
                    }
                )
            } else {
                result = current.whitelistPaths
                current
            }
        }
        return result
    }

    override suspend fun restoreWhitelistPaths(
        paths: List<String>,
        repairedFromCorruption: Boolean
    ): List<String> {
        val normalized = WhitelistPathPolicy.normalizeList(paths)
        dataStore.updateData { current ->
            current.copy(
                whitelistPaths = normalized,
                repairedFromCorruption = repairedFromCorruption
            )
        }
        return normalized
    }

    override suspend fun setWhitelistPaths(paths: List<String>) {
        val normalized = WhitelistPathPolicy.normalizeList(paths)
        dataStore.updateData { current ->
            current.copy(
                whitelistPaths = normalized,
                repairedFromCorruption = if (normalized.isNotEmpty()) {
                    false
                } else {
                    current.repairedFromCorruption
                }
            )
        }
    }

    /**
     * Applies every preference field in a single atomic DataStore update so a restore cannot leave
     * the file half written. Returns false when the incoming whitelist holds no usable entry and
     * the stored whitelist was therefore kept: an empty whitelist makes the next scan delete every
     * track row.
     */
    override suspend fun applyImportedPreferences(preferences: UserPreferences): Boolean {
        val whitelist = WhitelistPathPolicy.normalizeList(preferences.whitelistPaths)
        val whitelistApplied = whitelist.isNotEmpty()
        dataStore.updateData { current ->
            current.copy(
                whitelistPaths = if (whitelistApplied) whitelist else current.whitelistPaths,
                repairedFromCorruption = if (whitelistApplied) {
                    false
                } else {
                    current.repairedFromCorruption
                },
                audioOffloading = preferences.audioOffloading,
                artworkColorMode = preferences.artworkColorMode,
                themeMode = preferences.themeMode,
                gridDensity = preferences.gridDensity,
                trackSortField = preferences.trackSortField,
                trackSortDirection = preferences.trackSortDirection.name,
                albumSortField = preferences.albumSortField,
                albumSortDirection = preferences.albumSortDirection.name,
                artistSortField = preferences.artistSortField,
                artistSortDirection = preferences.artistSortDirection.name,
                playlistSortField = preferences.playlistSortField,
                playlistSortDirection = preferences.playlistSortDirection.name
            )
        }
        return whitelistApplied
    }

    override suspend fun setAudioOffloading(enabled: Boolean) {
        dataStore.updateData { current -> current.copy(audioOffloading = enabled) }
    }

    override suspend fun setArtworkColorMode(mode: ArtworkColorMode) {
        dataStore.updateData { current -> current.copy(artworkColorMode = mode) }
    }

    override suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.updateData { current -> current.copy(themeMode = mode) }
    }

    override suspend fun setGridDensity(density: GridDensity) {
        dataStore.updateData { current -> current.copy(gridDensity = density) }
    }

    override suspend fun setTrackSort(field: TrackSortField, direction: SortDirection) {
        dataStore.updateData { current ->
            current.copy(
                trackSortField = field,
                trackSortDirection = direction.name
            )
        }
    }

    override suspend fun setAlbumSort(field: AlbumSortField, direction: SortDirection) {
        dataStore.updateData { current ->
            current.copy(
                albumSortField = field,
                albumSortDirection = direction.name
            )
        }
    }

    override suspend fun setArtistSort(field: ArtistSortField, direction: SortDirection) {
        dataStore.updateData { current ->
            current.copy(
                artistSortField = field,
                artistSortDirection = direction.name
            )
        }
    }

    override suspend fun setPlaylistSort(field: PlaylistSortField, direction: SortDirection) {
        dataStore.updateData { current ->
            current.copy(
                playlistSortField = field,
                playlistSortDirection = direction.name
            )
        }
    }
}
