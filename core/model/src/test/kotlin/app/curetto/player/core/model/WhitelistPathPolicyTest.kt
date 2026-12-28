package app.curetto.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WhitelistPathPolicyTest {
    @Test
    fun normalizesValidPathsAndRejectsInvalidRootsAndDotSegments() {
        assertNull(WhitelistPathPolicy.normalize(""))
        assertNull(WhitelistPathPolicy.normalize("   "))
        assertNull(WhitelistPathPolicy.normalize("/"))
        assertNull(WhitelistPathPolicy.normalize("\\"))
        assertNull(WhitelistPathPolicy.normalize("///"))
        assertNull(WhitelistPathPolicy.normalize("primary:"))
        assertNull(WhitelistPathPolicy.normalize("primary:///"))
        assertNull(WhitelistPathPolicy.normalize("."))
        assertNull(WhitelistPathPolicy.normalize(".."))
        assertNull(WhitelistPathPolicy.normalize("Music/../sync"))
        assertNull(WhitelistPathPolicy.normalize("Music/./sync"))
        assertEquals("Music/sync/", WhitelistPathPolicy.normalize(" Music/sync/ "))
        assertEquals("Music/sync/", WhitelistPathPolicy.normalize("Music\\sync"))
        assertEquals("Music/sync/", WhitelistPathPolicy.normalize("primary:Music//sync"))
        assertEquals("Music/sync/Album/", WhitelistPathPolicy.normalize("Music/sync/Album"))
    }

    @Test
    fun normalizeListDeduplicatesDropsInvalidAndCapsCount() {
        val raw = listOf("/", "Music/sync", "Music\\sync\\", "primary:", "Podcasts/")
        assertEquals(listOf("Music/sync/", "Podcasts/"), WhitelistPathPolicy.normalizeList(raw))

        val many = (1..150).map { "Music/dir$it" }
        assertEquals(
            WhitelistPathPolicy.MAX_PATHS,
            WhitelistPathPolicy.normalizeList(many).size
        )
    }
}
