// LyricWords.kt
// the words of a japanese lyric line for the long-press dictionary: kuromoji's tokens, joined so a verb keeps its endings (食べ + た reads as one word, 食べた)

package com.mochyy.mochymusic.lyrics

import android.util.LruCache

/** one kuromoji token, start inclusive and end exclusive as indices into the line it came from */
data class LyricToken(
    val start: Int,
    val end: Int,
    val surface: String,
    /** the dictionary form, 食べる for 食べた */
    val baseForm: String,
    /** katakana, as kuromoji gives it */
    val reading: String,
    /** kuromoji's first part of speech level, 名詞, 動詞, 助動詞… */
    val partOfSpeech: String,
    /** its second level, 自立, 非自立, 接続助詞… */
    val partOfSpeechDetail: String,
)

/** a verb or adjective with the endings that belong to it, or any other token on its own */
data class LyricWord(
    val tokens: List<LyricToken>,
) {
    val start: Int get() = tokens.first().start
    val end: Int get() = tokens.last().end
    val surface: String get() = tokens.joinToString("") { it.surface }

    /** the dictionary form of the word's head, what a dictionary lists it under */
    val baseForm: String get() = tokens.first().baseForm
    val headSurface: String get() = tokens.first().surface
    val partOfSpeech: String get() = tokens.first().partOfSpeech
}

object LyricWords {
    // a line is split once, then every later press on it is free; a song's worth of lines fits many times over
    private val cache = LruCache<String, List<LyricToken>>(256)

    suspend fun tokensOf(line: String): List<LyricToken> {
        cache.get(line)?.let { return it }
        return LyricsUtils.tokenizeLine(line).also { cache.put(line, it) }
    }

    // groups the line's tokens into words: a verb or adjective takes the auxiliaries, the て that links them and the helper verbs after it (食べ + て + いる, 美しかっ + た)
    fun group(tokens: List<LyricToken>): List<LyricWord> {
        val words = ArrayList<LyricWord>()
        var current = ArrayList<LyricToken>()
        for (token in tokens) {
            val head = current.firstOrNull()
            if (head != null && head.inflects() && token.endsVerb()) {
                current.add(token)
                continue
            }
            if (current.isNotEmpty()) words.add(LyricWord(current))
            current = arrayListOf(token)
        }
        if (current.isNotEmpty()) words.add(LyricWord(current))
        return words
    }

    // the word under character [offset], or the nearest one before it when the press lands on a space
    fun wordAt(words: List<LyricWord>, offset: Int): LyricWord? {
        val real = words.filter { it.surface.isNotBlank() }
        return real.firstOrNull { offset >= it.start && offset < it.end }
            ?: real.lastOrNull { it.end <= offset }
            ?: real.firstOrNull()
    }

    private fun LyricToken.inflects() = partOfSpeech == "動詞" || partOfSpeech == "形容詞" || partOfSpeech == "助動詞"

    private fun LyricToken.endsVerb(): Boolean = when (partOfSpeech) {
        "助動詞" -> true
        // て, で, ちゃ: the particles that hand a verb on to the next helper, not が or けど that start a new clause
        "助詞" -> partOfSpeechDetail == "接続助詞" && surface in LinkingParticles
        // いる in 食べている, しまう in 食べてしまう
        "動詞" -> partOfSpeechDetail == "非自立" || partOfSpeechDetail == "接尾"
        "形容詞" -> partOfSpeechDetail == "非自立" || partOfSpeechDetail == "接尾"
        else -> false
    }

    private val LinkingParticles = setOf("て", "で", "ちゃ", "じゃ", "ば")
}
