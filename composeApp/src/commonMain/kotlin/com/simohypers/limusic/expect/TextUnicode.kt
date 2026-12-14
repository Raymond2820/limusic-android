package com.simohypers.limusic.expect

// Unicode text queries that java.text / java.lang.Character answer on Android and Foundation on iOS.

/** The user-perceived characters (grapheme clusters) of [text]. */
expect fun graphemes(text: String): List<String>

/**
 * True when every code point of [text] is a Latin, Greek or Cyrillic letter, a combining mark, a
 * digit or punctuation: a word whose letters can be drawn in separate boxes without losing shaping.
 */
expect fun isSeparableScript(text: String): Boolean

/** The base direction of [text] from its first strong character, left to right when it has none. */
expect fun isLeftToRight(text: String): Boolean

/** Compares [a] and [b] in the user's locale ignoring case and accents (a primary-strength collator). */
expect fun collateBase(
    a: String,
    b: String,
): Int
