// MiningNote.kt
// one AnkiDroid note made from a looked up lyric word: the dictionary entry the "+ Anki" was pressed on, the line it was sung in and the song.
// the html here is what the fields hold; MiningNoteType's card lays it out

package com.mochyy.mochymusic.anki

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.mochyy.mochymusic.backend.ServiceLinkResolver
import com.mochyy.mochymusic.dictionary.DictionaryLookup
import com.mochyy.mochymusic.dictionary.GlossaryFormat
import com.mochyy.mochymusic.dictionary.LookupEntry
import com.mochyy.mochymusic.lyrics.LyricToken
import com.mochyy.mochymusic.lyrics.LyricWord
import com.mochyy.mochymusic.lyrics.LyricWords
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.MusicService
import com.mochyy.mochymusic.ui.player.isHigh
import com.mochyy.mochymusic.ui.player.moraeOf
import com.mochyy.mochymusic.ui.player.vividAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** what the lyrics screen knows about the pressed line, handed to the popup so "+ Anki" can make a card */
data class MiningLine(
    val song: MediaMetadata,
    /** where the line starts and ends in the song, in ms; [timed] is false for lyrics with no times, which then get no clip or timestamp */
    val startMs: Long,
    val endMs: Long,
    val timed: Boolean,
    /** the translation already shown or saved for the line, never fetched just for the card */
    val translation: String?,
    /** the player, to cut the line's audio from the copy on the phone; null leaves the audio out */
    val service: MusicService?,
)

data class MiningNote(
    val word: String,
    val wordReading: String,
    val dictionaryForm: String,
    val meaning: String,
    val partOfSpeech: String,
    val pitchAccent: String,
    val frequency: String,
    val sentence: String,
    val sentenceFurigana: String,
    val sentenceTranslation: String,
    val song: String,
    val artist: String,
    val album: String,
    val timestamp: String,
    val source: String,
    val coverFile: File?,
    val audioFile: File?,
    /** a short tag for this note's media files, so the cover and clip of two cards never share a name */
    val mediaName: String,
) {
    /** the fields in MiningNoteType.Fields order, with what AnkiDroid gave back for the cover and the clip */
    fun fields(picture: String, audio: String): Array<String> = arrayOf(
        word, wordReading, dictionaryForm, meaning, partOfSpeech, pitchAccent, frequency,
        sentence, sentenceFurigana, sentenceTranslation, audio, picture,
        song, artist, album, timestamp, source,
    )
}

object MiningNotes {
    /** the tags every note gets: mochy, and the song so its cards can be found together in AnkiDroid */
    fun tagsFor(song: MediaMetadata): Set<String> = buildSet {
        add("mochy")
        add("mochy_lyrics")
        // anki tags can't hold spaces, a tag of only symbols is dropped
        val title = song.title.trim().replace(Regex("\\s+"), "_").replace(Regex("[\"']"), "")
        if (title.isNotBlank()) add("song::$title")
    }

    /** builds the note for [entry], the dictionary result the button sits on, found from [word] in [line] */
    suspend fun build(
        context: Context,
        line: String,
        word: LyricWord,
        entry: LookupEntry,
        source: MiningLine,
    ): MiningNote = withContext(Dispatchers.Default) {
        val start = word.start.coerceIn(0, line.length)
        val end = (start + entry.matchedText.length.coerceAtLeast(1)).coerceAtMost(line.length)
        val tokens = LyricWords.tokensOf(line)
        val song = source.song
        val stamp = System.currentTimeMillis()
        val cover = coverBitmap(context, song.thumbnailUrl)
        // the cover's colour rides on the bold word as data-accent, the card's script spreads it to the readings, chips and lines
        val accent = accentHex(cover)
        val bold = "<b data-accent=\"$accent\" style=\"color:$accent\">"
        MiningNote(
            word = escape(entry.expression),
            wordReading = escape(entry.reading.takeIf { it != entry.expression }.orEmpty()),
            dictionaryForm = escape(word.baseForm),
            meaning = meaningHtml(entry),
            partOfSpeech = escape(partOfSpeechOf(entry, word)),
            pitchAccent = pitchHtml(entry),
            frequency = escape(entry.frequencies.joinToString(" · ") { "${it.dictionary} ${it.value}" }),
            sentence = escape(line.substring(0, start)) + bold + escape(line.substring(start, end)) + "</b>" + escape(line.substring(end)),
            sentenceFurigana = furiganaHtml(line, tokens, start until end, bold),
            sentenceTranslation = escape(source.translation?.trim().orEmpty()),
            song = escape(song.title),
            artist = escape(song.artists.joinToString { it.name }),
            album = escape(song.album?.title.orEmpty()),
            timestamp = if (source.timed) timeOf(source.startMs) else "",
            source = ServiceLinkResolver.youtubeFallback(song).orEmpty(),
            coverFile = cover?.let { coverFile(context, it, stamp) },
            audioFile = LineClip.cut(context, source, stamp),
            mediaName = "${song.id.takeLast(11)}_$stamp",
        )
    }

    // the cover, small enough not to bloat the collection
    private suspend fun coverBitmap(context: Context, url: String?): Bitmap? = withContext(Dispatchers.IO) {
        if (url.isNullOrBlank()) return@withContext null
        runCatching {
            val request = ImageRequest.Builder(context).data(url).size(512).allowHardware(false).build()
            context.imageLoader.execute(request).image?.toBitmap()
        }.getOrNull()
    }

    // written where the file provider can hand it to AnkiDroid
    private suspend fun coverFile(context: Context, bitmap: Bitmap, stamp: Long): File? = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(ankiDir(context), "cover_$stamp.jpg")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            file
        }.getOrNull()
    }

    // the cover's liveliest colour, made bright enough for the dark card the same way the popup does; no cover or no colour gives the popup's pink
    private fun accentHex(cover: Bitmap?): String {
        val picked = cover?.let { bitmap ->
            runCatching {
                val palette = Palette.from(bitmap).maximumColorCount(24).generate()
                (palette.vibrantSwatch ?: palette.lightVibrantSwatch ?: palette.darkVibrantSwatch ?: palette.dominantSwatch)?.rgb
            }.getOrNull()
        }
        val color = vividAccent(picked?.let { Color(it) } ?: Color(0xFFFF7EB6))
        return "#%06X".format(color.toArgb() and 0xFFFFFF)
    }

    // the line as ruby html: readings in hiragana over the kanji only, the kana a word ends in (okurigana) left outside, the word in <b>
    internal fun furiganaHtml(line: String, tokens: List<LyricToken>, word: IntRange, bold: String = "<b>"): String {
        // pieces of the line in order, each with where it starts and ends; a gap between tokens is kept as plain text
        val pieces = ArrayList<Triple<Int, Int, String>>()
        var at = 0
        for (t in tokens.sortedBy { it.start }) {
            if (t.start < at || t.end > line.length) continue
            if (t.start > at) pieces.add(Triple(at, t.start, escape(line.substring(at, t.start))))
            pieces.add(Triple(t.start, t.end, rubyOf(line.substring(t.start, t.end), t.reading)))
            at = t.end
        }
        if (at < line.length) pieces.add(Triple(at, line.length, escape(line.substring(at))))

        // the bold opens before the piece the word starts in and closes after the one it ends in, a reading is never cut in half
        val out = StringBuilder()
        var open = false
        for ((s, e, html) in pieces) {
            val inside = !word.isEmpty() && e > word.first && s <= word.last
            if (inside && !open) {
                out.append(bold)
                open = true
            } else if (!inside && open) {
                out.append("</b>")
                open = false
            }
            out.append(html)
        }
        if (open) out.append("</b>")
        return out.toString()
    }

    // 食べ with reading タベ gives <ruby>食<rt>た</rt></ruby>べ; a token with no kanji, or no reading, stays as it is
    private fun rubyOf(surface: String, katakana: String): String {
        if (surface.none(::isKanji) || katakana.isBlank() || katakana == "*") return escape(surface)
        val reading = DictionaryLookup.toHiragana(katakana)
        val written = DictionaryLookup.toHiragana(surface)
        // the kana the word starts and ends with are written the same in both, they stay outside the ruby
        var head = 0
        while (head < written.length && head < reading.length && !isKanji(written[head]) && written[head] == reading[head]) head++
        var tail = 0
        while (tail < written.length - head && tail < reading.length - head &&
            !isKanji(written[written.length - 1 - tail]) && written[written.length - 1 - tail] == reading[reading.length - 1 - tail]
        ) tail++
        val base = surface.substring(head, surface.length - tail)
        val ruby = reading.substring(head, reading.length - tail)
        if (base.isEmpty() || ruby.isEmpty()) return escape(surface)
        return escape(surface.substring(0, head)) +
            "<ruby>" + escape(base) + "<rt>" + escape(ruby) + "</rt></ruby>" +
            escape(surface.substring(surface.length - tail))
    }

    private fun isKanji(ch: Char) = ch in '一'..'鿿' || ch in '㐀'..'䶿' || ch == '々' || ch == '〆' || ch == 'ヶ'

    // only the top dictionary's meanings, so the card stays short; each meaning a numbered item, examples and notes under it
    private fun meaningHtml(entry: LookupEntry): String {
        val sense = entry.senses.firstOrNull() ?: return ""
        val items = sense.meanings.take(12).map { stored -> paragraphsHtml(GlossaryFormat.parse(stored)) }.filter { it.isNotBlank() }
        if (items.isEmpty()) return ""
        return if (items.size == 1) items.first() else items.joinToString("", "<ol>", "</ol>") { "<li>$it</li>" }
    }

    private fun paragraphsHtml(paragraphs: List<GlossaryFormat.Paragraph>): String = buildString {
        var i = 0
        while (i < paragraphs.size) {
            val p = paragraphs[i]
            when (p.kind) {
                GlossaryFormat.Tags -> append(
                    p.text.split(GlossaryFormat.TagSeparator).filter { it.isNotBlank() }
                        .joinToString("") { "<span class=\"tag\">${marked(it)}</span>" },
                )
                GlossaryFormat.ExampleJa -> {
                    val en = paragraphs.getOrNull(i + 1)?.takeIf { it.kind == GlossaryFormat.ExampleEn }
                    append("<div class=\"ex\"><div class=\"ja\">${marked(p.text)}</div>")
                    if (en != null) {
                        append("<div class=\"en\">${marked(en.text)}</div>")
                        i++
                    }
                    append("</div>")
                }
                GlossaryFormat.ExampleEn -> append("<div class=\"ex\"><div class=\"en\">${marked(p.text)}</div></div>")
                GlossaryFormat.Note -> append("<div class=\"note\">${marked(p.text)}</div>")
                // a meaning's own circled number is dropped, the card's list numbers them
                else -> append("<div>${marked(p.text.trimStart { it in '①'..'⓿' }.trimStart())}</div>")
            }
            i++
        }
    }

    // the stored marks as html: emphasis in bold, a ruby reading small after its word
    private fun marked(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            when (val ch = text[i]) {
                GlossaryFormat.EmphasisStart -> append("<b>")
                GlossaryFormat.EmphasisEnd -> append("</b>")
                GlossaryFormat.ReadingStart -> {
                    val end = text.indexOf(GlossaryFormat.ReadingEnd, i).takeIf { it > i } ?: text.length
                    append("<span class=\"r\">").append(escape(text.substring(i + 1, end))).append("</span>")
                    i = end
                }
                else -> append(escape(ch.toString()))
            }
            i++
        }
    }.let(::balanced)

    // an emphasis left open by a cut glossary would make the rest of the card bold
    private fun balanced(html: String): String {
        val opened = Regex("<b>").findAll(html).count() - Regex("</b>").findAll(html).count()
        return if (opened > 0) html + "</b>".repeat(opened) else html
    }

    // the part of speech the dictionary gives (its tag chips), or kuromoji's when it gives none
    private fun partOfSpeechOf(entry: LookupEntry, word: LyricWord): String {
        val sense = entry.senses.firstOrNull()
        val fromGlossary = sense?.meanings?.asSequence()
            ?.flatMap { GlossaryFormat.parse(it).asSequence() }
            ?.firstOrNull { it.kind == GlossaryFormat.Tags }
            ?.text?.split(GlossaryFormat.TagSeparator)
            ?.map { plain(it) }?.filter { it.isNotBlank() }
        if (!fromGlossary.isNullOrEmpty()) return fromGlossary.joinToString(", ")
        val tags = sense?.tags?.filter { it != "★" && it.isNotBlank() }
        if (!tags.isNullOrEmpty()) return tags.joinToString(", ")
        return word.partOfSpeech
    }

    private fun plain(text: String) = text.filter {
        it != GlossaryFormat.EmphasisStart && it != GlossaryFormat.EmphasisEnd && it != GlossaryFormat.ReadingStart && it != GlossaryFormat.ReadingEnd
    }

    // each reading and downstep drawn as morae with a line over the high ones, the same graph the popup shows
    private fun pitchHtml(entry: LookupEntry): String = entry.pitches
        .flatMap { p -> p.downsteps.map { p.reading to it } }
        .distinct()
        .joinToString("") { (reading, downstep) ->
            val morae = moraeOf(reading)
            buildString {
                append("<span class=\"pitch\">")
                morae.forEachIndexed { i, mora ->
                    val classes = buildList {
                        add("mora")
                        if (isHigh(i, downstep)) add("hi")
                        if (downstep > 0 && i == downstep - 1) add("drop")
                    }
                    append("<span class=\"${classes.joinToString(" ")}\">${escape(mora)}</span>")
                }
                append("<span class=\"num\">[$downstep]</span></span>")
            }
        }

    private fun timeOf(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }

    internal fun ankiDir(context: Context): File = File(context.cacheDir, "anki").apply { mkdirs() }

    /** clears cover and clip files left from earlier cards; AnkiDroid keeps its own copy once a note is added */
    fun clearOldFiles(context: Context) {
        val cutoff = System.currentTimeMillis() - 10 * 60_000L
        ankiDir(context).listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    private fun escape(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> append(ch)
            }
        }
    }
}
