package com.mochyy.mochymusic.locallink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLinkMatcherTest {
    private fun file(title: String, artist: String, seconds: Int, uri: String = "content://$title/$artist/$seconds") =
        LocalFileEntity(
            uri = uri, treeUri = "tree", name = "$title.flac", title = title, artist = artist, album = null,
            durationSec = seconds, mimeType = "audio/flac", sampleRate = 96000, bitDepth = 24, bitrate = null,
            size = 1, lastModified = 1, normTitle = LocalLinkText.title(title),
        )

    @Test
    fun `same song same artist is a sure link`() {
        val song = SongQuery("id", "Lemon", listOf("Kenshi Yonezu"), 255)
        val best = LocalLinkMatcher.best(song, listOf(file("Lemon", "Kenshi Yonezu", 256)))!!
        assertTrue(best.score >= LocalLinkMatcher.SureAt)
    }

    @Test
    fun `same title with the artist in kanji links but asks for a review`() {
        val song = SongQuery("id", "Lemon", listOf("Kenshi Yonezu"), 255)
        val best = LocalLinkMatcher.best(song, listOf(file("Lemon", "米津玄師", 255)))!!
        assertTrue(best.score >= LocalLinkMatcher.LinkAt)
        assertTrue(best.score < LocalLinkMatcher.SureAt)
    }

    @Test
    fun `full-width tags and a remaster suffix still match`() {
        val song = SongQuery("id", "Ｙｅｓｔｅｒｄａｙ - Remastered 2009", listOf("The Beatles"), 125)
        val best = LocalLinkMatcher.best(song, listOf(file("Yesterday", "The Beatles", 126)))!!
        assertTrue(best.score >= LocalLinkMatcher.SureAt)
    }

    @Test
    fun `more than three seconds apart never links automatically`() {
        val song = SongQuery("id", "Lemon", listOf("Kenshi Yonezu"), 255)
        assertNull(LocalLinkMatcher.best(song, listOf(file("Lemon", "Kenshi Yonezu", 260))))
    }

    @Test
    fun `a live file doesn't link to the studio song`() {
        val song = SongQuery("id", "Lemon", listOf("Kenshi Yonezu"), 255)
        assertNull(LocalLinkMatcher.best(song, listOf(file("Lemon (Live)", "Kenshi Yonezu", 255))))
    }

    @Test
    fun `top lists the closest files first whatever their length`() {
        val song = SongQuery("id", "Lemon", listOf("Kenshi Yonezu"), 255)
        val top = LocalLinkMatcher.top(
            song,
            listOf(file("Flamingo", "Kenshi Yonezu", 255), file("Lemon", "Kenshi Yonezu", 270), file("Uma to Shika", "Kenshi Yonezu", 255)),
            count = 2,
        )
        assertEquals(2, top.size)
        assertEquals("Lemon", top.first().file.title)
        assertEquals(15, top.first().durationDiffSec)
    }
}
