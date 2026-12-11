// LocalLinkMatcher.kt

package com.mochyy.mochymusic.locallink

import kotlin.math.abs

/** a YouTube Music song as matching sees it */
data class SongQuery(val songId: String, val title: String, val artists: List<String>, val durationSec: Int) {
    internal val normTitle = LocalLinkText.title(title)
    internal val normArtists = artists.flatMapTo(HashSet()) { LocalLinkText.artists(it) }
    internal val versionTags = LocalLinkText.versionTags(title)
}

/** one file scored against one song, for the "Change local file…" list */
data class Candidate(val file: LocalFileEntity, val score: Float, val durationDiffSec: Int)

object LocalLinkMatcher {
    /** an automatic link needs this score and a length within [MaxDurationDiffSec] */
    const val LinkAt = 0.70f

    /** an automatic link under this score is listed in Review matches */
    const val SureAt = 0.85f

    const val MaxDurationDiffSec = 3

    fun score(song: SongQuery, file: LocalFileEntity): Candidate {
        val titleSim = LocalLinkText.similarity(song.normTitle, file.normTitle)
        val artistSim = LocalLinkText.artistSimilarity(song.normArtists, LocalLinkText.artists(file.artist))
        // a length of 0 means it couldn't be read, which says nothing either way
        val diff = if (song.durationSec <= 0 || file.durationSec <= 0) 0 else abs(song.durationSec - file.durationSec)
        val versionMismatch = song.versionTags != LocalLinkText.versionTags(file.title)
        val score = combineScore(titleSim, artistSim, diff, versionMismatch).coerceIn(0f, 1f)
        return Candidate(file, score, if (song.durationSec <= 0 || file.durationSec <= 0) 0 else file.durationSec - song.durationSec)
    }

    /** the file to link automatically, or null when none is close enough */
    fun best(song: SongQuery, files: List<LocalFileEntity>): Candidate? =
        files.asSequence()
            .map { score(song, it) }
            .filter { abs(it.durationDiffSec) <= MaxDurationDiffSec && it.score >= LinkAt }
            .maxByOrNull { it.score }

    /** the [count] closest files whatever their length, for picking by hand */
    fun top(song: SongQuery, files: List<LocalFileEntity>, count: Int = 5): List<Candidate> =
        files.map { score(song, it) }.sortedByDescending { it.score }.take(count)

    /**
     * One number from 0 to 1 for how sure we are a file is this song.
     *
     * @param titleSim how alike the cleaned titles are, 0 to 1
     * @param artistSim how alike the closest pair of artists is, 0 to 1
     * @param durationDiffSec how many seconds apart the two lengths are (0 if one is unknown)
     * @param versionMismatch one side says live, instrumental, remix… and the other doesn't
     */
    internal fun combineScore(titleSim: Float, artistSim: Float, durationDiffSec: Int, versionMismatch: Boolean): Float {
        // within a second is the same master, a few seconds is a different rip or a longer fade, more is likely another take
        val durationFit = when {
            durationDiffSec <= 1 -> 1f
            durationDiffSec <= MaxDurationDiffSec -> 0.9f
            durationDiffSec <= 10 -> 0.5f
            else -> 0.2f
        }
        val mixed = 0.6f * titleSim + 0.3f * artistSim + 0.1f * durationFit
        // the same title at the same length links even when the artists don't compare, like 米津玄師 in the tags and
        // Kenshi Yonezu on youtube; it stays under SureAt so those land in Review matches to be checked
        val titleLed = if (titleSim >= 0.95f && durationDiffSec <= MaxDurationDiffSec) 0.78f * titleSim else 0f
        val score = maxOf(mixed, titleLed)
        // a live take or an instrumental is the wrong file however alike the names are
        return if (versionMismatch) score * 0.5f else score
    }
}
