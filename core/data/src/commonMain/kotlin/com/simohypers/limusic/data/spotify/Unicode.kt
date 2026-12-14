package com.simohypers.limusic.data.spotify

// Unicode helpers for [norm]. java.text.Normalizer and java.lang.Character are JVM-only.

/** Compatibility decomposition (NFKD). */
internal expect fun nfkd(s: String): String

/** Unicode categories Mn, Mc, Me (combining marks). */
internal expect fun isMark(cp: Int): Boolean

/** Unicode letter or decimal digit, for any code point (supplementary too). */
internal expect fun isLetterOrDigit(cp: Int): Boolean

internal inline fun String.forEachCodePoint(action: (Int) -> Unit) {
    var i = 0
    while (i < length) {
        val hi = this[i]
        if (hi.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) {
            action(((hi.code - 0xD800) shl 10) + (this[i + 1].code - 0xDC00) + 0x10000)
            i += 2
        } else {
            action(hi.code)
            i++
        }
    }
}

internal fun codePointToString(cp: Int): String =
    if (cp < 0x10000) {
        cp.toChar().toString()
    } else {
        val v = cp - 0x10000
        charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
    }
