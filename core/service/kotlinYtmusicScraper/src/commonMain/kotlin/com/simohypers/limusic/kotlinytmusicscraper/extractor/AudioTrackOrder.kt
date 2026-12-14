package com.simohypers.limusic.kotlinytmusicscraper.extractor

private val XTAGS = Regex("[?&]xtags=([^&]+)")

/**
 * A video with several audio tracks (dubbed podcasts, MrBeast-style channels) lists every one of
 * them under the SAME itag, ordered by language code — so matching by itag alone plays whichever
 * language sorts first. Measured on `0e3GPea1Tyg`: 25 tracks per itag, Arabic first, the original
 * English at position 23. Each googlevideo URL names its own track in the `xtags` query value, e.g.
 * `acont=original:drc=1:lang=en-US` or `acont=dubbed-auto:lang=vi`.
 *
 * Ranks a URL: a track in [preferredLanguage] 0, the original 1, everything else 2. A single-track
 * video carries no `xtags` at all and ranks as original, so songs are unaffected.
 */
internal fun audioTrackRank(
    url: String,
    preferredLanguage: String?,
): Int {
    val tags =
        XTAGS
            .find(url)
            ?.groupValues
            ?.get(1)
            ?.replace("%3D", "=", ignoreCase = true)
            ?.replace("%3A", ":", ignoreCase = true)
            ?.split(':')
            ?.associate { it.substringBefore('=') to it.substringAfter('=', "") }
            .orEmpty()
    val acont = tags["acont"]
    val lang = tags["lang"]?.substringBefore('-')
    return when {
        // "descriptive" is narration for blind viewers — never what a language preference means.
        !preferredLanguage.isNullOrBlank() &&
            acont != "descriptive" &&
            lang.equals(preferredLanguage.substringBefore('-'), ignoreCase = true) -> 0
        acont == null || acont == "original" -> 1
        else -> 2
    }
}

/**
 * Only the audio formats of the best-ranked track; video formats pass untouched. Sorting the best
 * track first was not enough: when the itag the quality setting wants is missing (a 256 kbps one
 * without Premium), the caller falls back to the highest bitrate, and with every dub still listed
 * that was whichever dub YouTube encoded largest (measured 2026-11-01 on The Diary Of A CEO:
 * Romanian, Hungarian, Russian, Hindi over the English original).
 */
internal fun <T> List<T>.keepBestAudioTrack(
    preferredLanguage: String?,
    isAudio: (T) -> Boolean,
    url: (T) -> String,
): List<T> {
    val best = filter(isAudio).minOfOrNull { audioTrackRank(url(it), preferredLanguage) } ?: return this
    return filter { !isAudio(it) || audioTrackRank(url(it), preferredLanguage) == best }
}

/**
 * Whether this platform's player decodes WebM/Opus audio. ExoPlayer does; AVPlayer does not, so on
 * iOS only the AAC `.m4a` formats (itag 141, 140, ...) may be offered to the player.
 */
internal expect val playsWebmAudio: Boolean

/**
 * Drops the WebM audio formats when [playsWebm] is false; video formats pass untouched. What is left
 * of the audio is AAC, so the caller's highest-bitrate fallback lands on 141 (256 kbps) and then 140
 * (128 kbps). A client that offers no AAC audio at all ends up with none, and the stream chain moves
 * on to the next client as for any client without playable audio.
 */
internal fun <T> List<T>.playableAudio(
    playsWebm: Boolean,
    isAudio: (T) -> Boolean,
    mimeType: (T) -> String,
): List<T> = if (playsWebm) this else filterNot { isAudio(it) && mimeType(it).startsWith("audio/webm", ignoreCase = true) }
