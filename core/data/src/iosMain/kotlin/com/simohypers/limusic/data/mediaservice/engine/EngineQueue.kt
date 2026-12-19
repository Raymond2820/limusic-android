package com.simohypers.limusic.data.mediaservice.engine

import com.simohypers.limusic.domain.data.player.GenericMediaItem
import com.simohypers.limusic.domain.data.player.PlayerConstants

/**
 * The engine's playlist: items, the current index, the shuffle order and the repeat mode. A copy of
 * AvPlayerAdapter's queue logic (that class stays frozen in phase 7, docs/audio-engine.md risk R8) without its
 * listeners: [EnginePlayerAdapter] tells its listeners what changed. Main thread only.
 */
internal class EngineQueue {
    val items = mutableListOf<GenericMediaItem>()
    var index = 0

    // Play order while shuffle is on: position -> playlist index. Empty while it's off.
    var shuffleOrder = listOf<Int>()
        private set

    var shuffle = false
        set(value) {
            field = value
            rebuildShuffle()
        }

    var repeatMode = PlayerConstants.REPEAT_MODE_OFF

    val current: GenericMediaItem? get() = items.getOrNull(index)

    /** The play order as a list of items (the shuffled order while shuffle is on). */
    fun playOrder(): List<GenericMediaItem> = if (shuffle) shuffleOrder.map { items[it] } else items.toList()

    fun unshuffled(shuffledIndex: Int): Int = if (shuffle) shuffleOrder.getOrElse(shuffledIndex) { shuffledIndex } else shuffledIndex

    fun next(wrap: Boolean = repeatMode == PlayerConstants.REPEAT_MODE_ALL): Int? {
        val order = order()
        val pos = order.indexOf(index)
        if (pos < 0) return null
        return order.getOrNull(pos + 1) ?: order.firstOrNull()?.takeIf { wrap }
    }

    fun previous(wrap: Boolean = repeatMode == PlayerConstants.REPEAT_MODE_ALL): Int? {
        val order = order()
        val pos = order.indexOf(index)
        if (pos < 0) return null
        return order.getOrNull(pos - 1) ?: order.lastOrNull()?.takeIf { wrap }
    }

    fun setAll(
        list: List<GenericMediaItem>,
        current: Int,
    ) {
        items.clear()
        items.addAll(list)
        index = current
        rebuildShuffle()
    }

    fun clear() {
        items.clear()
        index = 0
        shuffleOrder = emptyList()
    }

    /** Inserts [item] at [at] (clamped); returns true when the queue was empty before. */
    fun add(
        at: Int,
        item: GenericMediaItem,
    ): Boolean {
        val pos = at.coerceIn(0, items.size)
        val wasEmpty = items.isEmpty()
        items.add(pos, item)
        if (!wasEmpty && pos <= index) index++
        if (shuffle) {
            val shifted = shuffleOrder.map { if (it >= pos) it + 1 else it }.toMutableList()
            val currentPos = shifted.indexOf(index)
            shifted.add((currentPos + 1).coerceIn(0, shifted.size), pos)
            shuffleOrder = shifted
        }
        return wasEmpty
    }

    /** Removes the item at [at]; returns true when it was the current one. */
    fun remove(at: Int): Boolean {
        val removingCurrent = at == index
        items.removeAt(at)
        if (shuffle) shuffleOrder = shuffleOrder.filter { it != at }.map { if (it > at) it - 1 else it }
        if (at < index) index--
        if (items.isEmpty()) index = 0
        return removingCurrent
    }

    fun move(
        from: Int,
        to: Int,
    ) {
        val current = items[index]
        val currentIndex = index
        items.add(to, items.removeAt(from))
        index =
            when {
                currentIndex == from -> to
                from < currentIndex && to >= currentIndex -> currentIndex - 1
                from > currentIndex && to <= currentIndex -> currentIndex + 1
                else -> currentIndex
            }
        check(items[index] == current)
        rebuildShuffle()
    }

    private fun order(): List<Int> = if (shuffle && shuffleOrder.size == items.size) shuffleOrder else items.indices.toList()

    /** The current entry first, then the rest at random, as ExoPlayerAdapter does. */
    fun rebuildShuffle() {
        shuffleOrder =
            if (!shuffle || items.isEmpty()) {
                emptyList()
            } else {
                listOf(index) + items.indices.filter { it != index }.shuffled()
            }
    }
}
