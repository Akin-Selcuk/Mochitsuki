// LinkedFilesScreen.kt
// settings › playback › linked local files: the music folder youtube music songs play from, a rescan,
// and the automatic matches that weren't sure enough, to keep, change or unlink in one place

package com.mochyy.mochymusic.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.mochyy.mochymusic.LocalDatabase
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.importer.LocalFileNames
import com.mochyy.mochymusic.locallink.LocalLinkEntity
import com.mochyy.mochymusic.locallink.LocalLinks
import com.mochyy.mochymusic.locallink.SongQuery
import com.mochyy.mochymusic.ui.component.LocalMenuState
import com.mochyy.mochymusic.ui.component.SettingsItem
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.ui.menu.showLocalFileSheet
import com.mochyy.mochymusic.ui.theme.CircleShape
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

const val LinkedFilesRoute = "linked_local_files"

@Composable
fun LinkedFilesScreen(navController: NavController) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    // read once per visit and again after a pick, it's a tiny file
    var folder by remember { mutableStateOf(LocalLinks.folder(context)) }
    val scanState by LocalLinks.scanState.collectAsState()
    val fileCount by remember { LocalLinks.fileCount(context) }.collectAsState(initial = 0)
    val linkCount by remember { LocalLinks.linkCount(context) }.collectAsState(initial = 0)
    val unsure by remember { LocalLinks.unsure(context) }.collectAsState(initial = emptyList())

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree == null) return@rememberLauncherForActivityResult
        LocalLinks.setFolder(context, tree, database)
        folder = tree
    }

    SubSettingsScaffold(
        title = stringResource(R.string.local_link_settings_title),
        onBack = { navController.navigateUp() },
    ) {
        Text(
            text = stringResource(R.string.local_link_about),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )

        val scanning = scanState is LocalLinks.ScanState.Scanning
        SettingsSection(
            title = null,
            items = listOf(
                SettingsItem(
                    title = { Text(stringResource(R.string.local_link_folder)) },
                    descriptionText = folder?.let { folderName(it) } ?: stringResource(R.string.local_link_folder_none),
                    icon = painterResource(R.drawable.library_music),
                    iconShape = CircleShape,
                    onClick = { pickFolder.launch(null) },
                ),
                SettingsItem(
                    title = { Text(stringResource(R.string.local_link_rescan)) },
                    descriptionText = scanText(scanState, fileCount, linkCount),
                    icon = painterResource(R.drawable.sync),
                    iconShape = CircleShape,
                    enabled = folder != null && !scanning,
                    onClick = { LocalLinks.rescan(context, database) },
                ),
            ),
        )

        Text(
            text = stringResource(R.string.local_link_review),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
        )
        if (unsure.isEmpty()) {
            Text(
                text = stringResource(R.string.local_link_review_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        unsure.forEach { link -> ReviewRow(link) }
        Spacer(Modifier.height(140.dp))
    }
}

/** the last part of a picked folder's path, "Music/FLAC" rather than the whole link */
private fun folderName(tree: Uri): String =
    runCatching { android.provider.DocumentsContract.getTreeDocumentId(tree).substringAfter(':') }
        .getOrNull()?.ifBlank { null } ?: tree.toString()

@Composable
private fun scanText(state: LocalLinks.ScanState, files: Int, links: Int): String = when (state) {
    is LocalLinks.ScanState.Scanning -> stringResource(R.string.local_link_scanning, state.done, state.total)
    is LocalLinks.ScanState.Done -> stringResource(R.string.local_link_scan_done, state.files, state.newLinks) +
        if (state.truncated) stringResource(R.string.local_link_scan_truncated) else ""
    LocalLinks.ScanState.Failed -> stringResource(R.string.local_link_scan_failed)
    LocalLinks.ScanState.Idle -> stringResource(R.string.local_link_counts, files, links)
}

/** one unsure match: the song, the file it was linked to, how sure, and Keep / Change / Unlink */
@Composable
private fun ReviewRow(link: LocalLinkEntity) {
    val context = LocalContext.current
    val database = LocalDatabase.current
    val menuState = LocalMenuState.current
    val scope = rememberCoroutineScope()
    val song by remember(link.songId) { database.song(link.songId) }.collectAsState(initial = null)
    val fileName by produceState<String?>(initialValue = null, link.fileUri) {
        value = link.fileUri?.let { LocalLinks.file(context, it) }?.let { it.name ?: it.title }
            ?: link.fileUri?.let { LocalFileNames.of(context, Uri.parse(it)) }
    }
    val current = song ?: return

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = "${current.song.title} · ${current.artists.joinToString { it.name }}",
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(R.string.local_link_review_line, fileName ?: "…", (link.score * 100).roundToInt()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.padding(top = 6.dp)) {
            ReviewAction(stringResource(R.string.local_link_keep)) { scope.launch { LocalLinks.keep(context, link.songId) } }
            ReviewAction(stringResource(R.string.local_link_change)) {
                menuState.showLocalFileSheet(
                    SongQuery(current.id, current.song.title, current.artists.map { it.name }, current.song.duration),
                )
            }
            ReviewAction(stringResource(R.string.local_link_unlink)) { scope.launch { LocalLinks.unlink(context, link.songId) } }
        }
    }
}

@Composable
private fun ReviewAction(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

