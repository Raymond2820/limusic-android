package com.simohypers.limusic.data.spotify

import java.text.Normalizer

internal actual fun nfkd(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD)

internal actual fun isMark(cp: Int): Boolean =
    when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }

internal actual fun isLetterOrDigit(cp: Int): Boolean = Character.isLetterOrDigit(cp)
