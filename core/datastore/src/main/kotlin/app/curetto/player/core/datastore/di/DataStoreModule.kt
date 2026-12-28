package app.curetto.player.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import androidx.datastore.preferences.preferencesDataStoreFile
import app.curetto.player.core.datastore.LOCAL_DEVICE_STATE_REPAIRED
import app.curetto.player.core.datastore.LocalDeviceStateStore
import app.curetto.player.core.datastore.LocalDeviceStateStoreImpl
import app.curetto.player.core.datastore.PreferencesRepositoryImpl
import app.curetto.player.core.datastore.USER_PREFERENCES_REPAIRED
import app.curetto.player.core.datastore.UserPreferencesRepairState
import app.curetto.player.core.datastore.UserPreferencesRepairStateImpl
import app.curetto.player.core.datastore.repairedPreferences
import app.curetto.player.core.model.PreferencesRepository
import app.curetto.player.core.model.SafTreeUriProvider
import app.curetto.player.core.model.SafTreeUriStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Provides the two independent Preferences DataStore files and binds their consumers.
 *
 * `user_preferences` holds user settings that may be backed up, while `local_device_state`
 * holds device-only scan state that is excluded from backup.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class DataStoreModule {
    @Binds
    @Singleton
    abstract fun bindPreferencesRepository(
        repository: PreferencesRepositoryImpl
    ): PreferencesRepository

    @Binds
    @Singleton
    abstract fun bindLocalDeviceStateStore(store: LocalDeviceStateStoreImpl): LocalDeviceStateStore

    @Binds
    @Singleton
    abstract fun bindSafTreeUriProvider(store: LocalDeviceStateStoreImpl): SafTreeUriProvider

    @Binds
    @Singleton
    abstract fun bindSafTreeUriStore(store: LocalDeviceStateStoreImpl): SafTreeUriStore

    @Binds
    @Singleton
    abstract fun bindUserPreferencesRepairState(
        state: UserPreferencesRepairStateImpl
    ): UserPreferencesRepairState

    companion object {
        private const val USER_PREFERENCES_FILE_NAME = "user_preferences"
        private const val LOCAL_DEVICE_STATE_FILE_NAME = "local_device_state"

        @Provides
        @Singleton
        @UserPreferencesDataStore
        fun provideUserPreferencesDataStore(
            @ApplicationContext context: Context
        ): DataStore<Preferences> = createPreferencesDataStore(
            context = context,
            fileName = USER_PREFERENCES_FILE_NAME,
            repairMarker = USER_PREFERENCES_REPAIRED
        )

        @Provides
        @Singleton
        @LocalDeviceStateDataStore
        fun provideLocalDeviceStateDataStore(
            @ApplicationContext context: Context
        ): DataStore<Preferences> = createPreferencesDataStore(
            context = context,
            fileName = LOCAL_DEVICE_STATE_FILE_NAME,
            repairMarker = LOCAL_DEVICE_STATE_REPAIRED
        )

        /**
         * Builds a Preferences DataStore on the `DataStore.Builder` API, the current alternative to
         * `DataStoreFactory` / `PreferenceDataStoreFactory` that takes a `CoroutineContext`
         * instead of a `CoroutineScope`.
         *
         * The context must carry a `Job` and must outlive every caller, so it is a process-wide
         * `SupervisorJob` on `Dispatchers.IO`; cancelling it would terminate DataStore's internal
         * operations. The storage is the same `FileStorage` + [PreferencesFileSerializer] pair the
         * preferences factory builds internally, so the on-disk format and file name are unchanged.
         *
         * Both stores get a [ReplaceFileCorruptionHandler], because a corrupt file that keeps
         * throwing `CorruptionException` on every read and every later `edit {}` leaves the app
         * unusable. The handler never repairs to empty preferences: it writes [repairMarker] alone,
         * so a repaired file stays distinguishable from a file that was never written. That
         * distinction is what keeps corruption from reaching the two destructive paths - the scan
         * reconciliation that deletes every track outside the resolved whitelist, and
         * `DeviceIdentityManager.ensureIdentityMigrated()`, which clears the whole `tracks` table
         * when the device instance id reads as absent. A file that does not exist yields the
         * serializer's default value and never reaches the handler, so a fresh install and a
         * restored database (which excludes `local_device_state`) keep their existing behaviour.
         */
        private fun createPreferencesDataStore(
            context: Context,
            fileName: String,
            repairMarker: Preferences.Key<Boolean>
        ): DataStore<Preferences> = DataStore.Builder(
            storage = FileStorage(
                serializer = PreferencesFileSerializer,
                produceFile = { context.preferencesDataStoreFile(fileName) }
            ),
            context = SupervisorJob() + Dispatchers.IO
        )
            .setCorruptionHandler(
                ReplaceFileCorruptionHandler { repairedPreferences(repairMarker) }
            )
            .build()
    }
}
