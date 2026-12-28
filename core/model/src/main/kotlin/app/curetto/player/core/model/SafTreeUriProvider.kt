package app.curetto.player.core.model

/**
 * Provides persisted SAF directory tree URIs keyed by normalized whitelist path so artwork and
 * sidecar lookups can read sibling files without depending on `:core:datastore`.
 */
interface SafTreeUriProvider {
    suspend fun getSafTreeUris(): Map<String, String>
}
