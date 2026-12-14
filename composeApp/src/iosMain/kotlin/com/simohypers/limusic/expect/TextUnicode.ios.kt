package com.simohypers.limusic.expect

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.Foundation.NSCaseInsensitiveSearch
import platform.Foundation.NSDiacriticInsensitiveSearch
import platform.Foundation.NSLocale
import platform.Foundation.NSMakeRange
import platform.Foundation.NSString
import platform.Foundation.compare
import platform.Foundation.currentLocale
import platform.Foundation.create
import platform.Foundation.rangeOfComposedCharacterSequenceAtIndex

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
actual fun graphemes(text: String): List<String> {
    val ns = NSString.create(string = text)
    val out = mutableListOf<String>()
    var i = 0
    while (i < text.length) {
        val len = ns.rangeOfComposedCharacterSequenceAtIndex(i.toULong()).useContents { length.toInt() }.coerceAtLeast(1)
        out += text.substring(i, minOf(i + len, text.length))
        i += len
    }
    return out
}

private fun isLatinGreekCyrillic(c: Char): Boolean =
    when (c.code) {
        in 0x0041..0x024F, in 0x1E00..0x1EFF, in 0x2C60..0x2C7F, in 0xA720..0xA7FF, in 0xFF21..0xFF5A -> true // Latin
        in 0x0370..0x03FF, in 0x1F00..0x1FFF -> true // Greek
        in 0x0400..0x052F, in 0x1C80..0x1C8F, in 0x2DE0..0x2DFF, in 0xA640..0xA69F -> true // Cyrillic
        else -> false
    }

private val separableCategories =
    setOf(
        CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK,
        CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER,
        CharCategory.CONNECTOR_PUNCTUATION, CharCategory.DASH_PUNCTUATION, CharCategory.START_PUNCTUATION,
        CharCategory.END_PUNCTUATION, CharCategory.INITIAL_QUOTE_PUNCTUATION, CharCategory.FINAL_QUOTE_PUNCTUATION,
        CharCategory.OTHER_PUNCTUATION,
    )

// Approximates java.lang.Character.UnicodeScript with block ranges; surrogate pairs (emoji, rare
// scripts) are never separable.
actual fun isSeparableScript(text: String): Boolean =
    text.all { c -> (c.isLetter() && isLatinGreekCyrillic(c)) || c.category in separableCategories }

private fun isRtl(c: Char): Boolean =
    when (c.code) {
        in 0x0590..0x08FF, in 0xFB1D..0xFDFF, in 0xFE70..0xFEFF -> true // Hebrew, Arabic, Syriac, Thaana, N'Ko...
        else -> false
    }

actual fun isLeftToRight(text: String): Boolean {
    for (c in text) {
        if (isRtl(c) && c.isLetter()) return false
        if (c.isLetter()) return true
    }
    return true
}

@OptIn(BetaInteropApi::class, ExperimentalForeignApi::class)
actual fun collateBase(
    a: String,
    b: String,
): Int =
    NSString
        .create(string = a)
        .compare(
            b,
            options = NSCaseInsensitiveSearch or NSDiacriticInsensitiveSearch,
            range = NSMakeRange(0u, a.length.toULong()),
            locale = NSLocale.currentLocale,
        ).toInt()
