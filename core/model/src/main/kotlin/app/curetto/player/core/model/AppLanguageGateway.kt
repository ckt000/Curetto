package app.curetto.player.core.model

interface AppLanguageGateway {
    /** Returns the app's per-app locale tag, or `null` when following the system/default locale. */
    fun currentLocaleTag(): String?
}
