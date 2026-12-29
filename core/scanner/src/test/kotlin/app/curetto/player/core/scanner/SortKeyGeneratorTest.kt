package app.curetto.player.core.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SortKeyGeneratorTest {
    @Test
    fun embeddedTitleSortIsNormalized() {
        assertEquals(
            "yoru ni kakeru",
            SortKeyGenerator.generate("夜に駆ける", "  Yoru ni Kakeru  ")
        )
    }

    @Test
    fun storedTitleSortKeyWinsOverEmbeddedTag() {
        assertEquals(
            "なみだじゃない",
            SortKeyGenerator.generate("涙×", "Embedded Sort", "なみだじゃない")
        )
    }

    @Test
    fun kanjiTitleWithoutExplicitKeyStaysNullForBridge() {
        assertNull(SortKeyGenerator.generate("夜に駆ける", null))
        assertNull(SortKeyGenerator.generate("夜に駆ける", "   "))
        assertTrue(SortKeyGenerator.containsKanji("夜に駆ける"))
    }

    @Test
    fun kanaTitlesNormalizeToFullWidthHiragana() {
        assertEquals("あいうえお", SortKeyGenerator.generate("アイウエオ", null))
        assertEquals("あいうえお", SortKeyGenerator.generate("あいうえお", null))
        assertEquals("かたかな", SortKeyGenerator.generate("カタカナ", null))
        assertEquals("が", SortKeyGenerator.generate("ガ", null))
        assertEquals("が", SortKeyGenerator.generate("が", null))
    }

    @Test
    fun latinTitlesNormalizeCaseWhitespaceAndAccents() {
        assertEquals("hello world", SortKeyGenerator.generate("  Hello   WORLD ", null))
        assertEquals("cafe", SortKeyGenerator.generate("café", null))
        assertEquals("abc123", SortKeyGenerator.generate("ＡＢＣ１２３", null))
        assertEquals("hello world", SortKeyGenerator.fallbackSortKey("  Hello   WORLD "))
        assertEquals("cafe", SortKeyGenerator.fallbackSortKey("café"))
        assertEquals("abc123", SortKeyGenerator.fallbackSortKey("ＡＢＣ１２３"))
        assertEquals("", SortKeyGenerator.normalize(""))
    }

    @Test
    fun artistSortKeyUsesTheSamePriorityChain() {
        assertEquals(
            "yoasobi",
            SortKeyGenerator.generateArtist("YOASOBI", "  YOASOBI  ")
        )
        assertEquals(
            "あいみょん",
            SortKeyGenerator.generateArtist("あいみょん", null, null)
        )
        assertNull(SortKeyGenerator.generateArtist("米津玄師", null))
        assertEquals(
            "みづき",
            SortKeyGenerator.generateArtist("米津玄師", null, "ミヅキ")
        )
    }

    @Test
    fun categoriesSortLatinThenKanaThenKanjiThenSymbols() {
        assertTrue(SortKeyGenerator.compareSortKeys("apple", "banana") < 0)
        assertTrue(SortKeyGenerator.compareSortKeys("banana", "あいう") < 0)
        assertTrue(SortKeyGenerator.compareSortKeys("あいう", null) < 0)
        assertTrue(SortKeyGenerator.compareSortKeys(null, "123") < 0)
        assertTrue(SortKeyGenerator.compareSortKeys(null, "") < 0)
        assertTrue(SortKeyGenerator.compareSortKeys("漢字", null) < 0)
        assertTrue(SortKeyGenerator.compareSortKeys(null, "漢字") > 0)
        assertEquals(0, SortKeyGenerator.compareSortKeys("", "   "))
        assertEquals(0, SortKeyGenerator.compareSortKeys(null, null))
    }

    @Test
    fun compareSortKeysSatisfiesStrictWeakOrderAcrossKanjiAndBlankKeys() {
        val keys = listOf(
            null,
            "",
            "   ",
            "漢字",
            "亜",
            "apple",
            "banana",
            "ア",
            "ガ",
            "キ",
            "사랑",
            "123"
        )
        // Build >= 40 elements so TimSort exercises merge and transitivity invariants.
        val expanded = buildList {
            repeat(4) { addAll(keys) }
        }
        val sorted = expanded.sortedWith(SortKeyGenerator::compareSortKeys)
        assertEquals(expanded.size, sorted.size)
        for (a in keys) {
            assertEquals(0, SortKeyGenerator.compareSortKeys(a, a))
            for (b in keys) {
                val ab = SortKeyGenerator.compareSortKeys(a, b)
                val ba = SortKeyGenerator.compareSortKeys(b, a)
                assertEquals(Integer.signum(ab), -Integer.signum(ba))
                for (c in keys) {
                    val bc = SortKeyGenerator.compareSortKeys(b, c)
                    val ac = SortKeyGenerator.compareSortKeys(a, c)
                    if (ab == 0 && bc == 0) assertEquals(0, ac)
                    if (ab < 0 && bc <= 0) assertTrue(ac < 0)
                    if (ab <= 0 && bc < 0) assertTrue(ac < 0)
                }
            }
        }
    }

    @Test
    fun effectiveSortKeyKeepsStoredKeyAndHonorsPinyinToggle() {
        assertEquals(
            "bridge-key",
            SortKeyGenerator.effectiveSortKey("bridge-key", "夜に駆ける", true)
        )
        assertNull(SortKeyGenerator.effectiveSortKey(null, "夜に駆ける", false))
        assertNull(SortKeyGenerator.effectiveSortKey(null, "あいうえお", true))
    }

    @Test
    fun generateFoldsExplicitKatakanaSortKeyToHiragana() {
        assertEquals(
            "よるにかける",
            SortKeyGenerator.generate("夜に駆ける", null, "ヨルニカケル")
        )
        assertEquals(
            "よねづけんし",
            SortKeyGenerator.generateArtist("米津玄師", "ヨネヅケンシ")
        )
    }

    @Test
    fun effectiveSortKeyReturnsNullForBlankTitle() {
        assertNull(SortKeyGenerator.effectiveSortKey(null, "   ", true))
    }
}
