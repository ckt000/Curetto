package app.curetto.player.core.designsystem.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkSeedCacheKeyTest {
    @Test
    fun buildsExpectedSeedKeyFormat() {
        val artwork = AudioArtwork(
            contentUri = "content://media/audio/1",
            albumKey = "album-1",
            fallbackContentUri = "content://cover/1"
        )
        assertEquals(
            "curetto_seed:112|album-1|content://media/audio/1|content://cover/1",
            artworkSeedCacheKey(artwork)
        )
    }

    @Test
    fun separatesAlbumMatesWithDifferentTrackUrisEvenWhenTrackScopedIsFalse() {
        val first = AudioArtwork(
            contentUri = "content://media/audio/1",
            albumKey = "album-1"
        )
        val second = AudioArtwork(
            contentUri = "content://media/audio/2",
            albumKey = "album-1"
        )
        assertFalse(first.trackScoped)
        assertFalse(second.trackScoped)
        assertNotEquals(artworkSeedCacheKey(first), artworkSeedCacheKey(second))

        val otherFallback = first.copy(fallbackContentUri = "content://cover/other")
        assertNotEquals(artworkSeedCacheKey(first), artworkSeedCacheKey(otherFallback))
    }

    @Test
    fun trackScopedFlagDoesNotChangeSeedKeyForSameTrackIdentity() {
        val base = AudioArtwork(
            contentUri = "content://media/audio/1",
            albumKey = "album-1",
            fallbackContentUri = "content://cover/1",
            trackScoped = false
        )
        assertEquals(artworkSeedCacheKey(base), artworkSeedCacheKey(base.copy(trackScoped = true)))
    }

    @Test
    fun neverCollidesWithListCacheNamespaces() {
        val artworks = listOf(
            AudioArtwork(contentUri = "content://media/audio/1", albumKey = "album-1"),
            AudioArtwork(contentUri = "content://media/audio/1", albumKey = ""),
            AudioArtwork(
                contentUri = null,
                fallbackContentUri = "content://cover/1",
                albumKey = ""
            ),
            AudioArtwork()
        )
        artworks.forEach { artwork ->
            val seedKey = artworkSeedCacheKey(artwork)
            assertTrue(seedKey.startsWith("curetto_seed:112|"))
            assertFalse(seedKey.startsWith("curetto_album:"))
            assertFalse(seedKey.startsWith("curetto_track:"))
            assertFalse(seedKey.startsWith("curetto_uri:"))
            assertNotEquals("curetto_album:album-1", seedKey)
            assertNotEquals("curetto_album:${artwork.albumKey}", seedKey)
            assertNotEquals("curetto_track:${artwork.albumKey}|${artwork.contentUri}|", seedKey)
        }
    }

    @Test
    fun handlesNullAndWhitespaceFieldsSafely() {
        assertEquals("curetto_seed:112|||", artworkSeedCacheKey(AudioArtwork()))
        assertEquals(
            "curetto_seed:112|||content://cover/1",
            artworkSeedCacheKey(AudioArtwork(fallbackContentUri = "content://cover/1"))
        )
        assertEquals(
            artworkSeedCacheKey(AudioArtwork(albumKey = "album-1", contentUri = "uri")),
            artworkSeedCacheKey(AudioArtwork(albumKey = "  album-1  ", contentUri = " uri "))
        )
    }
}
