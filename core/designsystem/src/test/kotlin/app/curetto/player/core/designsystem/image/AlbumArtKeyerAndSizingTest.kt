package app.curetto.player.core.designsystem.image

import coil3.size.Scale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlbumArtKeyerAndSizingTest {
    @Test
    fun fitWithinRespectsScaleFillAndCapsLongestEdge() {
        val target = AudioArtworkFetcher.TargetSize(width = 500, height = 500)
        assertEquals(
            1000 to 500,
            AudioArtworkFetcher.fitWithin(2000, 1000, target, Scale.FILL)
        )
        assertEquals(
            500 to 250,
            AudioArtworkFetcher.fitWithin(2000, 1000, target, Scale.FIT)
        )
        assertEquals(
            1024 to 256,
            AudioArtworkFetcher.fitWithin(4000, 1000, target, Scale.FILL)
        )
        assertNull(AudioArtworkFetcher.fitWithin(400, 300, target, Scale.FILL))
    }

    @Test
    fun fitWithinFallsBackToFitWhenOneDimensionIsUnconstrained() {
        val widthOnly = AudioArtworkFetcher.TargetSize(width = 400, height = null)
        assertEquals(
            400 to 200,
            AudioArtworkFetcher.fitWithin(2000, 1000, widthOnly, Scale.FILL)
        )
    }

    @Test
    fun albumArtCacheKeyIncludesFallbackUriAndEscapesDelimiters() {
        val first = AudioArtwork(contentUri = "a|b", fallbackContentUri = "c")
        val second = AudioArtwork(contentUri = "a", fallbackContentUri = "b|c")
        val third = AudioArtwork(contentUri = "a", fallbackContentUri = "other")
        assertNotEquals(albumArtCacheKey(first), albumArtCacheKey(second))
        assertNotEquals(albumArtCacheKey(second), albumArtCacheKey(third))
        assertEquals("curetto_uri:a\\|b|c", albumArtCacheKey(first))
        assertEquals(
            "curetto_track:alb\\|1|u\\|1|f\\\\1",
            albumArtCacheKey(
                AudioArtwork(
                    albumKey = "alb|1",
                    contentUri = "u|1",
                    fallbackContentUri = "f\\1",
                    trackScoped = true
                )
            )
        )
        assertNull(albumArtCacheKey(AudioArtwork()))
        assertNull(albumArtCacheKey(AudioArtwork(trackScoped = true)))
    }
}
