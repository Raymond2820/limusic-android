package com.simohypers.limusic.common

actual inline fun <T> withLock(
    lock: Any,
    block: () -> T,
): T = synchronized(lock, block)
