// AnkiMiningUi.kt
// the word lookup popup's AnkiDroid side: the "+ Anki" button on each result, the message box under the results
// (get AnkiDroid, pick a deck, already added, added), and the AnkiDroid part of the Dictionaries settings page

package com.mochyy.mochymusic.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.anki.AnkiDroid
import com.mochyy.mochymusic.anki.MiningLine
import com.mochyy.mochymusic.anki.MiningNotes
import com.mochyy.mochymusic.constants.AnkiDeckIdKey
import com.mochyy.mochymusic.dictionary.LookupEntry
import com.mochyy.mochymusic.lyrics.LyricWord
import com.mochyy.mochymusic.ui.player.menu.MenuRowSurface
import com.mochyy.mochymusic.ui.screens.search.SearchColors
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.launch

/** what the message box under the results shows */
internal sealed interface AnkiPanel {
    data object NotInstalled : AnkiPanel
    data object PermissionDenied : AnkiPanel
    data class PickDeck(val decks: List<Pair<Long, String>>, val then: LookupEntry?) : AnkiPanel
    data class Duplicate(val entry: LookupEntry) : AnkiPanel
    data class Adding(val expression: String) : AnkiPanel
    data class Added(val expression: String, val noteId: Long, val deck: String) : AnkiPanel
    data object Failed : AnkiPanel
}

/** the popup's AnkiDroid state: which results are already in Anki, the message box, and the steps one "+ Anki" press walks through */
@Stable
internal class AnkiMining(
    private val add: (LookupEntry, Boolean) -> Unit,
    private val deckPicked: (Long, LookupEntry?) -> Unit,
) {
    var panel by mutableStateOf<AnkiPanel?>(null)
    var added by mutableStateOf<Set<String>>(emptySet())

    fun press(entry: LookupEntry) = add(entry, false)
    fun addAnyway(entry: LookupEntry) = add(entry, true)

    /** a deck tapped in the message box: it's saved, then [then], the word waiting on it, is added */
    fun pickDeck(deckId: Long, then: LookupEntry?) = deckPicked(deckId, then)
}

/**
 * the popup's AnkiDroid helper, or null when the popup wasn't opened from a playing song's lyrics;
 * [line] and [word] are the lyric line and the pressed word the results were found for
 */
@Composable
internal fun rememberAnkiMining(source: MiningLine?, line: String, word: LyricWord?, entries: List<LookupEntry>): AnkiMining? {
    if (source == null || word == null) return null
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deckId by rememberPreference(AnkiDeckIdKey, AnkiDroid.NoDeck)
    // the result waiting on android's permission prompt
    var waiting by remember { mutableStateOf<LookupEntry?>(null) }
    // bumped when the permission comes back, so the marks for words already in Anki are read again
    var granted by remember { mutableIntStateOf(0) }

    lateinit var mining: AnkiMining

    fun addNow(entry: LookupEntry, deck: Long, deckName: String) {
        mining.panel = AnkiPanel.Adding(entry.expression)
        scope.launch {
            MiningNotes.clearOldFiles(context)
            val note = MiningNotes.build(context, line, word, entry, source)
            mining.panel = when (val result = AnkiDroid.add(context, deck, note, MiningNotes.tagsFor(source.song))) {
                is AnkiDroid.AddResult.Added -> {
                    mining.added = mining.added + entry.expression
                    AnkiPanel.Added(entry.expression, result.noteId, deckName)
                }
                AnkiDroid.AddResult.Failed -> AnkiPanel.Failed
            }
        }
    }

    // once AnkiDroid may be used: the deck (asked the first time, or when the saved one is gone), then the duplicate check, then the note
    fun continueWith(entry: LookupEntry, force: Boolean) {
        scope.launch {
            val decks = AnkiDroid.decks(context)
            if (decks == null) {
                mining.panel = AnkiPanel.Failed
                return@launch
            }
            val deck = decks.firstOrNull { it.first == deckId }
            if (deck == null) {
                mining.panel = AnkiPanel.PickDeck(decks, entry)
                return@launch
            }
            if (!force && AnkiDroid.alreadyAdded(context, listOf(entry.expression)).isNotEmpty()) {
                mining.added = mining.added + entry.expression
                mining.panel = AnkiPanel.Duplicate(entry)
                return@launch
            }
            addNow(entry, deck.first, deck.second)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val entry = waiting
        waiting = null
        if (ok) {
            granted++
            if (entry != null) continueWith(entry, force = false)
        } else {
            mining.panel = AnkiPanel.PermissionDenied
        }
    }

    mining = remember(source, line, word) {
        AnkiMining(
            add = { entry, force ->
                when (AnkiDroid.availability(context)) {
                    AnkiDroid.Availability.NotInstalled -> mining.panel = AnkiPanel.NotInstalled
                    AnkiDroid.Availability.NeedsPermission -> {
                        waiting = entry
                        permission.launch(AnkiDroid.Permission)
                    }
                    AnkiDroid.Availability.Ready -> continueWith(entry, force)
                }
            },
            deckPicked = { id, then ->
                deckId = id
                if (then != null) continueWith(then, force = false) else mining.panel = null
            },
        )
    }

    // the "In Anki" marks, read only when AnkiDroid may already be asked, so opening the popup never pops a permission prompt
    LaunchedEffect(mining, entries, granted) {
        if (entries.isNotEmpty() && AnkiDroid.availability(context) == AnkiDroid.Availability.Ready) {
            mining.added = AnkiDroid.alreadyAdded(context, entries.map { it.expression }.distinct())
        }
    }
    return mining
}

/** the small button at the top of a result: "+ Anki", or "In Anki" once that word is a note */
@Composable
internal fun AnkiButton(mining: AnkiMining, entry: LookupEntry, accent: Color) {
    val inAnki = entry.expression in mining.added
    val adding = (mining.panel as? AnkiPanel.Adding)?.expression == entry.expression
    Text(
        text = stringResource(
            when {
                adding -> R.string.anki_adding_short
                inAnki -> R.string.anki_in_anki
                else -> R.string.anki_add
            },
        ),
        color = if (inAnki) SearchColors.Secondary else Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (inAnki) Color.White.copy(alpha = 0.08f) else accent.copy(alpha = 0.6f))
            .clickable(enabled = !adding) { mining.press(entry) }
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** the message box under the results, nothing when there's nothing to say */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnkiPanelBox(mining: AnkiMining, accent: Color) {
    val panel = mining.panel ?: return
    val context = LocalContext.current
    Spacer(Modifier.height(14.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MenuRowSurface)
            .padding(16.dp),
    ) {
        when (panel) {
            AnkiPanel.NotInstalled -> {
                PanelText(stringResource(R.string.anki_not_installed))
                PanelButtons {
                    PanelButton(stringResource(R.string.anki_get_play), accent, strong = true) { AnkiDroid.openStore(context, AnkiDroid.PlayStoreUrl) }
                    PanelButton(stringResource(R.string.anki_get_fdroid), accent) { AnkiDroid.openStore(context, AnkiDroid.FDroidUrl) }
                    PanelButton(stringResource(R.string.close), accent) { mining.panel = null }
                }
            }
            AnkiPanel.PermissionDenied -> {
                PanelText(stringResource(R.string.anki_permission_denied))
                PanelButtons { PanelButton(stringResource(R.string.close), accent) { mining.panel = null } }
            }
            is AnkiPanel.PickDeck -> {
                PanelText(stringResource(R.string.anki_pick_deck))
                Spacer(Modifier.height(8.dp))
                DeckList(panel.decks, selected = null, accent = accent) { id -> mining.pickDeck(id, panel.then) }
            }
            is AnkiPanel.Duplicate -> {
                PanelText(stringResource(R.string.anki_duplicate, panel.entry.expression))
                PanelButtons {
                    PanelButton(stringResource(R.string.anki_add_anyway), accent, strong = true) { mining.addAnyway(panel.entry) }
                    PanelButton(stringResource(R.string.cancel), accent) { mining.panel = null }
                }
            }
            is AnkiPanel.Adding -> PanelText(stringResource(R.string.anki_adding, panel.expression))
            is AnkiPanel.Added -> {
                PanelText(stringResource(R.string.anki_added, panel.expression, panel.deck))
                PanelButtons {
                    PanelButton(stringResource(R.string.anki_open), accent, strong = true) { AnkiDroid.openNote(context, panel.noteId) }
                    PanelButton(stringResource(R.string.close), accent) { mining.panel = null }
                }
            }
            AnkiPanel.Failed -> {
                PanelText(stringResource(R.string.anki_failed))
                PanelButtons { PanelButton(stringResource(R.string.close), accent) { mining.panel = null } }
            }
        }
    }
}

@Composable
private fun PanelText(text: String) {
    Text(text, color = SearchColors.Primary, fontSize = 14.sp, lineHeight = 20.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PanelButtons(content: @Composable () -> Unit) {
    Spacer(Modifier.height(10.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun PanelButton(text: String, accent: Color, strong: Boolean = false, onClick: () -> Unit) {
    Text(
        text = text,
        color = Color.White,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (strong) accent.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.10f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

// AnkiDroid's decks to tap one, the saved one marked
@Composable
private fun DeckList(decks: List<Pair<Long, String>>, selected: Long?, accent: Color, onPick: (Long) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 260.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        decks.forEach { (id, name) ->
            val mine = id == selected
            Text(
                text = if (mine) "✓  $name" else name,
                color = if (mine) Color.White else SearchColors.Primary,
                fontSize = 15.sp,
                fontWeight = if (mine) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (mine) accent.copy(alpha = 0.35f) else Color.Transparent)
                    .clickable { onPick(id) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
        }
    }
}

/** the AnkiDroid part of Settings › Now playing › Dictionaries: get AnkiDroid, allow Mochy to use it, and the deck words go into */
@Composable
fun AnkiSettingsSection(accent: Color) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deckId by rememberPreference(AnkiDeckIdKey, AnkiDroid.NoDeck)
    var availability by remember { mutableStateOf(AnkiDroid.availability(context)) }
    var decks by remember { mutableStateOf<List<Pair<Long, String>>?>(null) }
    var choosing by remember { mutableStateOf(false) }
    // coming back from the store or AnkiDroid's settings, the state is read again
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { availability = AnkiDroid.availability(context) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        availability = AnkiDroid.availability(context)
    }
    LaunchedEffect(availability) {
        if (availability == AnkiDroid.Availability.Ready) decks = AnkiDroid.decks(context)
    }

    Text(
        stringResource(R.string.anki_settings_title),
        color = SearchColors.Primary,
        fontSize = 17.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
    Spacer(Modifier.height(6.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MenuRowSurface)
            .padding(16.dp),
    ) {
        when (availability) {
            AnkiDroid.Availability.NotInstalled -> {
                PanelText(stringResource(R.string.anki_not_installed))
                PanelButtons {
                    PanelButton(stringResource(R.string.anki_get_play), accent, strong = true) { AnkiDroid.openStore(context, AnkiDroid.PlayStoreUrl) }
                    PanelButton(stringResource(R.string.anki_get_fdroid), accent) { AnkiDroid.openStore(context, AnkiDroid.FDroidUrl) }
                }
            }
            AnkiDroid.Availability.NeedsPermission -> {
                PanelText(stringResource(R.string.anki_settings_permission))
                PanelButtons {
                    PanelButton(stringResource(R.string.anki_allow), accent, strong = true) { permission.launch(AnkiDroid.Permission) }
                }
            }
            AnkiDroid.Availability.Ready -> {
                val list = decks
                val current = list?.firstOrNull { it.first == deckId }?.second
                PanelText(
                    if (current != null) stringResource(R.string.anki_settings_deck, current) else stringResource(R.string.anki_settings_no_deck),
                )
                if (list == null) {
                    PanelText(stringResource(R.string.anki_failed))
                } else if (choosing) {
                    Spacer(Modifier.height(8.dp))
                    DeckList(list, selected = deckId, accent = accent) { id ->
                        deckId = id
                        choosing = false
                    }
                } else {
                    PanelButtons {
                        PanelButton(stringResource(R.string.anki_change_deck), accent, strong = true) {
                            choosing = true
                            scope.launch { decks = AnkiDroid.decks(context) }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.anki_settings_about), color = SearchColors.Secondary, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }
    }
}
