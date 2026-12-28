package app.curetto.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JapaneseSortTextTest {
    @Test
    fun detectsKanjiAndConvertsHiraganaToKatakana() {
        assertTrue(JapaneseSortText.containsKanji("夜に駆ける"))
        assertFalse(JapaneseSortText.containsKanji("あいうえお"))
        assertEquals("アイウエオ", JapaneseSortText.hiraganaToKatakana("あいうえお"))
        assertEquals("ガ", JapaneseSortText.hiraganaToKatakana("が"))
        assertNull(JapaneseSortText.localSortKey("夜に駆ける"))
        assertEquals("アイウ", JapaneseSortText.localSortKey("あいう"))
    }

    @Test
    fun preservesKatakanaDakutenHalfWidthFoldingAndPrecomposedHangul() {
        assertEquals("ガッツ", JapaneseSortText.localSortKey("ガッツ"))
        assertEquals("ガッツ", JapaneseSortText.localSortKey("ｶﾞｯﾂ"))
        assertEquals("パピプペポ", JapaneseSortText.localSortKey("パピプペポ"))
        assertEquals("사랑", JapaneseSortText.localSortKey("사랑"))
        assertEquals("cafe ガッツ", JapaneseSortText.localSortKey("Café ｶﾞｯﾂ"))
        assertTrue(JapaneseSortText.containsKatakana("ガッツ"))
        assertTrue(JapaneseSortText.containsKatakana("ｶﾞｯﾂ"))
        assertTrue(JapaneseSortText.containsHangul("사랑"))
        assertEquals("abcガ", JapaneseSortText.normalizeReadingKey("ＡＢＣｶﾞ"))
        assertEquals("ヨルニカケル", JapaneseSortText.normalizeReadingKey("よるにかける"))
    }

    @Test
    fun mapsSortKeysToExpectedSectionsAndCategories() {
        assertEquals("A", JapaneseSortText.sectionKey("apple"))
        assertEquals("あ", JapaneseSortText.sectionKey("アリス"))
        assertEquals("あ", JapaneseSortText.sectionKey("ヴァイオリン"))
        assertEquals("か", JapaneseSortText.sectionKey("ガール"))
        assertEquals("か", JapaneseSortText.sectionKey("ヵ"))
        assertEquals("か", JapaneseSortText.sectionKey("ヶ"))
        assertEquals("は", JapaneseSortText.sectionKey("バラード"))
        assertEquals("は", JapaneseSortText.sectionKey("パンダ"))
        assertEquals("わ", JapaneseSortText.sectionKey("ヰ"))
        assertEquals("わ", JapaneseSortText.sectionKey("ヱ"))
        assertEquals(JapaneseSortText.SECTION_KANJI, JapaneseSortText.sectionKey(null))
        assertEquals(JapaneseSortText.SECTION_KANJI, JapaneseSortText.sectionKey("漢字"))
        assertEquals(JapaneseSortText.SECTION_KANJI, JapaneseSortText.sectionKey("𠮷野"))
        assertEquals(JapaneseSortText.SECTION_OTHER, JapaneseSortText.sectionKey(""))
        assertEquals(JapaneseSortText.SECTION_OTHER, JapaneseSortText.sectionKey("   "))
        assertEquals(JapaneseSortText.SECTION_OTHER, JapaneseSortText.sectionKey("123"))
        assertTrue(
            JapaneseSortText.sortCategory("apple") < JapaneseSortText.sortCategory("あいう")
        )
        assertTrue(
            JapaneseSortText.sortCategory("あいう") < JapaneseSortText.sortCategory(null)
        )
        assertTrue(
            JapaneseSortText.sortCategory(null) < JapaneseSortText.sortCategory("123")
        )
        assertEquals(JapaneseSortText.CATEGORY_OTHER, JapaneseSortText.sortCategory(""))
    }

    @Test
    fun canonicalSortKeysAlignMixedScriptArtistsAndBaseKanaOrdering() {
        val mixedKanjiArtist = JapaneseSortText.canonicalArtistSortKey(
            artistSortKey = null,
            firstArtist = "ずっと真夜中でいいのに。"
        )
        assertEquals(JapaneseSortText.CATEGORY_KANJI, mixedKanjiArtist.category)
        assertEquals(JapaneseSortText.SECTION_KANJI, mixedKanjiArtist.sectionKey)

        val missingArtist = JapaneseSortText.canonicalArtistSortKey(
            artistSortKey = null,
            firstArtist = ""
        )
        assertEquals(JapaneseSortText.CATEGORY_OTHER, missingArtist.category)
        assertEquals(JapaneseSortText.SECTION_OTHER, missingArtist.sectionKey)

        val ka = JapaneseSortText.buildOrderKey("カ")
        val ga = JapaneseSortText.buildOrderKey("ガ")
        val ki = JapaneseSortText.buildOrderKey("キ")
        assertTrue(ka < ga)
        assertTrue(ga < ki)

        val u = JapaneseSortText.buildOrderKey("ウ")
        val vu = JapaneseSortText.buildOrderKey("ヴ")
        val e = JapaneseSortText.buildOrderKey("エ")
        assertTrue(u < vu)
        assertTrue(vu < e)
    }

    @Test
    fun hangulGroupsAfterKanaAndBeforeKanjiFallback() {
        assertFalse(JapaneseSortText.containsKanji("사랑"))
        assertNotNull(JapaneseSortText.localSortKey("사랑"))
        assertEquals(JapaneseSortText.SECTION_HANGUL, JapaneseSortText.sectionKey("사랑"))
        assertTrue(
            JapaneseSortText.sortCategory("あいう") <
                JapaneseSortText.sortCategory("사랑")
        )
        assertTrue(
            JapaneseSortText.sortCategory("사랑") <
                JapaneseSortText.sortCategory(null)
        )
    }
}
