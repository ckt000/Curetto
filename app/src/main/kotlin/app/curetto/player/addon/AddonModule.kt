package app.curetto.player.addon

import app.curetto.player.core.model.AddonGateway
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AddonScope

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AddonIoDispatcher

@Module
@InstallIn(SingletonComponent::class)
abstract class AddonModule {
    @Binds
    @Singleton
    abstract fun bindAddonGateway(impl: AddonGatewayImpl): AddonGateway

    companion object {
        @Provides
        @Singleton
        @AddonIoDispatcher
        fun provideAddonIoDispatcher(): CoroutineDispatcher = Dispatchers.IO

        @Provides
        @Singleton
        @AddonScope
        fun provideAddonScope(
            @AddonIoDispatcher ioDispatcher: CoroutineDispatcher
        ): CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    }
}
