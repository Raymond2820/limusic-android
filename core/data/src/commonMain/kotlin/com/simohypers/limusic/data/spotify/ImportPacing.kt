package com.simohypers.limusic.data.spotify

import com.simohypers.limusic.common.withLock

// Staying welcome on YouTube (desktop's import.rs, same numbers).
//
// Every request an import sends leaves from the user's own IP and, for the writes, from their own
// Google account. YouTube flags both for volume, and a flagged IP is "Sign in to confirm you're
// not a bot" on every song the app plays afterwards. So an import goes slower than it could, on
// purpose, and stops at the first sign that YouTube minds:
// - one request at a time: a search every 1.2 to 2 s, a write every 3 to 5 s;
// - a 15 to 25 s break after every 40 requests;
// - at most 600 searches in any hour, counted across restarts;
// - a 429 or 403 from YouTube, or a bot check anywhere in the app, stops the import and keeps
//   every import off YouTube for an hour, also across restarts;
// - no bulk likes, follows or album saves. Liked Songs comes over as a playlist.
//
// shortcut: fixed numbers, chosen conservative with no published limit to aim at. Lower them here
// if users report pushback below them; there is no setting on purpose.

internal val SEARCH_GAP_MS = 1_200L..2_000L
internal val WRITE_GAP_MS = 3_000L..5_000L
internal const val BREAK_EVERY = 40
internal val BREAK_MS = 15_000L..25_000L
internal const val SEARCHES_PER_HOUR = 600
internal const val HOUR = 3_600L
internal const val COOLDOWN_SECS = HOUR

/** Hands out request slots one behind the other, so two callers at once never fire together. */
internal class Pacer {
    private var last: Long? = null
    private var sinceBreak = 0

    /**
     * Take the next slot: `gap` after the last one, or `now` if that has passed. Time already spent
     * since the last request counts toward the gap.
     */
    fun reserve(
        now: Long,
        gap: Long,
    ): Long =
        withLock(this) {
            val at = last?.let { maxOf(it + gap, now) } ?: now
            last = at
            at
        }

    /** The gap before the next request, with the break folded in every [BREAK_EVERY]. */
    fun gap(write: Boolean): Long =
        withLock(this) {
            var gap = (if (write) WRITE_GAP_MS else SEARCH_GAP_MS).random()
            if (sinceBreak >= BREAK_EVERY) {
                sinceBreak = 0
                gap += BREAK_MS.random()
            }
            sinceBreak++
            gap
        }
}

/** When the hourly search budget `(window start, searches)` frees up again, if it is spent. */
internal fun overBudget(
    budget: Pair<Long, Int>,
    now: Long,
): Long? = if (now - budget.first < HOUR && budget.second >= SEARCHES_PER_HOUR) budget.first + HOUR else null

/** The budget after one more search. */
internal fun spend(
    budget: Pair<Long, Int>,
    now: Long,
): Pair<Long, Int> = if (now - budget.first >= HOUR) now to 1 else budget.first to budget.second + 1
