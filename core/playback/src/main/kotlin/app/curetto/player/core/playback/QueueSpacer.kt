package app.curetto.player.core.playback

import app.curetto.player.core.model.TrackSummary
import kotlin.random.Random

/**
 * Lightly rearranges an ordered queue so tracks by the same primary artist or album do not cluster
 * back-to-back, while staying close to the input ranking via bounded lookahead.
 */
object QueueSpacer {
    const val DEFAULT_ARTIST_WINDOW = 2
    const val DEFAULT_ALBUM_WINDOW = 3
    private const val DEFAULT_LOOKAHEAD = 16

    fun space(
        tracks: List<TrackSummary>,
        anchorTracks: List<TrackSummary> = emptyList(),
        artistWindow: Int = DEFAULT_ARTIST_WINDOW,
        albumWindow: Int = DEFAULT_ALBUM_WINDOW,
        lookahead: Int = DEFAULT_LOOKAHEAD
    ): List<TrackSummary> {
        if (tracks.size <= 1) return tracks
        val removed = BooleanArray(tracks.size)
        var start = 0
        var remainingCount = tracks.size
        val result = ArrayList<TrackSummary>(tracks.size)
        val recentArtists = ArrayDeque<String>()
        val recentAlbums = ArrayDeque<String>()

        fun record(track: TrackSummary) {
            val artist = primaryArtistKey(track)
            if (artist != null && artistWindow > 0) {
                recentArtists.addLast(artist)
                while (recentArtists.size > artistWindow) recentArtists.removeFirst()
            }
            val album = albumKeyOrNull(track)
            if (album != null && albumWindow > 0) {
                recentAlbums.addLast(album)
                while (recentAlbums.size > albumWindow) recentAlbums.removeFirst()
            }
        }

        anchorTracks.forEach(::record)

        while (remainingCount > 0) {
            var bestIndex = -1
            var artistOnlyFallback = -1
            var scanned = 0
            var i = start
            while (i < tracks.size && scanned < lookahead) {
                if (!removed[i]) {
                    scanned++
                    val candidate = tracks[i]
                    val artist = primaryArtistKey(candidate)
                    val album = albumKeyOrNull(candidate)
                    val conflictsArtist = artist != null && artist in recentArtists
                    val conflictsAlbum = album != null && album in recentAlbums

                    if (!conflictsArtist && !conflictsAlbum) {
                        bestIndex = i
                        break
                    }
                    if (!conflictsArtist && artistOnlyFallback < 0) {
                        artistOnlyFallback = i
                    }
                }
                i++
            }

            val chosenIndex = when {
                bestIndex >= 0 -> bestIndex
                artistOnlyFallback >= 0 -> artistOnlyFallback
                else -> start
            }
            val chosen = tracks[chosenIndex]
            removed[chosenIndex] = true
            remainingCount--
            result += chosen
            record(chosen)
            while (start < tracks.size && removed[start]) start++
        }
        return result
    }

    /**
     * Shuffles [tracks] while moving tracks whose fingerprint or semantic key is in the recent set
     * to the tail, then applies artist/album spacing.
     */
    fun shuffleWithRecentDeprioritization(
        tracks: List<TrackSummary>,
        recentFingerprints: Set<String>,
        recentSemanticKeys: Set<String> = emptySet(),
        anchorTracks: List<TrackSummary> = emptyList(),
        random: Random = Random.Default
    ): List<TrackSummary> {
        if (tracks.size <= 1) return tracks
        val (recent, fresh) = tracks.partition { track ->
            (track.trackFingerprint.isNotBlank() && track.trackFingerprint in recentFingerprints) ||
                (track.semanticKey.isNotBlank() && track.semanticKey in recentSemanticKeys)
        }
        val combined = fresh.shuffled(random) + recent.shuffled(random)
        return space(combined, anchorTracks = anchorTracks)
    }

    private fun primaryArtistKey(track: TrackSummary): String? {
        val raw = track.albumArtists.firstOrNull { it.isNotBlank() }
            ?: track.artists.firstOrNull { it.isNotBlank() }
            ?: return null
        return raw.trim().lowercase()
    }

    private fun albumKeyOrNull(track: TrackSummary): String? =
        track.albumKey.trim().lowercase().takeIf { it.isNotEmpty() }
}
