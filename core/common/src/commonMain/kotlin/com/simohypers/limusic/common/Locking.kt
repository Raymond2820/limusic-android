package com.simohypers.limusic.common

/** Runs [block] holding a re-entrant lock tied to [lock]. `synchronized` only exists on the JVM. */
internal expect inline fun <T> withLock(
    lock: Any,
    block: () -> T,
): T
