package app.curetto.player.language

import android.app.LocaleManager
import android.content.Context
import android.os.LocaleList
import app.curetto.player.core.model.AppLanguage
import app.curetto.player.core.model.AppLanguageGateway
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

class AppLanguageGatewayImpl(private val context: Context) : AppLanguageGateway {
    override fun currentLanguage(): AppLanguage {
        val locales = context.getSystemService(LocaleManager::class.java).applicationLocales
        if (locales.isEmpty) return AppLanguage.SYSTEM
        val language = locales[0].language
        return if (language.startsWith("zh")) {
            AppLanguage.SIMPLIFIED_CHINESE
        } else {
            AppLanguage.ENGLISH
        }
    }

    override fun setLanguage(language: AppLanguage) {
        val locales = language.languageTag
            ?.let { LocaleList.forLanguageTags(it) }
            ?: LocaleList.getEmptyLocaleList()
        context.getSystemService(LocaleManager::class.java).applicationLocales = locales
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
