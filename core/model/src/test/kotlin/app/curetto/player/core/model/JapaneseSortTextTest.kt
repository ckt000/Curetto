package app.curetto.player.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JapaneseSortTextTest {
    @Test
    fun detectsKanjiAndConvertsKanaScripts() {
        assertTrue(JapaneseSortText.containsKanji("夜に駆ける"))
        assertFalse(JapaneseSortText.containsKanji("あいうえお"))
        assertEquals("アイウエオ", JapaneseSortText.hiraganaToKatakana("あいうえお"))
        assertEquals("ガ", JapaneseSortText.hiraganaToKatakana("が"))
        assertEquals("あいうえお", JapaneseSortText.katakanaToHiragana("アイウエオ"))
        assertEquals("が", JapaneseSortText.katakanaToHiragana("ガ"))
        assertEquals("ゔ", JapaneseSortText.katakanaToHiragana("ヴ"))
        assertEquals("らーめん", JapaneseSortText.katakanaToHiragana("ラーメン"))
        assertEquals("がっつ", JapaneseSortText.foldForKanaSearch("ｶﾞｯﾂ"))
        assertTrue(JapaneseSortText.containsKanaInsensitive("プリキュア", "ぷりきゅあ"))
        assertTrue(JapaneseSortText.containsKanaInsensitive("名探偵プリキュア", "名探偵プリキュア"))
        assertFalse(JapaneseSortText.containsKanaInsensitive("プリキュア", ""))
        assertNull(JapaneseSortText.localSortKey("夜に駆ける"))
        assertEquals("あいう", JapaneseSortText.localSortKey("あいう"))
    }

    @Test
    fun preservesHiraganaDakutenHalfWidthFoldingAndPrecomposedHangul() {
        assertEquals("がっつ", JapaneseSortText.localSortKey("ガッツ"))
        assertEquals("がっつ", JapaneseSortText.localSortKey("ｶﾞｯﾂ"))
        assertEquals("ぱぴぷぺぽ", JapaneseSortText.localSortKey("パピプペポ"))
        assertEquals("사랑", JapaneseSortText.localSortKey("사랑"))
        assertEquals("cafe がっつ", JapaneseSortText.localSortKey("Café ｶﾞｯﾂ"))
        assertTrue(JapaneseSortText.containsKatakana("ガッツ"))
        assertTrue(JapaneseSortText.containsKatakana("ｶﾞｯﾂ"))
        assertTrue(JapaneseSortText.containsHangul("사랑"))
        assertEquals("abcが", JapaneseSortText.normalizeReadingKey("ＡＢＣｶﾞ"))
        assertEquals("よるにかける", JapaneseSortText.normalizeReadingKey("よるにかける"))
        assertEquals("よるにかける", JapaneseSortText.normalizeReadingKey("ヨルニカケル"))
    }

    @Test
    fun mapsSortKeysToExpectedSectionsAndCategories() {
        assertEquals("A", JapaneseSortText.sectionKey("apple"))
        assertEquals("あ", JapaneseSortText.sectionKey("アリス"))
        assertEquals("あ", JapaneseSortText.sectionKey("ヴァイオリン"))
        assertEquals("あ", JapaneseSortText.sectionKey("ゔぁいおりん"))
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

        val hiraU = JapaneseSortText.buildOrderKey("う")
        val hiraVu = JapaneseSortText.buildOrderKey("ゔ")
        val hiraE = JapaneseSortText.buildOrderKey("え")
        assertTrue(hiraU < hiraVu)
        assertTrue(hiraVu < hiraE)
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
