package com.simohypers.limusic.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.simohypers.limusic.domain.utils.AiFilter
import com.simohypers.limusic.domain.utils.AiList
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simohypers.limusic.ui.icon.Explicit
import com.simohypers.limusic.ui.icon.LimusicIcons
import com.simohypers.limusic.ui.theme.typo
import org.jetbrains.compose.resources.stringResource
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.ai
import limusic.composeapp.generated.resources.ai_hidden
import limusic.composeapp.generated.resources.ai_show
import com.simohypers.limusic.ui.icon.SmartToy
import org.jetbrains.compose.resources.pluralStringResource
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.TextButton

@Composable
fun ExplicitBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = LimusicIcons.Explicit,
            "Explicit",
            tint = Color.LightGray,
        )
    }
}

/** The AI filter as it stands; a row or card reading it recomposes when it changes. */
@Composable
fun aiFilter(): AiList = AiFilter.list.collectAsState().value ?: AiList.EMPTY

/** Desktop's AI chip, beside the explicit mark on a song, card or player the AI filter names. */
@Composable
fun AiBadge(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    Text(
        text = stringResource(Res.string.ai),
        color = color,
        style = typo().labelSmall.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold),
        maxLines = 1,
        modifier = modifier.background(color.copy(alpha = 0.12f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** The line after rows the AI filter folded away: how many, and Show (until the next search or visit). */
@Composable
fun AiFoldLine(
    hidden: Int,
    onShow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(LimusicIcons.SmartToy, contentDescription = null, tint = muted, modifier = Modifier.size(16.dp))
        Text(
            pluralStringResource(Res.plurals.ai_hidden, hidden, hidden),
            style = typo().bodySmall,
            color = muted,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
        TextButton(onClick = onShow) { Text(stringResource(Res.string.ai_show)) }
    }
}

/** Where the lists live and take reports (desktop's `ai.rs`). */
object AiLinks {
    const val AISLIST = "https://github.com/Override92/AiSList"
    const val SOUNDPROOF = "https://github.com/NuclearBlox/SoundProof-Dumps"

    /** AiSList's forms: a channel listed by mistake, and one it missed. */
    const val AISLIST_REMOVE = "https://github.com/Override92/AiSList/issues/new?template=removal-request.md"
    const val AISLIST_REPORT = "https://github.com/Override92/AiSList/issues/new?template=report-ai-channel.md"

    /** SoundProof takes reports on its extension's tracker. */
    const val SOUNDPROOF_ISSUES = "https://github.com/NuclearBlox/SoundProof-extension/issues/new"
}

@Preview(showBackground = true, backgroundColor = 0xFF000000)
@Composable
fun PreviewBadge() {
    Column {
        ExplicitBadge()
        AiBadge()
    }
}