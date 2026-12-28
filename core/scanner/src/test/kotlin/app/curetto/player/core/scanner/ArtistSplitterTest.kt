package app.curetto.player.core.scanner

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistSplitterTest {
    @Test
    fun splitsAtTopLevelSeparators() {
        assertEquals(listOf("A", "B", "C"), ArtistSplitter.split("A, B, C"))
        assertEquals(listOf("A", "B"), ArtistSplitter.split("A、B"))
        assertEquals(listOf("A", "B"), ArtistSplitter.split("A; B"))
        assertEquals(listOf("A", "B"), ArtistSplitter.split("A；B"))
        assertEquals(listOf("A", "B"), ArtistSplitter.split("A / B"))
    }

    @Test
    fun protectsUnspacedSlashInsideNames() {
        assertEquals(listOf("AC/DC"), ArtistSplitter.split("AC/DC"))
        assertEquals(listOf("K/DA"), ArtistSplitter.split("K/DA"))
        assertEquals(listOf("22/7"), ArtistSplitter.split("22/7"))
        assertEquals(listOf("A", "B"), ArtistSplitter.split("A / B"))
    }

    @Test
    fun splitsCjkNamesJoinedByUnspacedSlash() {
        assertEquals(listOf("米津玄師", "DAOKO"), ArtistSplitter.split("米津玄師/DAOKO"))
        assertEquals(listOf("花譜", "裏命"), ArtistSplitter.split("花譜/裏命"))
        assertEquals(listOf("米津玄師", "DAOKO"), ArtistSplitter.split("米津玄師／DAOKO"))
        assertEquals(listOf("AC/DC"), ArtistSplitter.split("AC/DC"))
    }

    @Test
    fun protectsSlashGroupNames() {
        assertEquals(listOf("22/7"), ArtistSplitter.split("22/7"))
        assertEquals(listOf("22／7"), ArtistSplitter.split("22／7"))
        assertEquals(listOf("Aqours", "22/7"), ArtistSplitter.split("Aqours, 22/7"))
        assertEquals(listOf("22/7"), ArtistSplitter.split("22/7"))
    }

    @Test
    fun protectsBracketedMemberLists() {
        assertEquals(
            listOf("QU4RTZ (相良茉優、鬼頭明里)"),
            ArtistSplitter.split("QU4RTZ (相良茉優、鬼頭明里)")
        )
        assertEquals(
            listOf("A (feat. B)", "C"),
            ArtistSplitter.split("A (feat. B), C")
        )
        assertEquals(
            listOf("A (B, C)", "D"),
            ArtistSplitter.split("A (B, C) / D")
        )
        assertEquals(
            listOf("スリーズブーケ（花帆、梢）"),
            ArtistSplitter.split("スリーズブーケ（花帆、梢）")
        )
    }

    @Test
    fun protectsKnownMiddleDotGroups() {
        assertEquals(listOf("Aqours・虹ヶ咲"), ArtistSplitter.split("Aqours・虹ヶ咲"))
        assertEquals(listOf("米津玄師", "DAOKO"), ArtistSplitter.split("米津玄師・DAOKO"))
        assertEquals(listOf("A", "B", "C"), ArtistSplitter.split("A・B・C"))
    }

    @Test
    fun splitsCollaborationsInvolvingProtectedGroupNames() {
        assertEquals(listOf("Aqours", "Liella!"), ArtistSplitter.split("Aqours / Liella!"))
        assertEquals(listOf("Aqours", "米津玄師"), ArtistSplitter.split("Aqours / 米津玄師"))
        assertEquals(
            listOf("Aqours (伊波杏樹・逢田梨香子)", "Liella!"),
            ArtistSplitter.split("Aqours (伊波杏樹・逢田梨香子) / Liella!")
        )
    }

    @Test
    fun trimsDeduplicatesAndHandlesBlank() {
        assertEquals(listOf("A", "B"), ArtistSplitter.split("  A , A , B  "))
        assertEquals(emptyList<String>(), ArtistSplitter.split("   "))
        assertEquals(emptyList<String>(), ArtistSplitter.split(null))
        assertEquals(listOf("YOASOBI"), ArtistSplitter.split("YOASOBI"))
    }
}
