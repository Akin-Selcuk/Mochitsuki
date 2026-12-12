// DictionaryLookup.kt
// finds a lyric word in the imported dictionaries, offline: its dictionary form first, then longer stretches of the line so a compound kuromoji split (一生懸命) is still found, longest match first like Yomitan

package com.mochyy.mochymusic.dictionary

import android.content.Context
import com.mochyy.mochymusic.lyrics.LyricWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** one dictionary's meanings for an entry */
data class LookupSense(
    val dictionary: String,
    val tags: List<String>,
    val meanings: List<String>,
)

/** one dictionary's pitch accent for an entry: downstep positions, 0 is flat */
data class LookupPitch(val dictionary: String, val reading: String, val downsteps: List<Int>)

data class LookupFrequency(val dictionary: String, val value: String)

/** a word and reading with everything the enabled dictionaries say about it */
data class LookupEntry(
    val expression: String,
    /** hiragana, the same as [expression] when that's already kana */
    val reading: String,
    /** how much of the line this entry covers, from the pressed word's start */
    val matchedText: String,
    val senses: List<LookupSense>,
    val pitches: List<LookupPitch>,
    val frequencies: List<LookupFrequency>,
)

data class LookupResult(
    /** the pressed word as kuromoji joined it (食べた) */
    val word: LyricWord,
    val entries: List<LookupEntry>,
    /** no dictionary is imported or switched on, so the popup can point to the settings */
    val noDictionaries: Boolean,
)

object DictionaryLookup {
    /** the longest stretch of the line tried as one word */
    private const val MaxMatchLength = 16
    private const val MaxEntries = 12

    suspend fun lookUp(context: Context, line: String, word: LyricWord): LookupResult = withContext(Dispatchers.IO) {
        val dao = DictionaryDatabase.get(context).dao
        val dictionaries = dao.enabledDictionaries()
        if (dictionaries.isEmpty()) return@withContext LookupResult(word, emptyList(), noDictionaries = true)
        val ids = dictionaries.map { it.id }
        val order = dictionaries.withIndex().associate { (index, d) -> d.id to index }
        val titles = dictionaries.associate { it.id to it.title }

        // each key with how many characters of the line it stands for, so the longest match sorts first
        val keys = LinkedHashMap<String, Int>()
        val fromWord = line.substring(word.start)
        val longest = fromWord.takeWhile { !it.isWhitespace() }.take(MaxMatchLength)
        for (length in longest.length downTo word.surface.length.coerceAtMost(longest.length).coerceAtLeast(1)) {
            keys.putIfAbsent(longest.substring(0, length), length)
        }
        // the dictionary form stands for the whole inflected word: 食べる covers 食べた
        keys.putIfAbsent(word.baseForm, word.surface.length)
        keys.putIfAbsent(word.headSurface, word.tokens.first().surface.length)
        keys.putIfAbsent(toHiragana(word.baseForm), word.surface.length)

        var terms = dao.termsFor(keys.keys.toList(), ids)
        if (terms.isEmpty()) {
            // nothing for the word or longer, so shorter pieces of it (a single kanji at worst) are better than nothing
            val shorter = (word.surface.length - 1 downTo 1).map { word.surface.substring(0, it) }
            shorter.forEach { keys.putIfAbsent(it, it.length) }
            terms = dao.termsFor(shorter, ids)
        }
        if (terms.isEmpty()) return@withContext LookupResult(word, emptyList(), noDictionaries = false)

        fun coverOf(term: TermEntity): Int = maxOf(keys[term.expression] ?: 0, keys[term.reading] ?: 0)

        val grouped = terms.groupBy { it.expression to it.reading.ifEmpty { it.expression } }
        val ranked = grouped.entries.sortedWith(
            compareByDescending<Map.Entry<Pair<String, String>, List<TermEntity>>> { e -> e.value.maxOf(::coverOf) }
                // the word as written beats one that only shares its reading
                .thenByDescending { e -> e.value.any { keys.containsKey(it.expression) } }
                .thenBy { e -> e.value.minOf { order[it.dictionaryId] ?: Int.MAX_VALUE } }
                .thenByDescending { e -> e.value.maxOf { it.score } },
        ).take(MaxEntries)

        val meta = dao.metaFor(ranked.map { it.key.first }.distinct(), ids)

        val entries = ranked.map { (key, rows) ->
            val (expression, reading) = key
            val senses = rows
                .sortedWith(compareBy<TermEntity> { order[it.dictionaryId] ?: Int.MAX_VALUE }.thenByDescending { it.score })
                .groupBy { it.dictionaryId }
                .map { (dictionaryId, dictRows) ->
                    LookupSense(
                        dictionary = titles[dictionaryId].orEmpty(),
                        tags = dictRows.flatMap { it.tags.split(' ') }.filter { it.isNotBlank() }.distinct(),
                        meanings = dictRows.flatMap { it.glossary.split(GlossarySeparator) }.filter { it.isNotBlank() }.distinct(),
                    )
                }
            val own = meta
                .filter { it.expression == expression && (it.reading.isEmpty() || it.reading == reading) }
                .sortedBy { order[it.dictionaryId] ?: Int.MAX_VALUE }
            LookupEntry(
                expression = expression,
                reading = reading,
                matchedText = longest.take(rows.maxOf(::coverOf).coerceAtLeast(1)),
                senses = senses,
                pitches = own.filter { it.mode == MetaPitch }.map { m ->
                    LookupPitch(
                        dictionary = titles[m.dictionaryId].orEmpty(),
                        reading = m.reading.ifEmpty { reading },
                        downsteps = m.value.split(',').mapNotNull { it.trim().toIntOrNull() },
                    )
                }.filter { it.downsteps.isNotEmpty() },
                frequencies = own.filter { it.mode == MetaFrequency }.map { m ->
                    LookupFrequency(titles[m.dictionaryId].orEmpty(), m.value)
                },
            )
        }
        LookupResult(word, entries, noDictionaries = false)
    }

    /** katakana to hiragana, the two blocks sit 0x60 apart; everything else is left alone */
    fun toHiragana(text: String): String = buildString(text.length) {
        for (ch in text) append(if (ch in 'ァ'..'ヶ') ch - 0x60 else ch)
    }
}
