package com.simohypers.limusic.expect

import java.text.Bidi
import java.text.BreakIterator

actual fun graphemes(text: String): List<String> {
    val it = BreakIterator.getCharacterInstance()
    it.setText(text)
    val out = mutableListOf<String>()
    var start = it.first()
    var end = it.next()
    while (end != BreakIterator.DONE) {
        out += text.substring(start, end)
        start = end
        end = it.next()
    }
    return out
}

actual fun isSeparableScript(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val cp = text.codePointAt(i)
        val script = Character.UnicodeScript.of(cp)
        val ok =
            script == Character.UnicodeScript.LATIN ||
                script == Character.UnicodeScript.GREEK ||
                script == Character.UnicodeScript.CYRILLIC ||
                when (Character.getType(cp).toByte()) {
                    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
                    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
                    Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
                    Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                    Character.OTHER_PUNCTUATION,
                    -> true
                    else -> false
                }
        if (!ok) return false
        i += Character.charCount(cp)
    }
    return true
}

actual fun isLeftToRight(text: String): Boolean = Bidi(text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT).baseIsLeftToRight()

private val collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }

actual fun collateBase(
    a: String,
    b: String,
): Int = collator.compare(a, b)
