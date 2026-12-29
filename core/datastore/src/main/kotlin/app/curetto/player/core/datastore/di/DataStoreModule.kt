package app.curetto.player.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import app.curetto.player.core.datastore.LocalDeviceStateData
import app.curetto.player.core.datastore.LocalDeviceStateDataSerializer
import app.curetto.player.core.datastore.LocalDeviceStateStore
import app.curetto.player.core.datastore.LocalDeviceStateStoreImpl
import app.curetto.player.core.datastore.PreferencesRepositoryImpl
import app.curetto.player.core.datastore.UserPreferencesData
import app.curetto.player.core.datastore.UserPreferencesDataSerializer
import app.curetto.player.core.datastore.UserPreferencesRepairState
import app.curetto.player.core.datastore.UserPreferencesRepairStateImpl
import app.curetto.player.core.datastore.localDeviceStateLegacyMigration
import app.curetto.player.core.datastore.userPreferencesLegacyMigration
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
 * Provides the two independent typed DataStore files and binds their consumers.
 *
 * `user_preferences.json` holds user settings that may be backed up, while
 * `local_device_state.json` holds device-only scan state that is excluded from backup.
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
        private const val USER_PREFERENCES_LEGACY_NAME = "user_preferences"
        private const val USER_PREFERENCES_FILE_NAME = "user_preferences.json"
        private const val LOCAL_DEVICE_STATE_LEGACY_NAME = "local_device_state"
        private const val LOCAL_DEVICE_STATE_FILE_NAME = "local_device_state.json"

        @Provides
        @Singleton
        @UserPreferencesDataStore
        fun provideUserPreferencesDataStore(
            @ApplicationContext context: Context
        ): DataStore<UserPreferencesData> = createTypedDataStore(
            context = context,
            fileName = USER_PREFERENCES_FILE_NAME,
            serializer = UserPreferencesDataSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler {
                UserPreferencesData(repairedFromCorruption = true)
            },
            migrations = listOf(
                userPreferencesLegacyMigration(
                    context = context,
                    legacyFileName = USER_PREFERENCES_LEGACY_NAME
                )
            )
        )

        @Provides
        @Singleton
        @LocalDeviceStateDataStore
        fun provideLocalDeviceStateDataStore(
            @ApplicationContext context: Context
        ): DataStore<LocalDeviceStateData> = createTypedDataStore(
            context = context,
            fileName = LOCAL_DEVICE_STATE_FILE_NAME,
            serializer = LocalDeviceStateDataSerializer,
            corruptionHandler = ReplaceFileCorruptionHandler {
                LocalDeviceStateData(repairedFromCorruption = true)
            },
            migrations = listOf(
                localDeviceStateLegacyMigration(
                    context = context,
                    legacyFileName = LOCAL_DEVICE_STATE_LEGACY_NAME
                )
            )
        )

        /**
         * Builds a typed DataStore on the `DataStore.Builder` API, taking a process-wide
         * `SupervisorJob` on `Dispatchers.IO`; cancelling it would terminate DataStore's internal
         * operations.
         *
         * Both stores carry a [ReplaceFileCorruptionHandler] that sets `repairedFromCorruption =
         * true` rather than returning clean defaults, keeping repaired files distinguishable from
         * fresh installs so neither scan reconciliation nor `DeviceIdentityManager` wipes tracks.
         * One-time [migrations] import legacy `.preferences_pb` files on first access.
         */
        private fun <T> createTypedDataStore(
            context: Context,
            fileName: String,
            serializer: Serializer<T>,
            corruptionHandler: ReplaceFileCorruptionHandler<T>,
            migrations: List<DataMigration<T>>
        ): DataStore<T> = DataStore.Builder(
            storage = FileStorage(
                serializer = serializer,
                produceFile = { context.dataStoreFile(fileName) }
            ),
            context = SupervisorJob() + Dispatchers.IO
        )
            .setCorruptionHandler(corruptionHandler)
            .addMigrations(migrations)
            .build()
    }
}
