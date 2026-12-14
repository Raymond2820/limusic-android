package com.simohypers.limusic.data.parser

/** "mm:ss" with both fields zero-padded, like `"%02d:%02d".format(...)` (which isn't in Kotlin/Native). */
internal fun formatMinSec(totalSeconds: Int): String =
    "${(totalSeconds / 60).toString().padStart(2, '0')}:${(totalSeconds % 60).toString().padStart(2, '0')}"
