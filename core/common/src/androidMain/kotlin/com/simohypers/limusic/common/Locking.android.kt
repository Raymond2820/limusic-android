package com.simohypers.limusic.common

internal actual inline fun <T> withLock(
    lock: Any,
    block: () -> T,
): T = synchronized(lock, block)
