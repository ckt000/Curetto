package app.curetto.player.core.datastore

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf

/**
 * Marker keys written by a store's `ReplaceFileCorruptionHandler`.
 *
 * A corruption handler that repairs to `emptyPreferences()` cannot be told apart from a fresh
 * install or from a legitimately absent key, and both stores have a caller that treats "absent" as
 * "the library may be rebuilt from nothing". The marker keeps the two states distinguishable: it
 * exists only in a file this device has repaired, and a file that never existed has neither the
 * marker nor any other key.
 *
 * The two stores are separate files, so the keys deliberately carry different names.
 */
internal val USER_PREFERENCES_REPAIRED =
    booleanPreferencesKey("user_preferences_corruption_repaired")

internal val LOCAL_DEVICE_STATE_REPAIRED =
    booleanPreferencesKey("local_device_state_corruption_repaired")

/**
 * The preference set a corruption handler writes in place of an unreadable file: the repair marker
 * alone, never empty preferences.
 */
internal fun repairedPreferences(marker: Preferences.Key<Boolean>): Preferences =
    mutablePreferencesOf(marker to true)
