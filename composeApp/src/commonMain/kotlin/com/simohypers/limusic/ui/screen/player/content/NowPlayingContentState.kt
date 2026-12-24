package com.simohypers.limusic.ui.screen.player.content

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector4D
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import com.simohypers.limusic.domain.data.entities.NewFormatEntity
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.model.streams.TimeLine
import com.simohypers.limusic.domain.data.player.GenericCastState
import com.simohypers.limusic.domain.mediaservice.handler.ControlState
import com.simohypers.limusic.extension.GradientOffset
import com.simohypers.limusic.ui.theme.LocalIsDarkTheme
import com.simohypers.limusic.viewModel.NowPlayingScreenData
import com.simohypers.limusic.viewModel.UIEvent
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

// Lyrics are read-only here (Unison's votes need a Better Lyrics key, so the source sheet links its
// site), so nothing can be rated; the old styles still ask.
internal fun NowPlayingScreenData.LyricsData?.canVote(): Boolean = false

// Apple Music's animated covers arrive as HLS (.m3u8) from Apple's video CDN; Spotify's canvases
// are MP4. Only the former is album art, shaped like album art (3:4 or 1:1), so every style plays it
// at the top of the page in a frame of its own shape, under controls that never hide.
internal fun NowPlayingScreenData.CanvasData.isAnimatedArtwork(): Boolean = url.contains(".m3u8")

/**
 * The canvas that takes the whole page and hides the controls — a Spotify canvas (9:16, made to fill
 * a phone) — or null when there is none or it is Apple Music's animated artwork.
 */
internal fun NowPlayingScreenData.fullscreenCanvas(): NowPlayingScreenData.CanvasData? = canvasData?.takeUnless { it.isAnimatedArtwork() }

/**
 * Colour of the secondary text in the track and time rows. Over animated artwork the page is a mesh
 * of the sleeve's own colours and can be bright, which turns the body grey into a smudge, so the text
 * becomes a veil of white instead, on a dark theme only. Unspecified elsewhere: the style's own
 * text style decides.
 */
@Composable
internal fun NowPlayingContentState.secondaryTextColor(): Color =
    if (LocalIsDarkTheme.current && screenData.canvasData?.isAnimatedArtwork() == true) Color.White.copy(alpha = 0.7f) else Color.Unspecified

// Backdrop behind the player. A dark surface rather than pure black: #000000 reads as a hole
// next to the artwork-tinted gradient and cards, which is why Spotify sits its player on a
// near-black surface instead. Used for the gradient's end colour, the fade-to target and the
// area below the gradient so all three match exactly and leave no seam.
internal val PlayerBackdropColor = Color(0xFF121212)

private val RICH_SYNC_TIMESTAMP_REGEX = Regex("""<\d{2}:\d{2}\.\d{2,3}>\s*""")
private val WHITESPACE_REGEX = Regex("""\s+""")

// Word-by-word lyrics carry a timestamp per word; replace each with a space
// (not ""), then collapse — otherwise the words run together.
// Shared by every Now Playing content style (Spotify + M3 Expressive).
internal fun String.stripRichSyncTimestamps(): String =
    replace(RICH_SYNC_TIMESTAMP_REGEX, " ")
        .replace(WHITESPACE_REGEX, " ")
        .trim()

/**
 * "154 kbps · 48 kHz" — the Immersive style's quality line, read off the format YouTube served
 * for the track now playing: its `bitrate` (the figure the Info sheet prints in bps) and its
 * `sampleRate`. A figure the format does not carry is dropped rather than guessed, and null comes
 * back when neither is known, so the line hides instead of showing a placeholder.
 */
internal fun NewFormatEntity?.toAudioQualityLabel(): String? {
    val format = this ?: return null
    val parts =
        buildList {
            format.bitrate?.takeIf { it > 0 }?.let { add("${(it / 1000.0).roundToInt()} kbps") }
            format.sampleRate?.takeIf { it > 0 }?.let { add(it.toKhzLabel()) }
        }
    return parts.joinToString(" · ").takeIf { it.isNotEmpty() }
}

// 48000 → "48 kHz", 44100 → "44.1 kHz": one decimal, and none when it would be ".0".
private fun Int.toKhzLabel(): String {
    val tenths = (this + 50) / 100
    return if (tenths % 10 == 0) "${tenths / 10} kHz" else "${tenths / 10}.${tenths % 10} kHz"
}

/**
 * Everything a Now Playing content layer reads. The shell ([com.simohypers.limusic.ui.screen.player.NowPlayingScreenContent])
 * owns the ViewModel collection, palette animation, sheets/dialogs and gesture state machines;
 * a content composable only renders from this snapshot.
 *
 * The position and what follows it ([timelineState], [sliderValue], [currentLyricLineIndex]) change
 * 20 times a second while a song plays, so they are read through to their state, not copied in: only
 * the composable (or the layout or draw block) that reads one is redone when it moves, not the page.
 */
@Stable
class NowPlayingContentState(
    val screenData: NowPlayingScreenData,
    val controllerState: ControlState,
    private val timeline: State<TimeLine>,
    val timelineFlow: StateFlow<TimeLine>,
    val castState: GenericCastState,
    val shouldShowVideo: Boolean,
    val artworkQueue: List<Track>,
    val currentOrderIndex: Int,
    val artworkPagerState: PagerState,
    val startColor: Animatable<Color, AnimationVector4D>,
    val endColor: Animatable<Color, AnimationVector4D>,
    val spotShadowColor: Color,
    val gradientOffset: GradientOffset,
    val sliderTrackColor: Color,
    private val slider: State<Float>,
    private val lyricLineIndex: State<Int>,
    val showControlLayout: Boolean,
    val controlLayoutAlpha: Float,
    val showHideMiddleLayout: Boolean,
    val shouldShowToolbar: Boolean,
    val isInPipMode: Boolean,
    val mainScrollState: ScrollState,
    val isExpanded: Boolean,
    val dismissIcon: ImageVector,
    /** "154 kbps · 48 kHz" for the stream now playing, or null while unknown — see [toAudioQualityLabel]. */
    val audioQualityLabel: String? = null,
    /**
     * The user's lyrics delay, applied at read time. [currentLyricLineIndex] already has it baked in;
     * this is for anything that times WITHIN a line (the Immersive lyric strip's word sweep).
     */
    val lyricsOffsetMs: Long = 0L,
    /**
     * Width / height of the video now playing, 16:9 until the player knows it. Every style sizes
     * its video frame from this one value, so a frame and the spacer that measures it cannot drift.
     */
    val videoAspectRatio: Float = 16f / 9,
    /** The playing track has another version (song or video) and videos are on: show Song | Video. */
    val canSwitchVersion: Boolean = false,
    /**
     * The window is too short for a big cover above the controls (a phone on its side, #13): each
     * style puts a small cover beside the title instead, and tightens its controls.
     */
    val isShort: Boolean = false,
    /** Dynamic shuffle lined the playing track up: a sparkle by its title. */
    val suggested: Boolean = false,
    /** The AI filter names the playing track's artist: the AI chip beside its title or explicit mark. */
    val isAi: Boolean = false,
) {
    val timelineState: TimeLine get() = timeline.value

    /** The seek bar's position on a 0..100 scale: the player's, or the finger's while it drags. */
    val sliderValue: Float get() = slider.value

    val currentLyricLineIndex: Int get() = lyricLineIndex.value
}

/**
 * Everything a Now Playing content layer can do. All callbacks land in the shell, which owns
 * the ViewModel, the navController and the sheet/dialog visibility flags.
 */
@Stable
class NowPlayingContentActions(
    val onUIEvent: (UIEvent) -> Unit,
    val onSeekToQueueIndex: (Int) -> Unit,
    val onArtworkBitmap: (ImageBitmap) -> Unit,
    val onSliderChange: (Float) -> Unit,
    val onSliderChangeFinished: () -> Unit,
    val onToggleControls: () -> Unit,
    val onNavigateToArtist: () -> Unit,
    /** The title: closes the player and opens the song's album or single. */
    val onNavigateToAlbum: () -> Unit = {},
    val onOpenListenTogether: () -> Unit,
    val onShowMoreSheet: () -> Unit,
    val onShowQueue: () -> Unit,
    val onShowInfo: () -> Unit,
    /** The comments on the track playing, in their sheet. */
    val onShowComments: () -> Unit = {},
    val onShowAddToPlaylist: () -> Unit,
    val onShowFullscreenLyrics: () -> Unit,
    val onShowVoteDialog: () -> Unit,
    /** Writes the lyrics timing offset — the same value Settings › Lyrics edits. */
    val onLyricsOffsetChange: (Int) -> Unit,
    val onEnterFullscreenVideo: () -> Unit,
    val onDismiss: () -> Unit,
    val onToolbarVisibilityChange: (Boolean) -> Unit,
    /** Reorders the queue. `from`/`to` are absolute indices into [NowPlayingContentState.artworkQueue]. */
    val onMoveQueueItem: (from: Int, to: Int) -> Unit,
    /**
     * Removes one queue entry. `index` is an absolute index into [NowPlayingContentState.artworkQueue];
     * only if `videoId` is still the track there and it isn't the one playing. Returns whether it went.
     */
    val onRemoveQueueItem: (index: Int, videoId: String) -> Boolean,
    /** Opens the full song sheet for one queue entry; `index` is absolute, as above. */
    val onQueueItemMore: (index: Int, track: Track) -> Unit,
    /** Closes the player and opens Settings › Lyrics sources. */
    val onOpenLyricsSettings: () -> Unit = {},
    /** Song | Video: play the playing track's other version from the same moment. */
    val onSwitchVersion: () -> Unit = {},
)
