package com.simohypers.limusic.ui.screen.library

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavOptionsBuilder
import coil3.compose.AsyncImage
import com.simohypers.limusic.data.spotify.ListKind
import com.simohypers.limusic.data.spotify.ListPreview
import com.simohypers.limusic.data.spotify.ListResult
import com.simohypers.limusic.data.spotify.Phase
import com.simohypers.limusic.data.spotify.Pick
import com.simohypers.limusic.data.spotify.ReviewRow
import com.simohypers.limusic.data.spotify.Snapshot
import com.simohypers.limusic.data.spotify.SourceInfo
import com.simohypers.limusic.data.spotify.SpotifyError
import com.simohypers.limusic.data.spotify.SpotifyImport
import com.simohypers.limusic.data.spotify.SpotifyReader
import com.simohypers.limusic.data.spotify.Tier
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.expect.copyToClipboard
import com.simohypers.limusic.expect.openUrl
import com.simohypers.limusic.expect.ui.filePickerResult
import com.simohypers.limusic.Platform
import com.simohypers.limusic.getPlatform
import com.simohypers.limusic.ui.component.ActionButton
import com.simohypers.limusic.ui.component.Chip
import com.simohypers.limusic.ui.component.LimusicLoader
import com.simohypers.limusic.ui.component.MenuSheet
import com.simohypers.limusic.ui.component.SettingSheet
import com.simohypers.limusic.ui.component.WhereOption
import com.simohypers.limusic.ui.component.rememberSurfaceDarkColors
import com.simohypers.limusic.ui.icon.ArrowForwardIos
import com.simohypers.limusic.ui.icon.AvTimer
import com.simohypers.limusic.ui.icon.Check
import com.simohypers.limusic.ui.icon.CheckCircle
import com.simohypers.limusic.ui.icon.Close
import com.simohypers.limusic.ui.icon.Cloud
import com.simohypers.limusic.ui.icon.ContentCopy
import com.simohypers.limusic.ui.icon.ContentPaste
import com.simohypers.limusic.ui.icon.Edit
import com.simohypers.limusic.ui.icon.Error
import com.simohypers.limusic.ui.icon.Favorite
import com.simohypers.limusic.ui.icon.Info
import com.simohypers.limusic.ui.icon.LimusicIcons
import com.simohypers.limusic.ui.icon.Link
import com.simohypers.limusic.ui.icon.OpenInNew
import com.simohypers.limusic.ui.icon.QueueMusic
import com.simohypers.limusic.ui.icon.Search
import com.simohypers.limusic.ui.icon.Smartphone
import com.simohypers.limusic.ui.icon.Spotify
import com.simohypers.limusic.ui.icon.Sync
import com.simohypers.limusic.ui.icon.Update
import com.simohypers.limusic.ui.icon.UploadFile
import com.simohypers.limusic.ui.navigation.destination.library.SpotifyImportDestination
import com.simohypers.limusic.ui.navigation.destination.list.LocalPlaylistDestination
import com.simohypers.limusic.ui.navigation.destination.list.PlaylistDestination
import com.simohypers.limusic.ui.screen.home.HeaderIcon
import com.simohypers.limusic.ui.screen.home.RoundIcon
import com.simohypers.limusic.ui.screen.home.SettingCard
import com.simohypers.limusic.ui.screen.home.SettingTopBar
import com.simohypers.limusic.ui.theme.rounded
import com.simohypers.limusic.ui.theme.typo
import com.simohypers.limusic.viewModel.SharedViewModel
import com.simohypers.limusic.viewModel.SpotifyImportViewModel
import kotlinx.coroutines.launch
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.new_playlist_where_device
import limusic.composeapp.generated.resources.new_playlist_where_device_desc
import limusic.composeapp.generated.resources.new_playlist_where_youtube
import limusic.composeapp.generated.resources.new_playlist_where_youtube_desc
import limusic.composeapp.generated.resources.playlist_name
import limusic.composeapp.generated.resources.spotify_import_by
import limusic.composeapp.generated.resources.spotify_import_cancelled_title
import limusic.composeapp.generated.resources.spotify_import_choose_file
import limusic.composeapp.generated.resources.spotify_import_continue
import limusic.composeapp.generated.resources.spotify_import_copied
import limusic.composeapp.generated.resources.spotify_import_copy_missing
import limusic.composeapp.generated.resources.spotify_import_create
import limusic.composeapp.generated.resources.spotify_import_create_many
import limusic.composeapp.generated.resources.spotify_import_creating_progress
import limusic.composeapp.generated.resources.spotify_import_creating_title
import limusic.composeapp.generated.resources.spotify_import_data_desc
import limusic.composeapp.generated.resources.spotify_import_data_step_pick
import limusic.composeapp.generated.resources.spotify_import_data_step_request
import limusic.composeapp.generated.resources.spotify_import_data_step_wait
import limusic.composeapp.generated.resources.spotify_import_data_title
import limusic.composeapp.generated.resources.spotify_import_desc
import limusic.composeapp.generated.resources.spotify_import_device_only
import limusic.composeapp.generated.resources.spotify_import_done
import limusic.composeapp.generated.resources.spotify_import_done_title
import limusic.composeapp.generated.resources.spotify_import_error_busy
import limusic.composeapp.generated.resources.spotify_import_error_cooldown
import limusic.composeapp.generated.resources.spotify_import_error_csv_columns
import limusic.composeapp.generated.resources.spotify_import_error_empty
import limusic.composeapp.generated.resources.spotify_import_error_gone
import limusic.composeapp.generated.resources.spotify_import_error_not_a_list
import limusic.composeapp.generated.resources.spotify_import_error_not_found
import limusic.composeapp.generated.resources.spotify_import_error_not_spotify
import limusic.composeapp.generated.resources.spotify_import_error_private
import limusic.composeapp.generated.resources.spotify_import_error_signed_out
import limusic.composeapp.generated.resources.spotify_import_error_spotify_changed
import limusic.composeapp.generated.resources.spotify_import_error_unreadable
import limusic.composeapp.generated.resources.spotify_import_eta
import limusic.composeapp.generated.resources.spotify_import_failed_hint
import limusic.composeapp.generated.resources.spotify_import_failed_title
import limusic.composeapp.generated.resources.spotify_import_imported_from
import limusic.composeapp.generated.resources.spotify_import_keep_browsing_hint
import limusic.composeapp.generated.resources.spotify_import_keep_browsing_hint_ios
import limusic.composeapp.generated.resources.spotify_import_keep_updated
import limusic.composeapp.generated.resources.spotify_import_keep_updated_desc
import limusic.composeapp.generated.resources.spotify_import_keep_updated_line
import limusic.composeapp.generated.resources.spotify_import_keep_updated_short
import limusic.composeapp.generated.resources.spotify_import_left_out
import limusic.composeapp.generated.resources.spotify_import_link_desc
import limusic.composeapp.generated.resources.spotify_import_link_hint
import limusic.composeapp.generated.resources.spotify_import_link_title
import limusic.composeapp.generated.resources.spotify_import_liked_songs
import limusic.composeapp.generated.resources.spotify_import_liked_songs_playlist
import limusic.composeapp.generated.resources.spotify_import_many_lists
import limusic.composeapp.generated.resources.spotify_import_matched
import limusic.composeapp.generated.resources.spotify_import_matching_title
import limusic.composeapp.generated.resources.spotify_import_no_candidates
import limusic.composeapp.generated.resources.spotify_import_not_found
import limusic.composeapp.generated.resources.spotify_import_not_on_ytm
import limusic.composeapp.generated.resources.spotify_import_nothing_here
import limusic.composeapp.generated.resources.spotify_import_open
import limusic.composeapp.generated.resources.spotify_import_pace_hint
import limusic.composeapp.generated.resources.spotify_import_paste
import limusic.composeapp.generated.resources.spotify_import_paste_link_hint
import limusic.composeapp.generated.resources.spotify_import_progress
import limusic.composeapp.generated.resources.spotify_import_request_data
import limusic.composeapp.generated.resources.spotify_import_result_missing
import limusic.composeapp.generated.resources.spotify_import_review_desc
import limusic.composeapp.generated.resources.spotify_import_review_title
import limusic.composeapp.generated.resources.spotify_import_search_ytm
import limusic.composeapp.generated.resources.spotify_import_select_all
import limusic.composeapp.generated.resources.spotify_import_select_none
import limusic.composeapp.generated.resources.spotify_import_skip
import limusic.composeapp.generated.resources.spotify_import_songs_count
import limusic.composeapp.generated.resources.spotify_import_start
import limusic.composeapp.generated.resources.spotify_import_start_over
import limusic.composeapp.generated.resources.spotify_import_stop
import limusic.composeapp.generated.resources.spotify_import_tab_check
import limusic.composeapp.generated.resources.spotify_import_tab_matched
import limusic.composeapp.generated.resources.spotify_import_tab_missing
import limusic.composeapp.generated.resources.spotify_import_title
import limusic.composeapp.generated.resources.spotify_import_to_check
import limusic.composeapp.generated.resources.spotify_import_truncated
import limusic.composeapp.generated.resources.spotify_import_try_again
import limusic.composeapp.generated.resources.spotify_import_update
import limusic.composeapp.generated.resources.spotify_import_update_done
import limusic.composeapp.generated.resources.spotify_import_update_none
import limusic.composeapp.generated.resources.spotify_import_updating
import limusic.composeapp.generated.resources.spotify_import_waiting
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import com.simohypers.limusic.expect.formatLocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** A unix second as the local clock time, for "carries on at" and "paused until". */
internal fun clockTime(unix: Long): String =
    Instant.fromEpochSeconds(unix).toLocalDateTime(TimeZone.currentSystemDefault()).let { formatLocalTime(it.hour, it.minute) }

/** An import error code as a string resource and its argument; null for a message that isn't a code. */
internal fun spotifyErrorRes(code: String): Pair<StringResource, String?>? =
    when {
        code.startsWith("cooldown:") -> Res.string.spotify_import_error_cooldown to clockTime(code.substringAfter(':').toLongOrNull() ?: 0)
        code == "not_spotify" -> Res.string.spotify_import_error_not_spotify to null
        code == "private" -> Res.string.spotify_import_error_private to null
        code == "not_a_list" -> Res.string.spotify_import_error_not_a_list to null
        code == "empty" -> Res.string.spotify_import_error_empty to null
        code == "unreadable" -> Res.string.spotify_import_error_unreadable to null
        code == "csv_columns" -> Res.string.spotify_import_error_csv_columns to null
        code == "spotify_changed" -> Res.string.spotify_import_error_spotify_changed to null
        code == "busy" -> Res.string.spotify_import_error_busy to null
        code == "gone" -> Res.string.spotify_import_error_gone to null
        code == "not_found" -> Res.string.spotify_import_error_not_found to null
        code == "signed_out" -> Res.string.spotify_import_error_signed_out to null
        else -> null
    }

/** An import error code in words; anything that isn't a code goes through as it came. */
@Composable
internal fun spotifyErrorText(code: String): String {
    val (res, arg) = spotifyErrorRes(code) ?: return code
    return if (arg != null) stringResource(res, arg) else stringResource(res)
}

private suspend fun spotifyErrorWords(code: String): String {
    val (res, arg) = spotifyErrorRes(code) ?: return code
    return if (arg != null) getString(res, arg) else getString(res)
}

private fun codeOf(e: Throwable) = (e as? SpotifyError)?.code ?: e.message ?: e.toString()

@Composable
private fun listName(
    kind: ListKind,
    name: String,
) = if (kind == ListKind.LIKED) stringResource(Res.string.spotify_import_liked_songs) else name

private fun minutesSeconds(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

@Composable
fun SpotifyImportScreen(
    innerPadding: PaddingValues,
    navController: NavController,
    link: String?,
    viewModel: SpotifyImportViewModel = koinViewModel(),
) {
    val snap by viewModel.state.collectAsStateWithLifecycle()
    val preview by viewModel.preview.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()

    LaunchedEffect(link) { if (!link.isNullOrBlank()) viewModel.openLink(link) }
    LaunchedEffect(snap?.phase) { if (snap?.phase == Phase.REVIEW) viewModel.refreshRows() }

    // A finished update from a playlist's page isn't this screen's business.
    val job = snap?.takeIf { it.update == null || it.running }
    // Something read and nothing running: it can be thrown away from the bar.
    val canStartOver = job?.phase == Phase.REVIEW || (job == null && preview != null)

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        SettingTopBar(
            title = stringResource(Res.string.spotify_import_title),
            onBack = { navController.navigateUp() },
            actions = {
                if (canStartOver) {
                    TextButton(onClick = viewModel::startOver) { Text(stringResource(Res.string.spotify_import_start_over)) }
                }
            },
        )
        val step = job?.phase?.name ?: if (preview != null) "PREVIEW" else "SOURCE"
        Crossfade(step, Modifier.weight(1f).padding(bottom = innerPadding.calculateBottomPadding())) { at ->
            // Read inside: the page fading out may already see the next state.
            val p = preview
            when {
                at == "SOURCE" -> SourceView(link, busy, error, viewModel)
                at == "PREVIEW" && p != null -> PreviewView(p, busy, error, viewModel)
                job != null && job.phase.name == at -> JobView(job, viewModel, navController, error)
            }
        }
    }
}

// --- pieces ------------------------------------------------------------------------------------

// iOS has no background service like Android's SpotifyImportService: the import keeps going while Limusic is open, not behind it.
private val keepBrowsingHint
    get() = if (getPlatform() == Platform.iOS) Res.string.spotify_import_keep_browsing_hint_ios else Res.string.spotify_import_keep_browsing_hint

@Composable
private fun Hint(
    text: String,
    modifier: Modifier = Modifier,
    align: TextAlign? = null,
) = Text(text, modifier, style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align)

@Composable
private fun ErrorLine(code: String?) {
    if (code != null) Text(spotifyErrorText(code), style = typo().bodySmall, color = MaterialTheme.colorScheme.error)
}

/** A filled button at full width and the app's 48dp, its label in the button's own colour. */
@Composable
private fun WideButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    Button(onClick = onClick, enabled = enabled && !loading, modifier = Modifier.fillMaxWidth().height(48.dp)) {
        if (loading) LimusicLoader(Modifier.size(20.dp), color = LocalContentColor.current) else Text(text, color = LocalContentColor.current)
    }
}

@Composable
private fun WideOutlinedButton(
    text: String,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().height(48.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text)
    }
}

/** A card's opening: its icon in the accent circle, a title and the text under it, never cut. */
@Composable
private fun CardHeading(
    icon: ImageVector,
    title: String,
    line: String,
) {
    Row {
        RoundIcon(icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Text(title, style = typo().labelMedium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Hint(line)
        }
    }
}

/** A quiet note: a small icon and a few lines beside it. */
@Composable
private fun Note(
    icon: ImageVector,
    vararg lines: String,
) {
    SettingCard {
        Row(Modifier.padding(14.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { lines.forEach { Hint(it) } }
        }
    }
}

/** A cover, or for none a tile with what the list is: a heart for Liked Songs, notes for the rest. */
@Composable
private fun Cover(
    url: String?,
    size: Dp,
    radius: Dp = 8.dp,
    liked: Boolean = false,
) {
    Box(
        Modifier.size(size).clip(rounded(radius)).background(
            if (liked) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
        contentAlignment = Alignment.Center,
    ) {
        if (!url.isNullOrEmpty()) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(
                if (liked) LimusicIcons.Favorite else LimusicIcons.QueueMusic,
                null,
                Modifier.size(size * 0.42f),
                tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TierIcon(
    tier: Tier,
    size: Dp = 18.dp,
) {
    val (icon, tint) =
        when (tier) {
            Tier.MATCHED -> LimusicIcons.CheckCircle to MaterialTheme.colorScheme.primary
            Tier.CHECK -> LimusicIcons.Error to MaterialTheme.colorScheme.onSurface
            Tier.MISSING -> LimusicIcons.Close to MaterialTheme.colorScheme.onSurfaceVariant
            Tier.PENDING -> return
        }
    Icon(icon, null, Modifier.size(size), tint = tint)
}

/** The page's verdict: a large icon on a soft circle of its colour. */
@Composable
private fun StatusIcon(
    icon: ImageVector,
    tint: Color,
) {
    Box(Modifier.size(72.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(34.dp), tint = tint)
    }
}

@Composable
private fun ThickProgress(progress: Float) {
    val accent = MaterialTheme.colorScheme.primary
    LinearProgressIndicator(
        progress = { progress },
        modifier = Modifier.fillMaxWidth().height(8.dp),
        color = accent,
        trackColor = accent.copy(alpha = 0.16f),
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) { content() }
}

// --- where from --------------------------------------------------------------------------------

@Composable
private fun SourceView(
    link: String?,
    busy: Boolean,
    error: String?,
    viewModel: SpotifyImportViewModel,
) {
    // The link itself, not the sentence the Spotify app's share wraps it in.
    var text by remember {
        mutableStateOf(link?.let { SpotifyReader.parseLink(it) }?.let { (kind, id) -> SpotifyReader.shareUrl(kind, id) }.orEmpty())
    }
    // Which card the error and the spinner belong to.
    var fromFile by remember { mutableStateOf(false) }
    val picker =
        filePickerResult { uri ->
            if (uri != null) {
                fromFile = true
                viewModel.readFile(uri)
            }
        }
    val clipboard = LocalClipboardManager.current
    val submit = {
        if (text.isNotBlank() && !busy) {
            fromFile = false
            viewModel.readLink(text)
        }
    }
    val edit = { value: String ->
        text = value
        viewModel.clearError()
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            HeaderIcon(LimusicIcons.Spotify)
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(Res.string.spotify_import_desc),
                style = typo().bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }

        SettingCard {
            Column(Modifier.padding(16.dp)) {
                CardHeading(LimusicIcons.Link, stringResource(Res.string.spotify_import_link_title), stringResource(Res.string.spotify_import_link_desc))
                Spacer(Modifier.height(16.dp))
                val linkError = error.takeIf { !fromFile }
                OutlinedTextField(
                    value = text,
                    onValueChange = edit,
                    singleLine = true,
                    placeholder = { Text(stringResource(Res.string.spotify_import_link_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    shape = rounded(12.dp),
                    isError = linkError != null,
                    supportingText = linkError?.let { { Text(spotifyErrorText(it)) } },
                    trailingIcon = {
                        // Empty: one tap pastes what Spotify's Copy link put there. Filled: clears.
                        if (text.isEmpty()) {
                            IconButton(onClick = { clipboard.getText()?.text?.trim()?.let(edit) }) {
                                Icon(LimusicIcons.ContentPaste, stringResource(Res.string.spotify_import_paste), Modifier.size(20.dp))
                            }
                        } else {
                            IconButton(onClick = { edit("") }) { Icon(LimusicIcons.Close, null, Modifier.size(20.dp)) }
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                WideButton(stringResource(Res.string.spotify_import_continue), submit, enabled = text.isNotBlank(), loading = busy && !fromFile)
            }
        }

        SettingCard {
            Column(Modifier.padding(16.dp)) {
                CardHeading(LimusicIcons.UploadFile, stringResource(Res.string.spotify_import_data_title), stringResource(Res.string.spotify_import_data_desc))
                Spacer(Modifier.height(18.dp))
                Step(1, stringResource(Res.string.spotify_import_data_step_request)) {
                    FilledTonalButton(
                        onClick = { openUrl("https://www.spotify.com/account/privacy/") },
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                        modifier = Modifier.padding(top = 8.dp),
                    ) {
                        Text(stringResource(Res.string.spotify_import_request_data), color = LocalContentColor.current)
                        Spacer(Modifier.width(8.dp))
                        Icon(LimusicIcons.OpenInNew, null, Modifier.size(16.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Step(2, stringResource(Res.string.spotify_import_data_step_wait))
                Spacer(Modifier.height(14.dp))
                Step(3, stringResource(Res.string.spotify_import_data_step_pick))
                Spacer(Modifier.height(16.dp))
                WideButton(stringResource(Res.string.spotify_import_choose_file), { picker.launch() }, enabled = !busy, loading = busy && fromFile)
                if (fromFile && error != null) {
                    Spacer(Modifier.height(8.dp))
                    ErrorLine(error)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** A numbered step, as Devices draws its pairing steps, with room under the text for a button. */
@Composable
private fun Step(
    number: Int,
    text: String,
    below: @Composable () -> Unit = {},
) {
    Row {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("$number", style = typo().labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(top = 2.dp)) {
            Text(text, style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            below()
        }
    }
}

// --- what was read -----------------------------------------------------------------------------

@Composable
private fun PreviewView(
    lists: List<ListPreview>,
    busy: Boolean,
    error: String?,
    viewModel: SpotifyImportViewModel,
) {
    val picked = remember(lists) { mutableStateListOf<Int>().apply { addAll(lists.indices) } }
    val songs = picked.sumOf { lists[it].count }
    Column(Modifier.fillMaxSize()) {
        if (lists.size == 1) {
            val l = lists[0]
            // Centred while it fits, scrolled when it doesn't.
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(16.dp))
                Cover(l.cover, 200.dp, 16.dp, liked = l.kind == ListKind.LIKED)
                Spacer(Modifier.height(20.dp))
                Text(
                    listName(l.kind, l.name),
                    style = typo().headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    listOfNotNull(
                        l.owner?.let { stringResource(Res.string.spotify_import_by, it) },
                        stringResource(Res.string.spotify_import_songs_count, l.count),
                    ).joinToString(" · "),
                    style = typo().bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (l.truncated) {
                    Spacer(Modifier.height(20.dp))
                    Note(LimusicIcons.Info, stringResource(Res.string.spotify_import_truncated))
                }
                Spacer(Modifier.height(16.dp))
            }
            }
        } else {
            val all = picked.size == lists.size
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(Res.string.spotify_import_songs_count, songs),
                    style = typo().labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    picked.clear()
                    if (!all) picked.addAll(lists.indices)
                }) { Text(stringResource(if (all) Res.string.spotify_import_select_none else Res.string.spotify_import_select_all)) }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
                itemsIndexed(lists) { i, l ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(rounded(12.dp))
                            .toggleable(value = i in picked, role = Role.Checkbox) { if (it) picked.add(i) else picked.remove(i) }
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(l.cover, 52.dp, liked = l.kind == ListKind.LIKED)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                listName(l.kind, l.name),
                                style = typo().labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Hint(stringResource(Res.string.spotify_import_songs_count, l.count))
                        }
                        Checkbox(checked = i in picked, onCheckedChange = null)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ErrorLine(error)
            Hint(stringResource(Res.string.spotify_import_pace_hint), Modifier.fillMaxWidth(), TextAlign.Center)
            WideButton(stringResource(Res.string.spotify_import_start, songs), { viewModel.start(picked.sorted()) }, enabled = picked.isNotEmpty(), loading = busy)
        }
    }
}

// --- the import --------------------------------------------------------------------------------

@Composable
private fun JobView(
    s: Snapshot,
    viewModel: SpotifyImportViewModel,
    navController: NavController,
    error: String?,
) {
    when (s.phase) {
        Phase.MATCHING -> MatchingView(s, viewModel)
        Phase.REVIEW -> ReviewView(s, viewModel, error)
        Phase.CREATING ->
            Centered {
                LimusicLoader(Modifier.size(48.dp))
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.spotify_import_creating_title), style = typo().titleLarge, color = MaterialTheme.colorScheme.onBackground)
                if (s.update == null) Hint(stringResource(Res.string.spotify_import_creating_progress, s.step.first, s.step.second))
                Spacer(Modifier.height(4.dp))
                ThickProgress(if (s.step.second == 0) 0f else s.step.first.toFloat() / s.step.second)
                Spacer(Modifier.height(4.dp))
                Hint(stringResource(keepBrowsingHint), align = TextAlign.Center)
            }
        Phase.DONE -> DoneView(s, viewModel, navController)
        Phase.FAILED ->
            Centered {
                StatusIcon(LimusicIcons.Error, MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.spotify_import_failed_title), style = typo().titleLarge, color = MaterialTheme.colorScheme.onBackground)
                s.message?.let {
                    Text(spotifyErrorText(it), style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                }
                Hint(stringResource(Res.string.spotify_import_failed_hint), align = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                if (s.update == null) WideButton(stringResource(Res.string.spotify_import_try_again), viewModel::tryAgain)
                TextButton(onClick = viewModel::startOver) { Text(stringResource(Res.string.spotify_import_start_over)) }
            }
        Phase.CANCELLED ->
            Centered {
                StatusIcon(LimusicIcons.Close, MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(Res.string.spotify_import_cancelled_title), style = typo().titleLarge, color = MaterialTheme.colorScheme.onBackground)
                Hint(stringResource(Res.string.spotify_import_failed_hint), align = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                WideButton(stringResource(Res.string.spotify_import_start_over), viewModel::startOver)
            }
    }
    if (s.phase != Phase.REVIEW && error != null && s.phase != Phase.FAILED) {
        Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.BottomCenter) { ErrorLine(error) }
    }
}

@Composable
private fun MatchingView(
    s: Snapshot,
    viewModel: SpotifyImportViewModel,
) {
    // The ETA from this screen's own measurement: cached rows land at once, so the pace is only
    // known once searches have run for a while.
    val start = remember(s.gen) { mutableStateOf<Pair<Long, Int>?>(null) }
    LaunchedEffect(s.gen, s.done) {
        if (start.value == null && s.done > 0) start.value = kotlin.time.Clock.System.now().toEpochMilliseconds() to s.done
    }
    val eta =
        start.value?.let { (t0, d0) ->
            val did = s.done - d0
            if (did < 5) null else ((kotlin.time.Clock.System.now().toEpochMilliseconds() - t0) / did * (s.total - s.done) / 60_000).toInt() + 1
        }
    val single = s.lists.singleOrNull()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.padding(top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(single?.cover, 56.dp, 10.dp, liked = single?.kind == ListKind.LIKED)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.spotify_import_matching_title), style = typo().titleMedium, color = MaterialTheme.colorScheme.onBackground)
                Hint(single?.let { listName(it.kind, it.name) } ?: stringResource(Res.string.spotify_import_songs_count, s.total))
            }
        }
        SettingCard {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        stringResource(Res.string.spotify_import_progress, s.done, s.total),
                        style = typo().headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    eta?.let { Hint(stringResource(Res.string.spotify_import_eta, it), Modifier.padding(bottom = 4.dp)) }
                }
                Spacer(Modifier.height(12.dp))
                ThickProgress(if (s.total == 0) 0f else s.done.toFloat() / s.total)
                Spacer(Modifier.height(14.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TierCount(Tier.MATCHED, stringResource(Res.string.spotify_import_matched, s.matched))
                    TierCount(Tier.CHECK, stringResource(Res.string.spotify_import_to_check, s.check))
                    TierCount(Tier.MISSING, stringResource(Res.string.spotify_import_not_found, s.missing))
                }
            }
        }
        s.waitingUntil?.let { Note(LimusicIcons.AvTimer, stringResource(Res.string.spotify_import_waiting, clockTime(it))) }
        if (s.recent.isNotEmpty()) {
            SettingCard {
                Column(Modifier.padding(vertical = 6.dp)) {
                    s.recent.forEach { r ->
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Cover(r.thumbnail, 40.dp, 6.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.title, style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(r.artists, style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.width(8.dp))
                            TierIcon(r.tier)
                        }
                    }
                }
            }
        }
        if (!s.auto) {
            Note(LimusicIcons.Info, stringResource(keepBrowsingHint), stringResource(Res.string.spotify_import_pace_hint))
            Spacer(Modifier.height(4.dp))
            WideOutlinedButton(stringResource(Res.string.spotify_import_stop), onClick = viewModel::stop)
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun TierCount(
    tier: Tier,
    text: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TierIcon(tier, 16.dp)
        Spacer(Modifier.width(6.dp))
        Hint(text)
    }
}

// --- review ------------------------------------------------------------------------------------

@Composable
private fun ReviewView(
    s: Snapshot,
    viewModel: SpotifyImportViewModel,
    error: String?,
) {
    val rows by viewModel.rows.collectAsStateWithLifecycle()
    val sharedViewModel: SharedViewModel = koinInject()
    val loggedIn by sharedViewModel.getYouTubeLoggedIn().collectAsStateWithLifecycle(initialValue = DataStoreManager.FALSE)
    val signedIn = loggedIn == DataStoreManager.TRUE
    var tab by remember { mutableStateOf(if (s.check > 0) Tier.CHECK else if (s.missing > 0) Tier.MISSING else Tier.MATCHED) }
    var editing by remember { mutableStateOf<ReviewRow?>(null) }
    var creating by remember { mutableStateOf(false) }
    val single = s.lists.size == 1
    val createLabel = if (single) stringResource(Res.string.spotify_import_create) else stringResource(Res.string.spotify_import_create_many, s.lists.size)

    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    Text(stringResource(Res.string.spotify_import_review_title), style = typo().titleLarge, color = MaterialTheme.colorScheme.onBackground)
                    Spacer(Modifier.height(4.dp))
                    Hint(stringResource(Res.string.spotify_import_review_desc, s.matched + s.check, s.total))
                }
            }
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Chip(isSelected = tab == Tier.CHECK, text = stringResource(Res.string.spotify_import_tab_check, s.check)) { tab = Tier.CHECK }
                    Chip(isSelected = tab == Tier.MISSING, text = stringResource(Res.string.spotify_import_tab_missing, s.missing)) { tab = Tier.MISSING }
                    Chip(isSelected = tab == Tier.MATCHED, text = stringResource(Res.string.spotify_import_tab_matched, s.matched)) { tab = Tier.MATCHED }
                }
            }
            val shown = rows[tab].orEmpty()
            if (shown.isEmpty()) item { Hint(stringResource(Res.string.spotify_import_nothing_here), Modifier.fillMaxWidth().padding(32.dp), TextAlign.Center) }
            items(shown, key = { it.key }) { r -> ReviewItem(r) { editing = r } }
        }
        // Always in reach: a review can run to thousands of rows.
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!creating) ErrorLine(error)
            WideButton(createLabel, { creating = true })
        }
    }
    if (creating) CreateSheet(s, signedIn, createLabel, error, viewModel) { creating = false }
    editing?.let { r -> PickSheet(r, viewModel) { editing = null } }
}

/** Where the playlists go and what they're called, then Create. */
@Composable
private fun CreateSheet(
    s: Snapshot,
    signedIn: Boolean,
    title: String,
    error: String?,
    viewModel: SpotifyImportViewModel,
    onDismiss: () -> Unit,
) {
    val single = s.lists.size == 1
    val likedName = stringResource(Res.string.spotify_import_liked_songs_playlist)
    val firstName = s.lists.firstOrNull()?.let { if (it.kind == ListKind.LIKED) likedName else it.name }.orEmpty()
    var name by remember(s.gen) { mutableStateOf(firstName) }
    var onYouTube by remember(signedIn) { mutableStateOf(signedIn) }
    var auto by remember { mutableStateOf(false) }
    SettingSheet(title = title, onDismiss = onDismiss) { colors ->
        if (single) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(Res.string.playlist_name)) },
                singleLine = true,
                shape = rounded(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(stringResource(Res.string.spotify_import_many_lists, s.lists.size), style = typo().bodySmall, color = colors.subtitle)
        }
        if (signedIn) {
            WhereOption(
                icon = LimusicIcons.Cloud,
                title = stringResource(Res.string.new_playlist_where_youtube),
                description = stringResource(Res.string.new_playlist_where_youtube_desc),
                selected = onYouTube,
                colors = colors,
            ) { onYouTube = true }
            WhereOption(
                icon = LimusicIcons.Smartphone,
                title = stringResource(Res.string.new_playlist_where_device),
                description = stringResource(Res.string.new_playlist_where_device_desc),
                selected = !onYouTube,
                colors = colors,
            ) { onYouTube = false }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(LimusicIcons.Smartphone, null, tint = colors.subtitle, modifier = Modifier.size(16.dp))
                Text(stringResource(Res.string.spotify_import_device_only), style = typo().bodySmall, color = colors.subtitle)
            }
        }
        if (s.lists.any { it.linked }) {
            Row(
                Modifier.fillMaxWidth().clip(rounded(12.dp)).toggleable(value = auto, role = Role.Switch) { auto = it }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(Res.string.spotify_import_keep_updated), style = typo().bodyMedium, color = colors.content)
                    Text(stringResource(Res.string.spotify_import_keep_updated_desc), style = typo().bodySmall, color = colors.subtitle)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = auto, onCheckedChange = null)
            }
        }
        ErrorLine(error)
        WideButton(
            title,
            {
                val names = HashMap<Int, String>()
                if (single) {
                    names[0] = name
                } else {
                    s.lists.indexOfFirst { it.kind == ListKind.LIKED }.takeIf { it >= 0 }?.let { names[it] = likedName }
                }
                viewModel.create(names, local = !onYouTube, auto = auto)
            },
            enabled = !single || name.isNotBlank(),
        )
    }
}

@Composable
private fun ReviewItem(
    r: ReviewRow,
    onClick: () -> Unit,
) {
    val pick = r.pick
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left out or not found: stepped back, still there to pick.
        Row(Modifier.weight(1f).alpha(if (pick == null) 0.6f else 1f), verticalAlignment = Alignment.CenterVertically) {
            Cover(pick?.thumbnail, 48.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, style = typo().bodyMedium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(r.artists, style = typo().bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        pick != null -> "→ ${pick.title} · ${pick.artistLine}"
                        r.tier == Tier.MISSING && r.candidates.isNotEmpty() -> stringResource(Res.string.spotify_import_left_out)
                        else -> stringResource(Res.string.spotify_import_not_on_ytm)
                    },
                    style = typo().bodySmall,
                    color = if (pick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(LimusicIcons.Edit, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One Spotify track: its suggestions, a search of YouTube Music (or a pasted link), or Leave out. */
@Composable
private fun PickSheet(
    r: ReviewRow,
    viewModel: SpotifyImportViewModel,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("${r.title} ${r.artists.substringBefore(',')}".trim()) }
    var results by remember { mutableStateOf<List<Pick>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val search = {
        if (query.isNotBlank() && !searching) {
            searching = true
            failed = null
            scope.launch {
                viewModel
                    .search(query)
                    .onSuccess { results = it }
                    .onFailure { failed = codeOf(it) }
                searching = false
            }
        }
    }
    SettingSheet(title = r.title, onDismiss = onDismiss) { colors ->
        // What Spotify has, to hold the suggestions against.
        Text(
            listOfNotNull(r.artists, r.album, r.durationMs?.let { minutesSeconds((it / 1000).toInt()) }).joinToString(" · "),
            style = typo().bodySmall,
            color = colors.subtitle,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(Res.string.spotify_import_search_ytm)) },
            singleLine = true,
            shape = rounded(12.dp),
            supportingText = { Text(failed?.let { spotifyErrorText(it) } ?: stringResource(Res.string.spotify_import_paste_link_hint)) },
            isError = failed != null,
            trailingIcon = {
                if (searching) {
                    LimusicLoader(Modifier.size(20.dp))
                } else {
                    IconButton(onClick = { search() }, enabled = query.isNotBlank()) {
                        Icon(LimusicIcons.Search, stringResource(Res.string.spotify_import_search_ytm), Modifier.size(20.dp))
                    }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            modifier = Modifier.fillMaxWidth(),
        )
        val shown = results ?: r.candidates
        if (shown.isEmpty()) {
            Text(stringResource(Res.string.spotify_import_no_candidates), style = typo().bodySmall, color = colors.subtitle)
        } else {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(shown, key = { it.id }) { p ->
                    val current = p.id == r.pick?.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(rounded(10.dp))
                            .clickable {
                                viewModel.pick(r.key, p)
                                onDismiss()
                            }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(p.thumbnail, 44.dp, 6.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                p.title,
                                style = typo().bodyMedium,
                                color = if (current) MaterialTheme.colorScheme.primary else colors.content,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(p.artistLine, p.duration?.let(::minutesSeconds)).joinToString(" · "),
                                style = typo().bodySmall,
                                color = colors.subtitle,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (current) Icon(LimusicIcons.Check, null, Modifier.padding(start = 8.dp).size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        WideOutlinedButton(stringResource(Res.string.spotify_import_skip)) {
            viewModel.pick(r.key, null)
            onDismiss()
        }
    }
}

// --- done --------------------------------------------------------------------------------------

@Composable
private fun DoneView(
    s: Snapshot,
    viewModel: SpotifyImportViewModel,
    navController: NavController,
) {
    var copied by remember { mutableStateOf<Int?>(null) }
    // Leaving puts the import away (the view model's onCleared), so the next visit starts fresh.
    val open = { r: ListResult ->
        val localId = r.id.takeIf { r.local }?.removePrefix(SpotifyImport.LOCAL_PREFIX)?.toLongOrNull()
        val pop: NavOptionsBuilder.() -> Unit = { popUpTo<SpotifyImportDestination> { inclusive = true } }
        if (localId != null) {
            navController.navigate(LocalPlaylistDestination(localId), pop)
        } else {
            navController.navigate(PlaylistDestination(playlistId = "VL${r.id.removePrefix("VL")}", isYourYouTubePlaylist = true), pop)
        }
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    StatusIcon(LimusicIcons.Check, MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(Res.string.spotify_import_done_title), style = typo().titleLarge, color = MaterialTheme.colorScheme.onBackground)
                }
            }
            items(s.results) { r ->
                SettingCard {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(Res.string.spotify_import_open)) { open(r) }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(r.cover, 52.dp, liked = r.kind == ListKind.LIKED)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                listName(r.kind, r.name),
                                style = typo().labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Hint(
                                listOfNotNull(
                                    stringResource(Res.string.spotify_import_songs_count, r.added),
                                    r.missing.takeIf { it > 0 }?.let { stringResource(Res.string.spotify_import_result_missing, it) },
                                ).joinToString(" · "),
                            )
                        }
                        Icon(LimusicIcons.ArrowForwardIos, null, Modifier.padding(start = 8.dp).size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (s.results.any { it.missing > 0 }) {
                item {
                    Spacer(Modifier.height(8.dp))
                    WideOutlinedButton(
                        copied?.let { stringResource(Res.string.spotify_import_copied, it) } ?: stringResource(Res.string.spotify_import_copy_missing),
                        LimusicIcons.ContentCopy,
                    ) {
                        val (n, text) = viewModel.missingText()
                        copyToClipboard("Missing songs", text)
                        copied = n
                    }
                }
            }
        }
        Box(Modifier.padding(16.dp)) { WideButton(stringResource(Res.string.spotify_import_done), { navController.navigateUp() }) }
    }
}

// --- on an imported playlist -------------------------------------------------------------------

/**
 * The Spotify mark in an imported playlist's button pill. It opens Update from Spotify and the
 * Keep up to date switch, and turns into a spinner while an update runs. Draws nothing on a
 * playlist that didn't come from a Spotify link. [onUpdated] reloads the page after an update
 * changed it.
 */
@Composable
fun SpotifySourceButton(
    playlistId: String,
    onUpdated: () -> Unit = {},
) {
    val import: SpotifyImport = koinInject()
    var info by remember(playlistId) { mutableStateOf<SourceInfo?>(null) }
    LaunchedEffect(playlistId) { info = import.sourceInfo(playlistId) }
    val source = info ?: return
    val sharedViewModel: SharedViewModel = koinInject()
    val snap by import.state.collectAsStateWithLifecycle()
    val mine = snap?.takeIf { it.update?.removePrefix("VL") == playlistId.removePrefix("VL") }
    val running = mine?.running == true
    var sheet by remember { mutableStateOf(false) }
    // What the last update did, in words.
    var outcome by remember(playlistId) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    // The sheet shows it; closed, a toast does.
    val tell = { words: String ->
        outcome = words
        if (!sheet) sharedViewModel.makeToast(words)
    }
    // This playlist's update finished: say what it did, reload when it changed something, and put
    // it away so the next one can start.
    LaunchedEffect(mine?.phase) {
        val s = mine ?: return@LaunchedEffect
        if (s.running) return@LaunchedEffect
        val r = s.results.firstOrNull()
        if (r != null && (r.added > 0 || r.removed > 0)) onUpdated()
        if (s.auto) return@LaunchedEffect
        import.cancel()
        tell(
            when {
                s.phase == Phase.FAILED -> spotifyErrorWords(s.message ?: getString(Res.string.spotify_import_failed_title))
                r == null || (r.added == 0 && r.removed == 0) -> getString(Res.string.spotify_import_update_none)
                else -> getString(Res.string.spotify_import_update_done, r.added, r.removed)
            },
        )
    }

    val ink = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(40.dp).clip(CircleShape).clickable { sheet = true }, contentAlignment = Alignment.Center) {
        Crossfade(running) { busy ->
            if (busy) {
                val progress = mine?.takeIf { it.phase == Phase.MATCHING && it.total > 0 }?.let { it.done.toFloat() / it.total }
                if (progress != null) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.size(24.dp),
                        color = ink,
                        trackColor = ink.copy(alpha = 0.24f),
                        strokeWidth = 3.dp,
                    )
                } else {
                    CircularProgressIndicator(Modifier.size(24.dp), color = ink, strokeWidth = 3.dp)
                }
            } else {
                Icon(LimusicIcons.Spotify, stringResource(Res.string.spotify_import_imported_from), Modifier.size(22.dp), tint = ink)
            }
        }
    }

    if (sheet) {
        MenuSheet({ sheet = false }) { _ ->
            val colors = rememberSurfaceDarkColors()
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(LimusicIcons.Spotify, null, Modifier.size(28.dp), tint = colors.content)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(Res.string.spotify_import_imported_from), style = typo().labelMedium, color = colors.content)
            }
            ActionButton(
                icon = LimusicIcons.Sync,
                text = Res.string.spotify_import_update,
                enable = !running,
                subtitle = if (running) stringResource(Res.string.spotify_import_updating) else outcome,
            ) {
                outcome = null
                scope.launch { runCatching { import.update(playlistId) }.onFailure { tell(spotifyErrorWords(codeOf(it))) } }
            }
            ActionButton(
                icon = LimusicIcons.Update,
                text = Res.string.spotify_import_keep_updated_short,
                subtitle = stringResource(Res.string.spotify_import_keep_updated_line),
                trailing = { Switch(checked = source.auto, onCheckedChange = null) },
            ) {
                scope.launch {
                    runCatching { import.setAuto(playlistId, !source.auto) }
                    info = import.sourceInfo(playlistId)
                }
            }
        }
    }
}
