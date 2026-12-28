package app.curetto.player.core.scanner

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Public entry point for the device-migration check. Delegates to [LibraryScanner.scan], which
 * checks device identity under its scan mutex and automatically upgrades to a full scan when the
 * tracks table had to be cleared.
 */
@Singleton
class DeviceMigrationGuard @Inject constructor(private val scanner: LibraryScanner) {
    suspend fun ensureDeviceIdentityAndMigrate() {
        scanner.scan(forceFull = false)
    }
}
