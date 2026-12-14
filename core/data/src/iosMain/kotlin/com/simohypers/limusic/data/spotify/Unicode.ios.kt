package com.simohypers.limusic.data.spotify

import platform.Foundation.NSCharacterSet
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun nfkd(s: String): String = (s as NSString).decomposedStringWithCompatibilityMapping

// nonBaseCharacterSet is exactly Mn + Mc + Me.
private val marks = NSCharacterSet.nonBaseCharacterSet
private val letters = NSCharacterSet.letterCharacterSet
private val digits = NSCharacterSet.decimalDigitCharacterSet

internal actual fun isMark(cp: Int): Boolean = marks.longCharacterIsMember(cp.toUInt())

// letterCharacterSet also holds marks (L* + M*); [norm] drops marks before asking, so it only sees letters here.
internal actual fun isLetterOrDigit(cp: Int): Boolean = letters.longCharacterIsMember(cp.toUInt()) || digits.longCharacterIsMember(cp.toUInt())
