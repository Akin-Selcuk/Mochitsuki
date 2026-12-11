// LocalLinkText.kt

package com.mochyy.mochymusic.locallink

import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a title or artist into the plain form two copies of the same song share, so a file's tags and
 * YouTube Music's names can be compared: full-width letters become normal ones, accents go, "(feat. …)"
 * and "- Remaster" go, case and punctuation go.
 *
 * NFKC, not the NFKD the import matcher uses: NFKD splits が into か plus a mark, and dropping marks
 * would then make different Japanese words the same.
 */
object LocalLinkText {
    // words in brackets that never change the recording: features, remasters, a single's edit
    private val NoiseWords = Regex(
        "\\b(feat|ft|featuring|with|remaster|remastered|re-master|radio edit|single version|album version|" +
            "original mix|explicit|clean|official|audio|lyric|lyrics|mv|pv|hq|hd|mono|stereo|bonus track)\\b",
    )

    // brackets of every kind a title carries them in, after NFKC turned （）［］ into ()[]
    private val Bracketed = Regex("[(\\[【「『〔]([^)\\]】」』〕]*)[)\\]】」』〕]")

    // " - 2011 Remaster", " - Radio Edit", " – Remastered" at the end
    private val DashSuffix = Regex("\\s[-–—]\\s[^-–—]*\\b(remaster|remastered|radio edit|single version|mono|stereo)\\b.*$")

    // " feat. Someone" with no brackets around it
    private val FeatTail = Regex("\\s(feat\\.?|ft\\.?|featuring)\\s.*$")

    // words that do mean another recording, so a file and a song only one of them has it on rarely match
    private val VersionWords = listOf(
        "live", "acoustic", "remix", "instrumental", "inst", "karaoke", "off vocal", "tv size", "tv ver",
        "short ver", "demo", "cover", "sped up", "slowed", "nightcore", "piano ver", "orchestra",
    )

    // where one artist ends and the next begins in an artist line
    private val ArtistSplit = Regex("\\s*(,|&|;|/|、|×|\\sx\\s|\\sand\\s|\\sfeat\\.?\\s|\\sft\\.?\\s|\\sfeaturing\\s|\\svs\\.?\\s)\\s*")

    // the combining accents latin letters use; kana's dakuten (U+3099, U+309A) are left alone
    private val LatinAccents = Regex("[\\u0300-\\u036f]")

    private val NotLetterOrDigit = Regex("[^\\p{L}\\p{N}]+")

    /** NFKC, lower case, latin accents gone */
    private fun fold(text: String): String {
        val wide = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val bare = LatinAccents.replace(Normalizer.normalize(wide, Normalizer.Form.NFD), "")
        return Normalizer.normalize(bare, Normalizer.Form.NFC)
    }

    private fun squash(text: String) = NotLetterOrDigit.replace(text, " ").trim()

    /** "Ｌｅｍｏｎ（feat. X） - 2011 Remaster" as "lemon" */
    fun title(raw: String): String {
        var text = fold(raw)
        text = Bracketed.replace(text) { if (NoiseWords.containsMatchIn(it.groupValues[1])) " " else it.value }
        text = DashSuffix.replace(text, "")
        text = FeatTail.replace(text, "")
        return squash(text).ifEmpty { squash(fold(raw)) }
    }

    /** every artist in an artist line, each in its plain form */
    fun artists(raw: String): Set<String> =
        fold(raw).split(ArtistSplit).map(::squash).filter { it.isNotEmpty() }.toSet()

    /** the version words in a title, like live or instrumental, looked for before they're cleaned away */
    fun versionTags(raw: String): Set<String> {
        val text = " " + squash(fold(raw)) + " "
        return VersionWords.filterTo(HashSet()) { " $it " in text }
    }

    /** how alike two plain strings are, 0 to 1: the better of letter-by-letter and word-by-word */
    fun similarity(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        val longest = max(a.length, b.length)
        val byLetters = 1f - levenshtein(a, b).toFloat() / longest
        val wordsA = a.split(' ').toSet()
        val wordsB = b.split(' ').toSet()
        val byWords = (wordsA intersect wordsB).size.toFloat() / (wordsA union wordsB).size
        return max(byLetters, byWords)
    }

    /** the best likeness between any artist of one side and any of the other, so one shared artist is enough */
    fun artistSimilarity(a: Set<String>, b: Set<String>): Float =
        a.maxOfOrNull { one -> b.maxOfOrNull { other -> similarity(one, other) } ?: 0f } ?: 0f

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
