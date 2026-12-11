// LocalFileSheet.kt
// "Change local file…": the files most like this song with how sure the match is and how far apart their
// lengths are, any file through Browse…, and Unlink. A choice made here always beats automatic matching.

package com.mochyy.mochymusic.ui.menu

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.locallink.Candidate
import com.mochyy.mochymusic.locallink.LocalLinkEntity
import com.mochyy.mochymusic.locallink.LocalLinks
import com.mochyy.mochymusic.locallink.SongQuery
import com.mochyy.mochymusic.ui.component.PopupSheetHandle
import com.mochyy.mochymusic.ui.component.PopupSheetState
import com.mochyy.mochymusic.ui.component.TopToaster
import com.mochyy.mochymusic.ui.player.menu.MenuRowSurface
import com.mochyy.mochymusic.ui.player.menu.MenuSheetSurface
import com.mochyy.mochymusic.ui.screens.search.SearchColors
import com.mochyy.mochymusic.ui.theme.RoundedCornerShape
import com.mochyy.mochymusic.utils.makeTimeString
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** over a song menu or a settings page; [onDone] runs once something was chosen */
fun PopupSheetState.showLocalFileSheet(song: SongQuery, onDone: () -> Unit = {}) {
    var sheet: PopupSheetHandle? = null
    sheet = showWithHandle {
        LocalFileChooser(song) {
            sheet?.dismiss()
            onDone()
        }
    }
}

/** the same chooser as a sheet of the player's own menu */
@Composable
fun LocalFileMenuSheet(song: SongQuery, onDismiss: () -> Unit) {
    MenuSheetSurface(onDismiss = onDismiss, halfDetent = 0.7f, fullDetent = 0.94f) { _ ->
        Column(
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            LocalFileChooser(song, onDone = onDismiss)
        }
    }
}

@Composable
fun ColumnScope.LocalFileChooser(song: SongQuery, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link by remember(song.songId) { LocalLinks.link(context, song.songId) }.collectAsState(initial = null)
    val candidates by produceState<List<Candidate>?>(initialValue = null, song) {
        value = runCatching { LocalLinks.candidates(context, song) }.getOrDefault(emptyList())
    }
    val linkedFileName by produceState<String?>(initialValue = null, link?.fileUri) {
        value = link?.fileUri?.let { LocalLinks.file(context, it) }?.let { it.name ?: it.title }
    }

    val browse = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            if (LocalLinks.choosePicked(context, song.songId, uri)) {
                TopToaster.show(text = context.getString(R.string.local_link_linked_toast, song.title), iconRes = R.drawable.check)
                onDone()
            } else {
                TopToaster.show(text = context.getString(R.string.local_link_pick_failed), iconRes = R.drawable.error)
            }
        }
    }

    Text(
        text = stringResource(R.string.local_link_sheet_title),
        color = SearchColors.Primary,
        fontSize = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
    )
    Text(
        text = buildString {
            append(song.title)
            if (song.artists.isNotEmpty()) append(" · ${song.artists.joinToString()}")
            if (song.durationSec > 0) append(" · ${makeTimeString(song.durationSec * 1000L)}")
        },
        color = SearchColors.Secondary,
        fontSize = 13.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = when {
            link == null || link?.linkKind == LocalLinkEntity.Kind.Unlinked -> stringResource(R.string.local_link_none)
            else -> stringResource(R.string.local_link_current, linkedFileName ?: "…")
        },
        color = SearchColors.Secondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
    Spacer(Modifier.height(14.dp))

    val list = candidates
    when {
        list == null -> SheetNote(stringResource(R.string.local_link_looking))
        list.isEmpty() -> SheetNote(stringResource(R.string.local_link_no_candidates))
        else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            list.forEach { candidate ->
                val isCurrent = candidate.file.uri == link?.fileUri && link?.linkKind != LocalLinkEntity.Kind.Unlinked
                CandidateRow(candidate, isCurrent) {
                    scope.launch {
                        LocalLinks.choose(context, song.songId, candidate.file.uri)
                        TopToaster.show(text = context.getString(R.string.local_link_linked_toast, song.title), iconRes = R.drawable.check)
                        onDone()
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(12.dp))
    ActionRow(stringResource(R.string.local_link_browse)) { browse.launch(arrayOf("audio/*")) }
    if (link != null && link?.linkKind != LocalLinkEntity.Kind.Unlinked) {
        Spacer(Modifier.height(6.dp))
        ActionRow(stringResource(R.string.local_link_unlink)) {
            scope.launch {
                LocalLinks.unlink(context, song.songId)
                TopToaster.show(text = context.getString(R.string.local_link_unlinked_toast, song.title), iconRes = R.drawable.check)
                onDone()
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
private fun CandidateRow(candidate: Candidate, isCurrent: Boolean, onPick: () -> Unit) {
    val file = candidate.file
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(if (isCurrent) Modifier.background(MenuRowSurface) else Modifier)
            .clickable(enabled = !isCurrent, role = Role.Button, onClick = onPick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.title,
                color = SearchColors.Primary,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(file.artist.ifBlank { null }, file.name).joinToString(" · "),
                color = SearchColors.Secondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(
                text = stringResource(R.string.local_link_score, (candidate.score * 100).roundToInt()),
                color = SearchColors.Primary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = durationHint(candidate.durationDiffSec, file.durationSec),
                color = SearchColors.Secondary,
                fontSize = 12.sp,
            )
        }
    }
}

/** "3:41 · ±0 s", "3:47 · +6 s": how much longer or shorter the file runs */
private fun durationHint(diff: Int, seconds: Int): String {
    val length = if (seconds > 0) makeTimeString(seconds * 1000L) else "–:––"
    val sign = when {
        diff > 0 -> "+"
        diff < 0 -> "−"
        else -> "±"
    }
    return "$length · $sign${kotlin.math.abs(diff)} s"
}

@Composable
private fun ActionRow(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        color = SearchColors.Primary,
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MenuRowSurface)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    )
}

@Composable
private fun SheetNote(text: String) {
    Text(
        text = text,
        color = SearchColors.Secondary,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(vertical = 16.dp),
    )
}
