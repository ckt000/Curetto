package app.curetto.player.core.model

/**
 * Provides persisted SAF directory tree URIs keyed by normalized whitelist path so artwork and
 * sidecar lookups can read sibling files without depending on `:core:datastore`.
 */
interface SafTreeUriProvider {
    suspend fun getSafTreeUris(): Map<String, String>
}

/**
 * Write-capable extension of [SafTreeUriProvider] used by settings UI to bind and release
 * persistable SAF directory tree grants without depending on `:core:datastore`.
 */
interface SafTreeUriStore : SafTreeUriProvider {
    /** Persists a SAF directory tree URI bound to [whitelistPath]. */
    suspend fun putSafTreeUri(whitelistPath: String, treeUri: String)

    /** Removes the persisted SAF directory tree URI bound to [whitelistPath]. */
    suspend fun removeSafTreeUri(whitelistPath: String)

    /** Removes any persisted SAF tree URIs whose whitelist paths are not in [allowedPaths]. */
    suspend fun pruneSafTreeUris(allowedPaths: Set<String>)
}
