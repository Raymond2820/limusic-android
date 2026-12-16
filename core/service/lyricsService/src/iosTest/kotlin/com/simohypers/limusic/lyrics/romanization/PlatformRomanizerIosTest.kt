package com.simohypers.limusic.lyrics.romanization

import kotlin.test.Test
import kotlin.test.assertEquals

// Runs Apple's tokenizer in the simulator. Its readings are its own (明日 is "asu", 何 is "nan"),
// so a few lines differ from JapaneseReadingTest's kuromoji ones; the word rule is the same.
class PlatformRomanizerIosTest {
    @Test
    fun japaneseBreaksWordsAndReadsParticles() {
        listOf(
            "夢ならばどれほどよかったでしょう" to "yume nara ba dore hodo yokatta deshou",
            "君の名は" to "kimi no na wa",
            "未だにあなたのことを夢にみる" to "imada ni anata no koto o yume ni miru",
            "一人で歩いた道" to "hitori de aruita michi",
            "言えずに隠してた" to "iezu ni kakushiteta",
            "明日へ" to "asu e",
            "風が吹いてひらり" to "kaze ga fuite hirari",
            "悪戯に朝を遠ざける" to "itazura ni asa o toozakeru",
            "何してる?" to "nan shiteru?",
            "足りない、足りない" to "tarinai, tarinai",
            "読んだ" to "yonda",
            "夢だ" to "yume da",
            "飛んでいく" to "tonde iku",
            "ちょっと待って" to "chotto matte",
            "食べました" to "tabemashita",
            // KanaRomanizer (shared with Android) writes ん before a vowel as plain "n".
            "原因" to "genin",
        ).forEach { (ja, want) -> assertEquals(want, PlatformRomanizer.japanese(ja), ja) }
    }

    @Test
    fun japaneseKeepsLatinAndPunctuation() {
        assertEquals("Baby aishiteru", PlatformRomanizer.japanese("Baby愛してる"))
        assertEquals("boku wa, kimi o", PlatformRomanizer.japanese("僕は、君を"))
        assertEquals("sayonara kimi e", PlatformRomanizer.japanese("さよなら 君へ"))
        assertEquals("「kimi」 to boku", PlatformRomanizer.japanese("「君」と僕"))
    }

    @Test
    fun chineseReadsWordsInContext() {
        listOf(
            "我们一起走" to "wǒmen yīqǐ zǒu",
            // Traditional: read through Hant-Hans, which the zh-Hans analyzer understands.
            "我們一起走" to "wǒmen yīqǐ zǒu",
            "银行很重要" to "yínháng hěn zhòngyào",
            "銀行很重要" to "yínháng hěn zhòngyào",
            "你好，世界！" to "nǐhǎo, shìjiè!",
            "一个人的旅行" to "yī gè rén de lǚxíng",
            "我爱你 (live)" to "wǒ ài nǐ (live)",
            "Hello 你好" to "Hello nǐhǎo",
        ).forEach { (zh, want) -> assertEquals(want, PlatformRomanizer.chinese(zh), zh) }
    }
}
