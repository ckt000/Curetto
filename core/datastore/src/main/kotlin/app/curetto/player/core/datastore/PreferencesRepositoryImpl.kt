package app.curetto.player.core.datastore

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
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

/** Preferences repository backed by the `user_preferences` DataStore file. */
class PreferencesRepositoryImpl @Inject constructor(
    @UserPreferencesDataStore private val dataStore: DataStore<Preferences>
) : PreferencesRepository {
    override fun observePreferences(): Flow<UserPreferences> = dataStore.data
        .catch { exception ->
            // CorruptionException extends IOException, so it must be rethrown before the
            // IOException branch: the store is configured with a ReplaceFileCorruptionHandler that
            // repairs the file, and masking a corruption that survived it as an empty preference
            // set would hide a still-broken file.
            if (exception is CorruptionException) {
                throw exception
            }
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map(::toUserPreferences)

    override fun observePreferencesRepaired(): Flow<Boolean> = dataStore.data
        .map { preferences -> preferences[USER_PREFERENCES_REPAIRED] == true }

    override suspend fun readPreferences(): UserPreferences =
        toUserPreferences(dataStore.data.first())

    private fun toUserPreferences(preferences: Preferences): UserPreferences {
        val trackSortField = parseTrackSortField(preferences[TRACK_SORT_FIELD])
        val albumSortField = parseAlbumSortField(preferences[ALBUM_SORT_FIELD])
        val artistSortField = parseArtistSortField(preferences[ARTIST_SORT_FIELD])
        val playlistSortField = parsePlaylistSortField(preferences[PLAYLIST_SORT_FIELD])
        return UserPreferences(
            // An absent key yields the documented default, which is also what a repaired file
            // reports. The repair marker keeps that state visible through
            // UserPreferencesRepairState so the scanner can refuse to reconcile against a
            // whitelist it cannot trust.
            whitelistPaths = preferences[WHITELIST_PATHS]?.toList()
                ?: DEFAULT_WHITELIST_PATHS,
            audioOffloading = preferences[AUDIO_OFFLOADING] ?: true,
            artworkColorMode = parseArtworkColorMode(preferences[ARTWORK_COLOR_MODE]),
            themeMode = parseThemeMode(preferences[THEME_MODE]),
            gridDensity = parseGridDensity(preferences[GRID_DENSITY]),
            pinyinFallbackForHan = preferences[PINYIN_FALLBACK_FOR_HAN] ?: false,
            trackSortField = trackSortField,
            trackSortDirection = parseSortDirection(
                preferences[TRACK_SORT_DIRECTION],
                trackSortField.defaultDirection
            ),
            albumSortField = albumSortField,
            albumSortDirection = parseSortDirection(
                preferences[ALBUM_SORT_DIRECTION],
                albumSortField.defaultDirection
            ),
            artistSortField = artistSortField,
            artistSortDirection = parseSortDirection(
                preferences[ARTIST_SORT_DIRECTION],
                artistSortField.defaultDirection
            ),
            playlistSortField = playlistSortField,
            playlistSortDirection = parseSortDirection(
                preferences[PLAYLIST_SORT_DIRECTION],
                playlistSortField.defaultDirection
            )
        )
    }

    override suspend fun updateWhitelistPaths(
        forcePersist: Boolean,
        transform: (List<String>) -> List<String>
    ): List<String> {
        var result = emptyList<String>()
        dataStore.edit { preferences ->
            val current = preferences[WHITELIST_PATHS]?.toList() ?: DEFAULT_WHITELIST_PATHS
            val normalized = WhitelistPathPolicy.normalizeList(transform(current))
            val shouldWrite = normalized != current || (forcePersist && normalized.isNotEmpty())
            if (shouldWrite) {
                preferences[WHITELIST_PATHS] = normalized.toSet()
                if (normalized.isNotEmpty()) {
                    preferences.remove(USER_PREFERENCES_REPAIRED)
                }
            }
            result = if (shouldWrite) normalized else current
        }
        return result
    }

    override suspend fun setWhitelistPaths(paths: List<String>) {
        val normalized = WhitelistPathPolicy.normalizeList(paths)
        dataStore.edit { preferences ->
            preferences[WHITELIST_PATHS] = normalized.toSet()
            if (normalized.isNotEmpty()) preferences.remove(USER_PREFERENCES_REPAIRED)
        }
    }

    /**
     * Applies every preference key in a single DataStore edit so a restore cannot leave the file
     * half written. Returns false when the incoming whitelist holds no usable entry and the
     * stored whitelist was therefore kept: an empty whitelist makes the next scan delete every
     * track row.
     */
    override suspend fun applyImportedPreferences(preferences: UserPreferences): Boolean {
        val whitelist = WhitelistPathPolicy.normalizeList(preferences.whitelistPaths)
        val whitelistApplied = whitelist.isNotEmpty()
        dataStore.edit { stored ->
            if (whitelistApplied) {
                stored[WHITELIST_PATHS] = whitelist.toSet()
                stored.remove(USER_PREFERENCES_REPAIRED)
            }
            stored[AUDIO_OFFLOADING] = preferences.audioOffloading
            stored[ARTWORK_COLOR_MODE] = preferences.artworkColorMode.name
            stored[THEME_MODE] = preferences.themeMode.name
            stored[GRID_DENSITY] = preferences.gridDensity.name
            stored[PINYIN_FALLBACK_FOR_HAN] = preferences.pinyinFallbackForHan
            stored[TRACK_SORT_FIELD] = preferences.trackSortField.name
            stored[TRACK_SORT_DIRECTION] = preferences.trackSortDirection.name
            stored[ALBUM_SORT_FIELD] = preferences.albumSortField.name
            stored[ALBUM_SORT_DIRECTION] = preferences.albumSortDirection.name
            stored[ARTIST_SORT_FIELD] = preferences.artistSortField.name
            stored[ARTIST_SORT_DIRECTION] = preferences.artistSortDirection.name
            stored[PLAYLIST_SORT_FIELD] = preferences.playlistSortField.name
            stored[PLAYLIST_SORT_DIRECTION] = preferences.playlistSortDirection.name
        }
        return whitelistApplied
    }

    override suspend fun setAudioOffloading(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[AUDIO_OFFLOADING] = enabled
        }
    }

    override suspend fun setArtworkColorMode(mode: ArtworkColorMode) {
        dataStore.edit { preferences ->
            preferences[ARTWORK_COLOR_MODE] = mode.name
        }
    }

    override suspend fun setThemeMode(mode: AppThemeMode) {
        dataStore.edit { preferences ->
            preferences[THEME_MODE] = mode.name
        }
    }

    override suspend fun setGridDensity(density: GridDensity) {
        dataStore.edit { preferences ->
            preferences[GRID_DENSITY] = density.name
        }
    }

    override suspend fun setPinyinFallbackForHan(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[PINYIN_FALLBACK_FOR_HAN] = enabled
        }
    }

    override suspend fun setTrackSort(field: TrackSortField, direction: SortDirection) {
        dataStore.edit { preferences ->
            preferences[TRACK_SORT_FIELD] = field.name
            preferences[TRACK_SORT_DIRECTION] = direction.name
        }
    }

    override suspend fun setAlbumSort(field: AlbumSortField, direction: SortDirection) {
        dataStore.edit { preferences ->
            preferences[ALBUM_SORT_FIELD] = field.name
            preferences[ALBUM_SORT_DIRECTION] = direction.name
        }
    }

    override suspend fun setArtistSort(field: ArtistSortField, direction: SortDirection) {
        dataStore.edit { preferences ->
            preferences[ARTIST_SORT_FIELD] = field.name
            preferences[ARTIST_SORT_DIRECTION] = direction.name
        }
    }

    override suspend fun setPlaylistSort(field: PlaylistSortField, direction: SortDirection) {
        dataStore.edit { preferences ->
            preferences[PLAYLIST_SORT_FIELD] = field.name
            preferences[PLAYLIST_SORT_DIRECTION] = direction.name
        }
    }

    private companion object {
        val WHITELIST_PATHS = stringSetPreferencesKey("whitelist_paths")
        val AUDIO_OFFLOADING = booleanPreferencesKey("audio_offloading")
        val ARTWORK_COLOR_MODE = stringPreferencesKey("artwork_color_mode")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val GRID_DENSITY = stringPreferencesKey("grid_density")
        val PINYIN_FALLBACK_FOR_HAN = booleanPreferencesKey("pinyin_fallback_for_han")
        val TRACK_SORT_FIELD = stringPreferencesKey("track_sort_field")
        val TRACK_SORT_DIRECTION = stringPreferencesKey("track_sort_direction")
        val ALBUM_SORT_FIELD = stringPreferencesKey("album_sort_field")
        val ALBUM_SORT_DIRECTION = stringPreferencesKey("album_sort_direction")
        val ARTIST_SORT_FIELD = stringPreferencesKey("artist_sort_field")
        val ARTIST_SORT_DIRECTION = stringPreferencesKey("artist_sort_direction")
        val PLAYLIST_SORT_FIELD = stringPreferencesKey("playlist_sort_field")
        val PLAYLIST_SORT_DIRECTION = stringPreferencesKey("playlist_sort_direction")
        val DEFAULT_WHITELIST_PATHS = listOf(WhitelistPathPolicy.DEFAULT_PATH)
    }
}
