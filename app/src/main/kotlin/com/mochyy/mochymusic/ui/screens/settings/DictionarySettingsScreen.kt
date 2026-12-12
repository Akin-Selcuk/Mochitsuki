// settings > now playing > dictionaries: import Yomitan dictionaries for the lyrics word lookup, switch them on or off, put them in order and delete them,
// and below them the AnkiDroid deck the lookup's "+ Anki" sends words to

package com.mochyy.mochymusic.ui.screens.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.dictionary.DictionaryDatabase
import com.mochyy.mochymusic.dictionary.DictionaryEntity
import com.mochyy.mochymusic.dictionary.YomitanImport
import com.mochyy.mochymusic.ui.component.AppSwitch
import com.mochyy.mochymusic.ui.component.SheetPillButton
import com.mochyy.mochymusic.ui.component.SubSettingsScaffold
import com.mochyy.mochymusic.ui.player.AnkiSettingsSection
import com.mochyy.mochymusic.ui.player.menu.MenuRowSurface
import com.mochyy.mochymusic.ui.screens.search.SearchColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val DictionarySettingsRoute = "dictionary_settings"

private val DictionaryZipTypes = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")

@Composable
fun DictionarySettingsScreen(navController: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { DictionaryDatabase.get(context).dao }
    val dictionaries by dao.dictionaries().collectAsState(initial = emptyList())
    val importState by YomitanImport.state.collectAsState()

    // a dictionary the app was closed in the middle of importing is cleared away, it would never finish on its own
    LaunchedEffect(Unit) { YomitanImport.clearUnfinished(context) }
    // a finished import's message is shown once, not every time the page opens
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { YomitanImport.acknowledge() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) YomitanImport.start(context, uri)
    }

    fun move(index: Int, by: Int) {
        val target = index + by
        if (target !in dictionaries.indices) return
        val ids = dictionaries.map { it.id }.toMutableList()
        ids.add(target, ids.removeAt(index))
        scope.launch(Dispatchers.IO) { dao.reorder(ids) }
    }

    SubSettingsScaffold(
        title = stringResource(R.string.dictionaries),
        onBack = { navController.navigateUp() },
    ) {
        Text(
            text = stringResource(R.string.dictionaries_about),
            color = SearchColors.Secondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
        Spacer(Modifier.height(16.dp))

        val running = importState as? YomitanImport.State.Running
        SheetPillButton(
            text = if (running != null) {
                stringResource(R.string.dictionaries_importing, running.entries)
            } else {
                stringResource(R.string.dictionaries_import)
            },
            onClick = { picker.launch(DictionaryZipTypes) },
            enabled = running == null,
        )
        when (val s = importState) {
            is YomitanImport.State.Done -> StatusText(stringResource(R.string.dictionaries_imported, s.title), ok = true)
            is YomitanImport.State.Failed -> StatusText(stringResource(problemText(s.problem)), ok = false)
            else -> Unit
        }
        Spacer(Modifier.height(22.dp))

        if (dictionaries.isEmpty()) {
            Text(
                text = stringResource(R.string.dictionaries_none),
                color = SearchColors.Secondary,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        dictionaries.forEachIndexed { index, dictionary ->
            if (index > 0) Spacer(Modifier.height(10.dp))
            DictionaryRow(
                dictionary = dictionary,
                canMoveUp = index > 0,
                canMoveDown = index < dictionaries.lastIndex,
                onToggle = { on -> scope.launch(Dispatchers.IO) { dao.setEnabled(dictionary.id, on) } },
                onMoveUp = { move(index, -1) },
                onMoveDown = { move(index, 1) },
                onDelete = { scope.launch { withContext(Dispatchers.IO) { dao.deleteDictionary(dictionary.id) } } },
            )
        }
        Spacer(Modifier.height(28.dp))
        // where "+ Anki" in the word lookup sends words
        AnkiSettingsSection(accent = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(140.dp))
    }
}

@Composable
private fun StatusText(text: String, ok: Boolean) {
    Text(
        text = text,
        color = if (ok) SearchColors.Secondary else Color(0xFFFF8A80),
        fontSize = 13.sp,
        lineHeight = 18.sp,
        modifier = Modifier.padding(top = 10.dp, start = 4.dp),
    )
}

private fun problemText(problem: YomitanImport.Problem): Int = when (problem) {
    YomitanImport.Problem.NotADictionary -> R.string.dictionaries_problem_not_dictionary
    YomitanImport.Problem.Empty -> R.string.dictionaries_problem_empty
    YomitanImport.Problem.AlreadyImported -> R.string.dictionaries_problem_duplicate
    YomitanImport.Problem.Unreadable -> R.string.dictionaries_problem_unreadable
}

// one imported dictionary: its name and what it holds, its switch, the arrows that move it and the bin, which asks once before deleting
@Composable
private fun DictionaryRow(
    dictionary: DictionaryEntity,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onToggle: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    var confirming by remember(dictionary.id) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MenuRowSurface)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(dictionary.title, color = SearchColors.Primary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = contentsOf(dictionary),
                    color = SearchColors.Secondary,
                    fontSize = 12.sp,
                )
            }
            AppSwitch(checked = dictionary.enabled, onCheckedChange = onToggle)
        }
        Spacer(Modifier.height(10.dp))
        if (confirming) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.dictionaries_delete_confirm),
                    color = SearchColors.Primary,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f),
                )
                SmallButton(stringResource(R.string.cancel)) { confirming = false }
                SmallButton(stringResource(R.string.delete), danger = true) {
                    confirming = false
                    onDelete()
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(R.drawable.arrow_upward, stringResource(R.string.dictionaries_move_up), canMoveUp, onMoveUp)
                Spacer(Modifier.width(6.dp))
                IconAction(R.drawable.arrow_downward, stringResource(R.string.dictionaries_move_down), canMoveDown, onMoveDown)
                Spacer(Modifier.weight(1f))
                IconAction(R.drawable.delete, stringResource(R.string.delete), true) { confirming = true }
            }
        }
    }
}

@Composable
private fun contentsOf(d: DictionaryEntity): String {
    val parts = buildList {
        if (d.revision.isNotBlank()) add(d.revision)
        if (d.termCount > 0) add(stringResource(R.string.dictionaries_terms, d.termCount))
        if (d.frequencyCount > 0) add(stringResource(R.string.dictionaries_frequencies, d.frequencyCount))
        if (d.pitchCount > 0) add(stringResource(R.string.dictionaries_pitches, d.pitchCount))
    }
    return parts.joinToString(" · ")
}

@Composable
private fun IconAction(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) {
    Icon(
        painter = painterResource(icon),
        contentDescription = label,
        tint = Color.White.copy(alpha = if (enabled) 0.85f else 0.25f),
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(8.dp)
            .size(20.dp),
    )
}

@Composable
private fun SmallButton(text: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        text = text,
        color = if (danger) Color(0xFFFF8A80) else SearchColors.Primary,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
