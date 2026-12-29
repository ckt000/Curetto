package app.curetto.player.core.playback

/** Custom session command sent before a user-initiated track change. */
internal const val CMD_MARK_MANUAL_SELECTION =
    "app.curetto.player.playback.action.MARK_MANUAL_SELECTION"

/** Custom session command sent from notification or lock screen controls to cycle repeat mode. */
internal const val CMD_CYCLE_REPEAT_MODE =
    "app.curetto.player.playback.action.CYCLE_REPEAT_MODE"

/**
 * Boolean extra of [CMD_MARK_MANUAL_SELECTION]: the selection re-seeks the item that is already
 * current, so no media item transition follows and the armed session itself must be marked.
 */
internal const val ARG_MARK_CURRENT_SESSION =
    "app.curetto.player.playback.extra.MARK_CURRENT_SESSION"

/**
 * Optional string extra of [CMD_MARK_MANUAL_SELECTION]: the media ID the manual selection targets,
 * preventing an intervening natural transition from consuming the flag.
 */
internal const val ARG_EXPECTED_MEDIA_ID =
    "app.curetto.player.playback.extra.EXPECTED_MEDIA_ID"

/** Internal service action delivered by AlarmManager when a sleep countdown expires. */
internal const val ACTION_SLEEP_TIMER_EXPIRED =
    "app.curetto.player.playback.action.SLEEP_TIMER_EXPIRED"
