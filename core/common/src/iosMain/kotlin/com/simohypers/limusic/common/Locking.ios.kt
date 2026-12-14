package com.simohypers.limusic.common

import kotlin.concurrent.AtomicReference
import platform.Foundation.NSRecursiveLock

private val locks = AtomicReference<Map<Any, NSRecursiveLock>>(emptyMap())

@PublishedApi
internal fun lockFor(owner: Any): NSRecursiveLock {
    while (true) {
        val current = locks.value
        current[owner]?.let { return it }
        val created = NSRecursiveLock()
        if (locks.compareAndSet(current, current + (owner to created))) return created
    }
}

actual inline fun <T> withLock(
    lock: Any,
    block: () -> T,
): T {
    val l = lockFor(lock)
    l.lock()
    try {
        return block()
    } finally {
        l.unlock()
    }
}
