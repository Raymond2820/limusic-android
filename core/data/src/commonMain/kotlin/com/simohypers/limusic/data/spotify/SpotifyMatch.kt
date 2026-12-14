package com.simohypers.limusic.data.spotify

import com.simohypers.limusic.kotlinytmusicscraper.models.SongItem
import kotlin.math.abs

// What each Spotify track is on YouTube Music: the scoring, the search query, and the order an
// update puts a playlist in. Ported from desktop's `src-tauri/src/import.rs`; the numbers are
// desktop's, so a match there is a match here.

/** At or above: taken without a second look. */
internal const val MATCHED = 0.80

/** At or above: taken as a best guess, and listed for review. */
internal const val CHECK = 0.55

/** YouTube Music's playlist cap. A longer list is split into "Name", "Name (2)", ... */
internal const val YTM_PLAYLIST_MAX = 5000

/**
 * Words in a title's dressing that make it a different recording, so both sides have to agree on
 * them. "Remastered", "radio edit", "mono" and the like are the same song and stay out.
 */
private val VERSIONS =
    listOf(
        "live", "acoustic", "remix", "instrumental", "karaoke", "cover", "demo", "sped", "slowed",
        "reverb", "nightcore", "8d", "acapella", "cappella", "unplugged", "orchestral", "piano",
        "lofi", "extended", "reprise", "taylors",
    )

enum class Tier { PENDING, MATCHED, CHECK, MISSING }

/** A search's verdict on one track: its tier, the song taken (none when missing), and the ranked candidates. */
data class Answer(
    val tier: Tier,
    val pick: Pick?,
    val candidates: List<Pick>,
)

/**
 * Lowercase, accents off, apostrophes gone ("don't" is "dont"), `&` as "and", anything else that
 * isn't a letter or digit as a space. Letters of every script survive.
 */
internal fun norm(s: String): String {
    val out = StringBuilder(s.length)
    nfkd(s).forEachCodePoint { c ->
        when {
            isMark(c) -> {}
            c == '\''.code || c == 0x2019 || c == '`'.code -> {}
            c == '&'.code -> out.append(" and ")
            isLetterOrDigit(c) -> out.append(codePointToString(c).lowercase())
            else -> out.append(' ')
        }
    }
    return out.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
}

/**
 * The title without its dressing, and the dressing: bracketed parts, a Spotify-style
 * " - 2011 Remaster" tail and a bare "feat. X" tail. Both as written, not normalized.
 */
internal fun stripDressing(title: String): Pair<String, String> {
    val baseSb = StringBuilder()
    val dressing = StringBuilder()
    var depth = 0
    for (c in title) {
        when (c) {
            '(', '[', '{' -> {
                depth++
                dressing.append(' ')
            }
            ')', ']', '}' -> {
                depth = maxOf(0, depth - 1)
                dressing.append(' ')
            }
            else -> if (depth > 0) dressing.append(c) else baseSb.append(c)
        }
    }
    var base = baseSb.toString()
    for (sep in listOf(" - ", " – ", " — ")) {
        val i = base.indexOf(sep)
        if (i >= 0) {
            dressing.append(' ').append(base.substring(i + sep.length))
            base = base.substring(0, i)
        }
    }
    val feat =
        base.indices.firstOrNull { i ->
            base[i] == ' ' && base.substring(i + 1).substringBefore(' ').lowercase().trimEnd('.') in FEAT
        }
    if (feat != null) {
        dressing.append(base.substring(feat))
        base = base.substring(0, feat)
    }
    val trimmed = base.trim()
    // All dressing ("(Intro)"): the dressing is the title.
    if (trimmed.isEmpty()) return title.trim() to ""
    return trimmed to dressing.toString()
}

private val FEAT = setOf("feat", "ft", "featuring")

internal fun versions(dressing: String): List<String> {
    val words = norm(dressing).split(' ').toSet()
    return VERSIONS.filter { it in words }
}

private fun artistLine(cand: SongItem) = cand.artists.joinToString(", ") { it.name }

/**
 * How much of the source's artist list the candidate names. The first artist counts most; a
 * featured artist is looked for in the title too, which is where YouTube often puts one.
 */
private fun artistScore(
    src: List<String>,
    cand: SongItem,
): Double {
    val first = src.firstOrNull() ?: return 0.5
    val rest = src.drop(1)
    val line = artistLine(cand)
    val hay = " ${norm(line)} ${norm(cand.title)} "
    val pieces = line.split(',', '&').map(::norm).filter { it.isNotEmpty() }
    fun found(a: String): Boolean {
        val n = norm(a)
        return n.isNotEmpty() && (hay.contains(" $n ") || pieces.any { jaroWinkler(it, n) >= 0.92 })
    }
    val others = if (rest.isEmpty()) null else rest.count(::found).toDouble() / rest.size
    // The order differs between the two (a collab listed the other way round): partial credit.
    return if (found(first)) 0.7 + 0.3 * (others ?: 1.0) else 0.35 * (others ?: 0.0)
}

private fun sameAlbum(
    src: String?,
    cand: String?,
): Boolean {
    if (src == null || cand == null) return false
    val a = norm(stripDressing(src).first)
    val b = norm(stripDressing(cand).first)
    return a.isNotEmpty() && b.isNotEmpty() && (a == b || a.contains(b) || b.contains(a))
}

internal fun titleScore(
    a: String,
    b: String,
): Double = sorensenDice(norm(a), norm(b))

/**
 * How sure we are that `cand` is `src`, 0 to 1. Title, artists and duration carry it; the album
 * is a small bonus (a single and its album cut are the same song); a version word on one side
 * only (live, remix, sped up) is a heavy penalty, and so is a duration off by more than 20 s,
 * which is how a cover or an extended mix with the right name gives itself away.
 */
internal fun score(
    src: SourceTrack,
    cand: SongItem,
): Double {
    val (srcBase, srcDressing) = stripDressing(src.title)
    val (candBase, candDressing) = stripDressing(cand.title)
    val title = maxOf(titleScore(srcBase, candBase), titleScore(src.title, cand.title))
    var num = 0.45 * title + 0.35 * artistScore(src.artists, cand)
    var den = 0.8
    var penalty = 0.0
    val ms = src.durationMs
    val secs = cand.duration?.takeIf { it > 0 }
    if (ms != null && secs != null) {
        val off = abs(ms / 1000.0 - secs)
        num += 0.2 * maxOf(0.0, 1.0 - maxOf(0.0, off - 3.0) / 17.0)
        den += 0.2
        if (off > 20.0) penalty += 0.15
    }
    var s = num / den
    if (sameAlbum(src.album, cand.album?.name)) s += 0.05
    if (versions(srcDressing) != versions(candDressing)) penalty += 0.35
    if (src.explicit != null && src.explicit != cand.explicit) penalty += 0.04
    return (s - penalty).coerceIn(0.0, 1.0)
}

/**
 * What to type into the search box: the bare title, any version word (searching "Song" for
 * "Song (Live)" finds the studio cut), and the first artist.
 */
internal fun query(t: SourceTrack): String {
    val (base, dressing) = stripDressing(t.title)
    return (listOf(base) + versions(dressing) + listOfNotNull(t.artists.firstOrNull())).joinToString(" ")
}

internal fun rank(
    src: SourceTrack,
    items: List<SongItem>,
    out: MutableList<Pair<Double, SongItem>>,
) {
    items.forEachIndexed { i, c ->
        if (c.id.isEmpty() || out.any { it.second.id == c.id }) return@forEachIndexed
        // YouTube's own order breaks a near tie: its first answer is usually the canonical one.
        val s = score(src, c) + if (i == 0) 0.02 else 0.0
        out += minOf(s, 1.0) to c
    }
}

/** `ranked` best first. */
internal fun classify(ranked: List<Pair<Double, SongItem>>): Answer {
    val best = ranked.firstOrNull()?.first ?: 0.0
    val tier =
        when {
            best >= MATCHED -> Tier.MATCHED
            best >= CHECK -> Tier.CHECK
            else -> Tier.MISSING
        }
    val candidates = ranked.map { it.second.toPick() }
    return Answer(tier, if (tier != Tier.MISSING) candidates[0] else null, candidates)
}

/**
 * The cache key: Spotify's track id, or for a track with none (a local file, a CSV row) its
 * normalized title and first artist.
 */
internal fun key(t: SourceTrack): String = t.id ?: "~${norm(t.title)}|${t.artists.firstOrNull()?.let(::norm).orEmpty()}"

/** A list's row keys the way a job files them: in order, each once. */
internal fun listKeys(list: SourceList): List<String> = list.tracks.map(::key).distinct()

// --- string similarity (the `strsim` crate's, which desktop scores with) -------------------------

internal fun sorensenDice(
    a: String,
    b: String,
): Double {
    val x = a.filterNot { it.isWhitespace() }
    val y = b.filterNot { it.isWhitespace() }
    if (x == y) return 1.0
    if (x.length < 2 || y.length < 2) return 0.0
    val grams = HashMap<String, Int>()
    for (i in 0 until x.length - 1) x.substring(i, i + 2).let { grams[it] = (grams[it] ?: 0) + 1 }
    var shared = 0
    for (i in 0 until y.length - 1) {
        val g = y.substring(i, i + 2)
        val n = grams[g] ?: 0
        if (n > 0) {
            grams[g] = n - 1
            shared++
        }
    }
    return 2.0 * shared / (x.length + y.length - 2)
}

private fun jaro(
    a: String,
    b: String,
): Double {
    if (a.isEmpty() && b.isEmpty()) return 1.0
    if (a.isEmpty() || b.isEmpty()) return 0.0
    if (a.length == 1 && b.length == 1) return if (a == b) 1.0 else 0.0
    val range = maxOf(a.length, b.length) / 2 - 1
    val used = BooleanArray(b.length)
    var matches = 0.0
    var transpositions = 0.0
    var lastMatch = 0
    for (i in a.indices) {
        val lo = if (i > range) i - range else 0
        val hi = minOf(b.length, i + range + 1)
        for (j in lo until hi) {
            if (a[i] == b[j] && !used[j]) {
                used[j] = true
                matches++
                if (j < lastMatch) transpositions++
                lastMatch = j
                break
            }
        }
    }
    if (matches == 0.0) return 0.0
    return (matches / a.length + matches / b.length + (matches - transpositions) / matches) / 3.0
}

internal fun jaroWinkler(
    a: String,
    b: String,
): Double {
    val sim = jaro(a, b)
    if (sim <= 0.7) return sim
    val prefix = a.take(4).zip(b).takeWhile { it.first == it.second }.size
    return sim + 0.1 * prefix * (1.0 - sim)
}

// --- following Spotify's order (#525 on desktop) ------------------------------------------------

/**
 * The playlist's rows `(video, handle)` with the songs from Spotify (`order`, their videos in
 * Spotify's order) sorted into the places songs from Spotify already hold. Anything added here
 * by hand keeps its exact place; a video here twice is Spotify's the first time only.
 */
internal fun spotifyOrder(
    rows: List<Pair<String, String>>,
    order: List<String>,
): List<Pair<String, String>> {
    val wanted = order.toHashSet()
    val seen = HashSet<String>()
    val ours = rows.map { (v, _) -> v in wanted && seen.add(v) }
    val byVideo = rows.zip(ours).filter { it.second }.associate { it.first.first to it.first }
    val next = order.distinct().mapNotNull { byVideo[it] }.iterator()
    return rows.zip(ours).map { (r, o) -> if (o && next.hasNext()) next.next() else r }
}

/**
 * The moves that put the handles in the order `to`, applied one after another: `(handle, the
 * handle it goes in front of)`, null for the end. `from` is the order the playlist is known to
 * be in; the longest run of it already in order stays put, so a song that went to the top on
 * Spotify is one move, not one per row. A handle in `to` but not in `from` (a row just added,
 * which YouTube may have put at the end or, with "add to top" set, at the top) always moves.
 * Emitted from the end of `to` backwards, each in front of its successor there, which lands
 * right whatever the unkept rows' starting places.
 */
internal fun moves(
    from: List<String>,
    to: List<String>,
): List<Pair<String, String?>> {
    val at = from.withIndex().associate { it.value to it.index }
    val known = to.indices.filter { to[it] in at }
    val seq = known.map { at.getValue(to[it]) }
    val keep = BooleanArray(to.size)
    increasingRun(seq).forEachIndexed { k, kept -> keep[known[k]] = kept }
    return to.indices.reversed().filter { !keep[it] }.map { to[it] to to.getOrNull(it + 1) }
}

/** Which entries of `seq` make up a longest increasing subsequence (patience sorting, n log n). */
internal fun increasingRun(seq: List<Int>): BooleanArray {
    // tails[k]: index of the smallest last entry of an increasing run of length k + 1.
    val tails = ArrayList<Int>()
    val prev = IntArray(seq.size) { -1 }
    for (i in seq.indices) {
        var lo = 0
        var hi = tails.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (seq[tails[mid]] < seq[i]) lo = mid + 1 else hi = mid
        }
        prev[i] = if (lo > 0) tails[lo - 1] else -1
        if (lo == tails.size) tails += i else tails[lo] = i
    }
    val keep = BooleanArray(seq.size)
    var i = tails.lastOrNull() ?: -1
    while (i >= 0) {
        keep[i] = true
        i = prev[i]
    }
    return keep
}
