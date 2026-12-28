package app.curetto.player.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import app.curetto.player.core.datastore.di.UserPreferencesDataStore
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Reports whether the `user_preferences` file was unreadable and has been replaced by its
 * corruption handler.
 *
 * The scan whitelist lives in that file, so a repair leaves the stored folder list unknown: the
 * repository then reports the documented default (`Music/sync/`) even though the user's real
 * folders may be elsewhere. A scan that reconciles stored tracks against that default deletes
 * every track outside it, so the scanner must be able to tell a repaired file from a normal one
 * and refuse to reconcile.
 */
interface UserPreferencesRepairState {
    /** True while the file still carries the repair marker, that is until a whitelist is stored. */
    suspend fun wasRepairedFromCorruption(): Boolean

    /** Observes whether the file currently carries the corruption-repair marker. */
    fun observeRepairedFromCorruption(): Flow<Boolean>
}

/**
 * Reads the repair marker directly from the store, deliberately without an `IOException` catch: a
 * read that still fails must surface as a failure, never as "not repaired", because the scan gate
 * treats "not repaired" as permission to reconcile and delete.
 */
class UserPreferencesRepairStateImpl @Inject constructor(
    @UserPreferencesDataStore private val dataStore: DataStore<Preferences>
) : UserPreferencesRepairState {
    override suspend fun wasRepairedFromCorruption(): Boolean =
        dataStore.data.first()[USER_PREFERENCES_REPAIRED] == true

    override fun observeRepairedFromCorruption(): Flow<Boolean> =
        dataStore.data.map { preferences -> preferences[USER_PREFERENCES_REPAIRED] == true }
}
