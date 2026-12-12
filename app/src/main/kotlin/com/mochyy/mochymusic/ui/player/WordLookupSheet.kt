// WordLookupSheet.kt
// the popup a long press on a japanese lyric word opens: the word, its reading, meanings, pitch accent and frequency from the imported dictionaries

package com.mochyy.mochymusic.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.unit.em
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.anki.MiningLine
import com.mochyy.mochymusic.dictionary.DictionaryLookup
import com.mochyy.mochymusic.dictionary.GlossaryFormat
import com.mochyy.mochymusic.dictionary.LookupEntry
import com.mochyy.mochymusic.dictionary.LookupResult
import com.mochyy.mochymusic.lyrics.LyricWords
import com.mochyy.mochymusic.ui.component.PopupSheetState
import com.mochyy.mochymusic.ui.component.SheetPillButton
import com.mochyy.mochymusic.ui.player.menu.MenuRowSurface
import com.mochyy.mochymusic.ui.screens.search.SearchColors

/**
 * opens the word lookup for the letter at [offset] of [line], tinted with [accent] (the song's colour); [onShare] closes it and shares the line instead,
 * [onWord] is told the stretch of the line being shown, then null once the popup has gone, so the lyric line can light the same word;
 * [mining] is the playing song and the line's times, which put a "+ Anki" button on each result
 */
fun PopupSheetState.showWordLookup(
    line: String,
    offset: Int,
    accent: Color,
    onShare: () -> Unit,
    onWord: (IntRange?) -> Unit = {},
    onClosed: () -> Unit = {},
    mining: MiningLine? = null,
) {
    show(
        onClosed = {
            onWord(null)
            onClosed()
        },
    ) {
        WordLookupSheet(
            line = line,
            offset = offset,
            accent = vividAccent(accent),
            onWord = onWord,
            mining = mining,
            onShare = {
                dismiss()
                onShare()
            },
        )
    }
}

/**
 * the song's colour pushed to a clear, bright tint: dark or greyish covers give a dull colour that looked plain grey on the sheet,
 * so the hue is kept but saturation and lightness are raised; a cover with no real hue at all (black, white, grey) gets a soft pink
 */
internal fun vividAccent(accent: Color): Color {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(accent.toArgb(), hsl)
    if (hsl[1] < 0.12f) {
        hsl[0] = 340f
        hsl[1] = 0.7f
    }
    hsl[1] = hsl[1].coerceAtLeast(0.6f)
    hsl[2] = hsl[2].coerceIn(0.55f, 0.68f)
    return Color(ColorUtils.HSLToColor(hsl))
}

// the tint made a little lighter again for text, so small letters stay easy to read on the dark sheet
private fun readableAccent(accent: Color): Color = lerp(accent, Color.White, 0.2f)

// a line is worth looking up when it has kana, or kanji in a song that isn't chinese (kuromoji only reads japanese)
fun looksJapanese(line: String, songIsChinese: Boolean): Boolean {
    val kana = line.any { it in '぀'..'ヿ' }
    val kanji = line.any { it in '一'..'鿿' || it in '㐀'..'䶿' }
    return kana || (kanji && !songIsChinese)
}

private sealed interface LookupState {
    data object Loading : LookupState
    data object NoWord : LookupState
    data class Ready(val result: LookupResult) : LookupState
}

@Composable
private fun WordLookupSheet(line: String, offset: Int, accent: Color, onWord: (IntRange?) -> Unit, mining: MiningLine?, onShare: () -> Unit) {
    val context = LocalContext.current
    // tapping another word in the line below moves this, the popup stays open and looks that word up
    var lookedAt by remember(line, offset) { mutableIntStateOf(offset) }
    var state by remember(line, offset) { mutableStateOf<LookupState>(LookupState.Loading) }

    LaunchedEffect(line, lookedAt) {
        // the whole line is split, not just the pressed word, so kuromoji reads each word in context
        val words = LyricWords.group(LyricWords.tokensOf(line))
        val word = LyricWords.wordAt(words, lookedAt)
        // the last word's entry stays up until the new one is ready, so a tap doesn't flash the popup empty
        state = if (word == null) LookupState.NoWord else LookupState.Ready(DictionaryLookup.lookUp(context, line, word))
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        val ready = state as? LookupState.Ready
        val highlight = ready?.let { r ->
            val start = r.result.word.start
            val length = r.result.entries.firstOrNull()?.matchedText?.length ?: r.result.word.surface.length
            start until (start + length).coerceAtMost(line.length)
        }
        LaunchedEffect(highlight) { if (highlight != null) onWord(highlight) }
        val anki = rememberAnkiMining(mining, line, ready?.result?.word, ready?.result?.entries.orEmpty())
        LineWithWord(line, highlight, accent, onTapLetter = { lookedAt = it })
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.word_lookup_tap_hint), color = SearchColors.Secondary.copy(alpha = 0.7f), fontSize = 11.sp)
        Spacer(Modifier.height(14.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            when (val s = state) {
                LookupState.Loading -> Note(stringResource(R.string.word_lookup_loading))
                LookupState.NoWord -> Note(stringResource(R.string.word_lookup_no_word))
                is LookupState.Ready -> when {
                    s.result.noDictionaries -> Note(stringResource(R.string.word_lookup_no_dictionaries))
                    s.result.entries.isEmpty() -> Note(stringResource(R.string.word_lookup_no_match, s.result.word.baseForm))
                    else -> Entries(s.result, accent, anki)
                }
            }
        }
        if (anki != null) AnkiPanelBox(anki, accent)

        Spacer(Modifier.height(18.dp))
        SheetPillButton(text = stringResource(R.string.word_lookup_share_line), onClick = onShare)
    }
}

// the lyric line with the looked up stretch lit on the song's colour, so it's clear which word the finger picked
@Composable
private fun LineWithWord(line: String, highlight: IntRange?, accent: Color, onTapLetter: (Int) -> Unit) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val text = buildAnnotatedString {
        if (highlight == null || highlight.isEmpty()) {
            append(line)
        } else {
            append(line.substring(0, highlight.first))
            withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.ExtraBold, background = accent.copy(alpha = 0.55f))) {
                append(line.substring(highlight.first, highlight.last + 1))
            }
            append(line.substring(highlight.last + 1))
        }
    }
    Text(
        text = text,
        color = SearchColors.Secondary,
        fontSize = 19.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        onTextLayout = { layout = it },
        modifier = Modifier.pointerInput(line) {
            detectTapGestures { position ->
                val l = layout ?: return@detectTapGestures
                if (line.isEmpty()) return@detectTapGestures
                val caret = l.getOffsetForPosition(position).coerceIn(0, line.length)
                // the nearest caret can sit after the letter tapped, the letter is the one whose box holds the finger
                val letter = if (caret > 0 && l.getBoundingBox(caret - 1).contains(position)) caret - 1 else caret
                onTapLetter(letter.coerceIn(0, line.length - 1))
            }
        },
    )
}

// the best few results open, the rest behind one tap so a common word isn't buried under names and rare readings
@Composable
private fun Entries(result: LookupResult, accent: Color, anki: AnkiMining?) {
    var showAll by remember(result) { mutableStateOf(false) }
    val shown = if (showAll) result.entries else result.entries.take(FirstResults)
    shown.forEachIndexed { index, entry ->
        if (index > 0) Spacer(Modifier.height(14.dp))
        EntryBlock(entry, accent, startOpen = index == 0, anki = anki)
    }
    val hidden = result.entries.size - shown.size
    if (hidden > 0) {
        Spacer(Modifier.height(10.dp))
        MoreButton(pluralStringResource(R.plurals.word_lookup_more_results, hidden, hidden), accent) { showAll = true }
    }
}

private const val FirstResults = 3

@Composable
private fun MoreButton(text: String, accent: Color, onClick: () -> Unit) {
    Text(
        text = text,
        color = readableAccent(accent),
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    )
}

@Composable
private fun Note(text: String) {
    Text(text, color = SearchColors.Secondary, fontSize = 14.sp, lineHeight = 20.sp)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryBlock(entry: LookupEntry, accent: Color, startOpen: Boolean, anki: AnkiMining?) {
    val accentText = readableAccent(accent)
    // the first dictionary's meanings show, other dictionaries fold behind a tap; a result further down starts with its meanings folded to a few
    var open by remember(entry) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MenuRowSurface)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(entry.expression, color = SearchColors.Primary, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            if (entry.reading != entry.expression) {
                Spacer(Modifier.width(10.dp))
                Text(entry.reading, color = accentText, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 4.dp))
            }
            if (anki != null) {
                Spacer(Modifier.weight(1f).width(10.dp))
                Box(Modifier.padding(bottom = 4.dp)) { AnkiButton(anki, entry, accent) }
            }
        }

        // one pitch accent per dictionary that has it, each reading drawn with its high and low morae
        val pitches = entry.pitches.flatMap { p -> p.downsteps.map { p.reading to it } }.distinct()
        val common = entry.senses.any { "★" in it.tags }
        if (pitches.isNotEmpty() || entry.frequencies.isNotEmpty() || common) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (common) Chip(stringResource(R.string.word_lookup_common), accent, strong = true)
                pitches.forEach { (reading, downstep) -> PitchAccent(reading, downstep, accentText) }
                entry.frequencies.forEach { Chip("${it.dictionary}  ${it.value}", accent) }
            }
        }

        val senses = if (open) entry.senses else entry.senses.take(1)
        senses.forEach { sense ->
            Spacer(Modifier.height(14.dp))
            Text(sense.dictionary, color = accentText.copy(alpha = 0.8f), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.4.sp)
            val tags = sense.tags.filter { it != "★" }
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.take(8).forEach { Chip(it, accent) }
                }
            }
            val numbered = sense.meanings.size > 1
            val meanings = if (open || startOpen) sense.meanings.take(12) else sense.meanings.take(2)
            meanings.forEachIndexed { i, meaning ->
                Spacer(Modifier.height(8.dp))
                MeaningBlock(
                    paragraphs = GlossaryFormat.parse(meaning),
                    number = if (numbered) "${i + 1}." else null,
                    accent = accent,
                )
            }
        }
        if (!open) {
            val folded = entry.senses.drop(1)
            val foldedMeanings = entry.senses.firstOrNull()?.let { first -> if (startOpen) 0 else (first.meanings.size - 2).coerceAtLeast(0) } ?: 0
            if (folded.isNotEmpty() || foldedMeanings > 0) {
                Spacer(Modifier.height(8.dp))
                val label = if (folded.isNotEmpty()) {
                    pluralStringResource(R.plurals.word_lookup_more_dictionaries, folded.size, folded.size, folded.joinToString(", ") { it.dictionary })
                } else {
                    stringResource(R.string.word_lookup_more_meanings)
                }
                MoreButton(label, accent) { open = true }
            }
        }
    }
}

// one stored meaning: its part of speech chips, the meaning itself, example sentences in a box with the song's colour down the side, and notes in small grey
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeaningBlock(paragraphs: List<GlossaryFormat.Paragraph>, number: String?, accent: Color) {
    val accentText = readableAccent(accent)
    // example sentence and translation pairs share one box
    val groups = ArrayList<List<GlossaryFormat.Paragraph>>()
    for (p in paragraphs) {
        val last = groups.lastOrNull()
        if (p.kind == GlossaryFormat.ExampleEn && last != null && last.size == 1 && last[0].kind == GlossaryFormat.ExampleJa) {
            groups[groups.lastIndex] = last + p
        } else {
            groups.add(listOf(p))
        }
    }
    var numberShown = number == null
    Column(Modifier.fillMaxWidth()) {
        groups.forEachIndexed { index, group ->
            if (index > 0) Spacer(Modifier.height(6.dp))
            val first = group.first()
            when (first.kind) {
                GlossaryFormat.Tags -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    first.text.split(GlossaryFormat.TagSeparator).forEach { Chip(it, accent) }
                }
                GlossaryFormat.ExampleJa, GlossaryFormat.ExampleEn -> Row(Modifier.height(IntrinsicSize.Min).padding(start = 4.dp)) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(accent.copy(alpha = 0.7f)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column {
                        group.forEach { p ->
                            val ja = p.kind == GlossaryFormat.ExampleJa
                            Text(
                                text = styled(p.text, accentText, SearchColors.Secondary),
                                color = if (ja) SearchColors.Primary else SearchColors.Secondary,
                                fontSize = if (ja) 15.sp else 13.sp,
                                lineHeight = if (ja) 22.sp else 18.sp,
                            )
                        }
                    }
                }
                GlossaryFormat.Note -> Text(
                    text = styled(first.text, SearchColors.Primary, SearchColors.Secondary),
                    color = SearchColors.Secondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
                else -> {
                    val prefix = if (!numberShown) {
                        numberShown = true
                        number
                    } else {
                        null
                    }
                    Text(
                        text = styled(first.text, accentText, SearchColors.Secondary, marker = accentText, prefix = prefix),
                        color = SearchColors.Primary,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = if (first.kind == GlossaryFormat.Gloss) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

// a stored paragraph's marks turned into styling: keywords bold in [emphasis], ruby readings small after their word, a leading ① (or [prefix]) in [marker]
private fun styled(
    text: String,
    emphasis: Color,
    readingColor: Color,
    marker: Color? = null,
    prefix: String? = null,
) = buildAnnotatedString {
    if (prefix != null && marker != null) {
        withStyle(SpanStyle(color = marker, fontWeight = FontWeight.Bold)) { append(prefix) }
        append(' ')
    }
    var i = 0
    if (marker != null && text.isNotEmpty() && text[0] in '\u2460'..'\u24FF') {
        withStyle(SpanStyle(color = marker, fontWeight = FontWeight.Bold)) { append(text[0]) }
        i = 1
    }
    var emphasised = false
    while (i < text.length) {
        when (val ch = text[i]) {
            GlossaryFormat.EmphasisStart -> emphasised = true
            GlossaryFormat.EmphasisEnd -> emphasised = false
            GlossaryFormat.ReadingStart -> {
                val end = text.indexOf(GlossaryFormat.ReadingEnd, i).takeIf { it > i } ?: text.length
                withStyle(SpanStyle(color = readingColor, fontSize = 0.65.em, baselineShift = BaselineShift.Superscript)) {
                    append(text.substring(i + 1, end))
                }
                i = end
            }
            else -> if (emphasised) {
                withStyle(SpanStyle(color = emphasis, fontWeight = FontWeight.Bold)) { append(ch) }
            } else {
                append(ch)
            }
        }
        i++
    }
}

@Composable
private fun Chip(text: String, accent: Color, strong: Boolean = false) {
    Text(
        text = text,
        color = if (strong) Color.White else readableAccent(accent),
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = if (strong) 0.6f else 0.22f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

// the reading split into morae with a line over the high ones and a tick down where the pitch falls, then the downstep number the dictionaries use ([0] flat, [1] high first)
@Composable
private fun PitchAccent(reading: String, downstep: Int, color: Color) {
    val morae = moraeOf(reading)
    if (morae.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        morae.forEachIndexed { i, mora ->
            val high = isHigh(i, downstep)
            val rises = i > 0 && high && !isHigh(i - 1, downstep)
            val falls = downstep > 0 && i == downstep - 1
            Text(
                text = mora,
                color = SearchColors.Primary,
                fontSize = 16.sp,
                modifier = Modifier
                    .drawBehind {
                        val stroke = 1.5.dp.toPx()
                        val drop = size.height * 0.3f
                        if (high) drawLine(color, Offset(0f, 0f), Offset(size.width, 0f), stroke)
                        if (rises) drawLine(color, Offset(0f, 0f), Offset(0f, drop), stroke)
                        if (falls) drawLine(color, Offset(size.width, 0f), Offset(size.width, drop), stroke)
                    }
                    .padding(top = 3.dp, start = 1.dp, end = 1.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        Text("[$downstep]", color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

// flat words rise after the first mora and stay up, [1] starts high then falls, [n] rises after the first and falls after the nth
internal fun isHigh(index: Int, downstep: Int): Boolean = when (downstep) {
    0 -> index > 0
    1 -> index == 0
    else -> index in 1 until downstep
}

private const val SmallKana = "ゃゅょぁぃぅぇぉゎャュョァィゥェォヮ"

// a small ゃ belongs to the kana before it (きゃ is one mora), っ, ん and ー each count as their own
internal fun moraeOf(reading: String): List<String> {
    val morae = ArrayList<String>()
    for (ch in DictionaryLookup.toHiragana(reading)) {
        if (ch in SmallKana && morae.isNotEmpty()) {
            morae[morae.lastIndex] = morae.last() + ch
        } else if (!ch.isWhitespace()) {
            morae.add(ch.toString())
        }
    }
    return morae
}
