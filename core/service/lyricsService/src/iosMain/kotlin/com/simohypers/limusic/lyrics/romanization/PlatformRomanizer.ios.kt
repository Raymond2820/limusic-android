package com.simohypers.limusic.lyrics.romanization

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreFoundation.CFLocaleRef
import platform.CoreFoundation.CFRangeMake
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFStringTokenizerAdvanceToNextToken
import platform.CoreFoundation.CFStringTokenizerCopyCurrentTokenAttribute
import platform.CoreFoundation.CFStringTokenizerCreate
import platform.CoreFoundation.CFStringTokenizerGetCurrentTokenRange
import platform.CoreFoundation.kCFStringTokenizerAttributeLatinTranscription
import platform.CoreFoundation.kCFStringTokenizerTokenNone
import platform.CoreFoundation.kCFStringTokenizerUnitWordBoundary
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSLocale
import platform.Foundation.NSString
import platform.Foundation.NSStringTransformLatinToHiragana
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.stringByApplyingTransform

/**
 * Japanese and Chinese romanization on iOS, with the system's own analyzer: `CFStringTokenizer`
 * splits the line into words and gives each one a Latin reading chosen from its context (一人 is
 * *hitori*, 银行 is *yínháng*). Nothing to download, nothing added to the app.
 *
 * The tokenizer has no parts of speech, so the word rule of the Android actual (kuromoji) is
 * approximated from the surfaces: particles は/へ/を read as said, and inflections stay on their stem.
 */
internal actual object PlatformRomanizer {
    actual fun japanese(line: String): String? = runCatching { japaneseReading(tokenize(line, "ja")) }.getOrNull()

    actual fun chinese(line: String): String? =
        runCatching {
            // The zh-Hans analyzer has no reading for many Traditional characters, and the zh-Hant one
            // none for many Simplified ones. Hant-Hans maps character for character, so read that.
            val simplified = line.ns().stringByApplyingTransform("Hant-Hans", false) ?: line
            chineseReading(tokenize(simplified, "zh-Hans"))
        }.getOrNull()

    /** A stretch of the line and the tokenizer's Latin reading of it (null for gaps and unknown words). */
    internal data class Piece(
        val surface: String,
        val latin: String?,
    )

    /** The whole line as pieces, gaps between tokens included, so nothing in it is lost. */
    @OptIn(ExperimentalForeignApi::class)
    private fun tokenize(
        line: String,
        localeId: String,
    ): List<Piece> {
        val string = CFBridgingRetain(line.ns()) as CFStringRef
        val locale = CFBridgingRetain(NSLocale(localeIdentifier = localeId)) as CFLocaleRef
        val tokenizer =
            CFStringTokenizerCreate(null, string, CFRangeMake(0, line.length.toLong()), kCFStringTokenizerUnitWordBoundary, locale)
        val pieces = mutableListOf<Piece>()
        try {
            var end = 0
            while (tokenizer != null && CFStringTokenizerAdvanceToNextToken(tokenizer) != kCFStringTokenizerTokenNone) {
                val (start, length) = CFStringTokenizerGetCurrentTokenRange(tokenizer).useContents { location.toInt() to length.toInt() }
                if (start > end) pieces += Piece(line.substring(end, start), null)
                val latin = CFBridgingRelease(CFStringTokenizerCopyCurrentTokenAttribute(tokenizer, kCFStringTokenizerAttributeLatinTranscription))
                pieces += Piece(line.substring(start, start + length), latin as? String)
                end = start + length
            }
            if (end < line.length) pieces += Piece(line.substring(end), null)
        } finally {
            tokenizer?.let { CFRelease(it) }
            CFRelease(locale)
            CFRelease(string)
        }
        return pieces
    }

    // Inflections and auxiliaries the tokenizer cuts off their stem: 言え|ず, 隠し|て|た, 愛し|てる.
    private val INFLECTIONS =
        setOf(
            "た", "て", "てる", "てた", "とく", "ちゃう", "ちゃっ", "じゃう", "じゃっ", "でる",
            "ない", "なかっ", "なく", "ず", "ぬ", "ん", "ます", "まし", "ませ", "たい", "たく", "たかっ",
            "れる", "れ", "られる", "られ", "せる", "せ", "させる", "させ",
        )

    // After a stem ending in ん these are the te-form and past (読ん|で, 読ん|だ); elsewhere a particle or the copula (一人|で, 夢|だ).
    private val AFTER_N = setOf("で", "だ", "だっ")

    private val PARTICLES = mapOf("は" to "わ", "へ" to "え", "を" to "お")

    private const val OPENERS = "「『（(【[“‘"

    private fun Char.isKanaOrMark(): Boolean = isKana() || this == 'ー'

    private fun Piece.isPunctuation(): Boolean = surface.none { it.isLetterOrDigit() }

    /** Kana for the piece: kana is read as written; kanji from the tokenizer's reading; anything else as is. */
    private fun Piece.kana(): String {
        if (surface.all { it.isKanaOrMark() } || latin == null) return surface
        if (surface.none { it.isHan() || it == '々' }) return surface
        return latin.ns().stringByApplyingTransform(NSStringTransformLatinToHiragana, false) ?: latin
    }

    internal fun japaneseReading(pieces: List<Piece>): String {
        val words = mutableListOf<StringBuilder>()
        var glueNext = false
        var previous = ""
        for (piece in pieces) {
            val surface = piece.surface
            if (surface.isBlank()) {
                glueNext = false
                previous = ""
                continue
            }
            val opener = surface.all { it in OPENERS }
            val glue =
                glueNext ||
                    surface in INFLECTIONS ||
                    (surface in AFTER_N && previous.endsWith('ん')) ||
                    (piece.isPunctuation() && !opener)
            val reading = PARTICLES[surface] ?: piece.kana()
            if (glue && words.isNotEmpty()) words.last().append(reading) else words += StringBuilder(reading)
            glueNext = opener
            previous = surface
        }
        // Romanized per word, not per piece, so a trailing っ still doubles the next consonant.
        return words.joinToString(" ") { KanaRomanizer.romanize(it.toString()) }
    }

    private val CJK_PUNCTUATION = mapOf('，' to ",", '。' to ".", '、' to ",", '！' to "!", '？' to "?", '：' to ":", '；' to ";")

    /** Pinyin per word, the way it is written (wǒmen yīqǐ zǒu); everything else kept as it is. */
    internal fun chineseReading(pieces: List<Piece>): String =
        buildString {
            for (piece in pieces) {
                val latin = piece.latin
                if (latin != null && piece.surface.any { it.isHan() }) {
                    if (isNotEmpty() && last() != ' ' && last() !in OPENERS) append(' ')
                    append(pinyin(latin))
                    append(' ')
                } else if (piece.surface.all { it in OPENERS }) {
                    if (isNotEmpty() && last() != ' ') append(' ')
                    append(piece.surface)
                } else if (piece.isPunctuation() && piece.surface.none { it.isWhitespace() }) {
                    // Punctuation sits on the word before it, not after the space that word left.
                    if (isNotEmpty() && last() == ' ') setLength(length - 1)
                    piece.surface.forEach { append(CJK_PUNCTUATION[it] ?: it.toString()) }
                    append(' ')
                } else {
                    append(piece.surface)
                }
            }
        }.replace(Regex(" {2,}"), " ").trim()

    /** The tokenizer spells ü as v plus a combining tone mark (lv̌xíng); write it the usual way (lǚxíng). */
    private fun pinyin(latin: String): String = latin.replace('v', 'ü').ns().precomposedStringWithCanonicalMapping

    // A function, not an inline `line as NSString`: that cast smart-casts `line` for the rest of the
    // scope, and `line.length` then resolves to NSString's ULong length (ClassCastException at runtime).
    @Suppress("CAST_NEVER_SUCCEEDS")
    private fun String.ns(): NSString = this as NSString
}
