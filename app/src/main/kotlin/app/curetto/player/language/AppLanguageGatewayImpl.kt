package app.curetto.player.language

import android.app.LocaleManager
import android.content.Context
import app.curetto.player.core.model.AppLanguageGateway
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

class AppLanguageGatewayImpl(private val context: Context) : AppLanguageGateway {
    override fun currentLocaleTag(): String? {
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            ?: return null
        if (locales.isEmpty) return null
        return locales[0].toLanguageTag()
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppLanguageModule {
    @Provides
    @Singleton
    fun provideAppLanguageGateway(@ApplicationContext context: Context): AppLanguageGateway =
        AppLanguageGatewayImpl(context)
}
