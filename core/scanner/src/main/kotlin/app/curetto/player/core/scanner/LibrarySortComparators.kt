package app.curetto.player.core.scanner

import app.curetto.player.core.model.AlbumSortField
import app.curetto.player.core.model.AlbumSummary
import app.curetto.player.core.model.ArtistSortField
import app.curetto.player.core.model.ArtistSummary
import app.curetto.player.core.model.PlaylistSortField
import app.curetto.player.core.model.PlaylistSummary
import app.curetto.player.core.model.SortDirection
import app.curetto.player.core.model.TrackSortField
import app.curetto.player.core.model.TrackSummary

/**
 * Pure comparators shared by the library repository and its JVM unit tests.
 *
 * Only the primary sort dimension follows [SortDirection]; secondary dimensions always keep
 * their natural ascending order so a descending date-added list still shows a batch of tracks
 * in album, disc and track order.
 */
object LibrarySortComparators {
    fun compareTracks(
        left: TrackSummary,
        right: TrackSummary,
        field: TrackSortField,
        direction: SortDirection
    ): Int = when (field) {
        TrackSortField.TITLE -> {
            val primary = applyDirection(
                SortKeyGenerator.compareTrackTitles(left, right),
                direction
            )
            if (primary != 0) primary else left.fileId.compareTo(right.fileId)
        }
        TrackSortField.ARTIST -> compareTracksByArtist(left, right, direction)
        TrackSortField.ALBUM -> compareTracksByAlbum(left, right, direction)
        TrackSortField.DATE_ADDED -> {
            val primary = applyDirection(
                left.dateAddedMs.compareTo(right.dateAddedMs),
                direction
            )
            if (primary != 0) primary else SortKeyGenerator.compareTracks(left, right)
        }
        TrackSortField.DURATION -> {
            val primary = applyDirection(
                left.durationMs.compareTo(right.durationMs),
                direction
            )
            if (primary != 0) primary else SortKeyGenerator.compareTracks(left, right)
        }
    }

    fun compareAlbums(
        left: AlbumSummary,
        right: AlbumSummary,
        field: AlbumSortField,
        direction: SortDirection
    ): Int = when (field) {
        AlbumSortField.TITLE -> applyDirection(
            SortKeyGenerator.compareLabels(
                left.albumName,
                SortKeyGenerator.localSortKey(left.albumName),
                right.albumName,
                SortKeyGenerator.localSortKey(right.albumName)
            ),
            direction
        )
        AlbumSortField.ARTIST -> {
            val primary = applyDirection(
                SortKeyGenerator.compareLabels(
                    left.displayArtist,
                    SortKeyGenerator.localSortKey(left.displayArtist),
                    right.displayArtist,
                    SortKeyGenerator.localSortKey(right.displayArtist)
                ),
                direction
            )
            if (primary != 0) primary else compareAlbumNames(left, right)
        }
        AlbumSortField.YEAR -> compareAlbumYears(left, right, direction)
        AlbumSortField.TRACK_COUNT -> {
            val primary = applyDirection(
                left.trackCount.compareTo(right.trackCount),
                direction
            )
            if (primary != 0) primary else compareAlbumNames(left, right)
        }
    }

    fun compareArtists(
        left: ArtistSummary,
        right: ArtistSummary,
        field: ArtistSortField,
        direction: SortDirection
    ): Int = when (field) {
        ArtistSortField.NAME -> applyDirection(compareArtistNames(left, right), direction)
        ArtistSortField.TRACK_COUNT -> {
            val primary = applyDirection(
                left.trackCount.compareTo(right.trackCount),
                direction
            )
            if (primary != 0) primary else compareArtistNames(left, right)
        }
        ArtistSortField.ALBUM_COUNT -> {
            val primary = applyDirection(
                left.albumCount.compareTo(right.albumCount),
                direction
            )
            if (primary != 0) primary else compareArtistNames(left, right)
        }
    }

    fun comparePlaylists(
        left: PlaylistSummary,
        right: PlaylistSummary,
        field: PlaylistSortField,
        direction: SortDirection
    ): Int = when (field) {
        PlaylistSortField.NAME -> applyDirection(comparePlaylistNames(left, right), direction)
        PlaylistSortField.UPDATED_AT -> {
            val primary = applyDirection(
                left.updatedAtMs.compareTo(right.updatedAtMs),
                direction
            )
            if (primary != 0) primary else comparePlaylistNames(left, right)
        }
        PlaylistSortField.TRACK_COUNT -> {
            val primary = applyDirection(
                left.trackCount.compareTo(right.trackCount),
                direction
            )
            if (primary != 0) primary else comparePlaylistNames(left, right)
        }
    }

    private fun compareTracksByArtist(
        left: TrackSummary,
        right: TrackSummary,
        direction: SortDirection
    ): Int {
        val primary = applyDirection(
            SortKeyGenerator.compareLabels(
                primaryArtistLabel(left),
                primaryArtistSortKey(left),
                primaryArtistLabel(right),
                primaryArtistSortKey(right)
            ),
            direction
        )
        if (primary != 0) return primary
        val byAlbum = compareTrackAlbumNames(left, right)
        if (byAlbum != 0) return byAlbum
        val byDisc = (left.discNumber ?: Int.MAX_VALUE)
            .compareTo(right.discNumber ?: Int.MAX_VALUE)
        if (byDisc != 0) return byDisc
        val byTrack = (left.trackNumber ?: Int.MAX_VALUE)
            .compareTo(right.trackNumber ?: Int.MAX_VALUE)
        if (byTrack != 0) return byTrack
        return SortKeyGenerator.compareTracks(left, right)
    }

    private fun compareTracksByAlbum(
        left: TrackSummary,
        right: TrackSummary,
        direction: SortDirection
    ): Int {
        val primary = applyDirection(
            SortKeyGenerator.compareLabels(
                left.albumName,
                SortKeyGenerator.localSortKey(left.albumName),
                right.albumName,
                SortKeyGenerator.localSortKey(right.albumName)
            ),
            direction
        )
        if (primary != 0) return primary
        val byDisc = (left.discNumber ?: Int.MAX_VALUE)
            .compareTo(right.discNumber ?: Int.MAX_VALUE)
        if (byDisc != 0) return byDisc
        val byTrack = (left.trackNumber ?: Int.MAX_VALUE)
            .compareTo(right.trackNumber ?: Int.MAX_VALUE)
        if (byTrack != 0) return byTrack
        return SortKeyGenerator.compareTracks(left, right)
    }

    private fun compareAlbumYears(
        left: AlbumSummary,
        right: AlbumSummary,
        direction: SortDirection
    ): Int {
        val leftYear = left.year
        val rightYear = right.year
        if (leftYear == null && rightYear == null) {
            return compareAlbumNames(left, right)
        }
        if (leftYear == null) return 1
        if (rightYear == null) return -1
        val primary = applyDirection(leftYear.compareTo(rightYear), direction)
        return if (primary != 0) primary else compareAlbumNames(left, right)
    }

    private fun compareAlbumNames(left: AlbumSummary, right: AlbumSummary): Int =
        SortKeyGenerator.compareLabels(
            left.albumName,
            SortKeyGenerator.localSortKey(left.albumName),
            right.albumName,
            SortKeyGenerator.localSortKey(right.albumName)
        )

    private fun compareTrackAlbumNames(left: TrackSummary, right: TrackSummary): Int =
        SortKeyGenerator.compareLabels(
            left.albumName,
            SortKeyGenerator.localSortKey(left.albumName),
            right.albumName,
            SortKeyGenerator.localSortKey(right.albumName)
        )

    private fun compareArtistNames(left: ArtistSummary, right: ArtistSummary): Int =
        SortKeyGenerator.compareLabels(left.name, left.sortKey, right.name, right.sortKey)

    private fun comparePlaylistNames(left: PlaylistSummary, right: PlaylistSummary): Int =
        SortKeyGenerator.compareLabels(
            left.name,
            SortKeyGenerator.localSortKey(left.name),
            right.name,
            SortKeyGenerator.localSortKey(right.name)
        )

    private fun primaryArtistLabel(track: TrackSummary): String =
        track.artists.firstOrNull().orEmpty()

    private fun primaryArtistSortKey(track: TrackSummary): String? {
        track.artistSortKey?.takeIf { it.isNotBlank() }?.let { return it }
        return SortKeyGenerator.localSortKey(primaryArtistLabel(track))
    }

    private fun applyDirection(comparison: Int, direction: SortDirection): Int =
        if (direction == SortDirection.DESCENDING) -comparison else comparison
}
