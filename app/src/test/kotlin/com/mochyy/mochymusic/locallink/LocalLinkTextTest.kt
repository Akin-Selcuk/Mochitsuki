package com.mochyy.mochymusic.locallink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalLinkTextTest {
    @Test
    fun `full-width letters and brackets read as normal ones`() {
        assertEquals("lemon", LocalLinkText.title("Ｌｅｍｏｎ"))
        assertEquals("lemon", LocalLinkText.title("Lemon（feat. 米津玄師）"))
    }

    @Test
    fun `half-width katakana becomes normal katakana`() {
        assertEquals(LocalLinkText.title("ガラス"), LocalLinkText.title("ｶﾞﾗｽ"))
    }

    @Test
    fun `dakuten are kept so different words stay different`() {
        assertNotEquals(LocalLinkText.title("かき"), LocalLinkText.title("がき"))
    }

    @Test
    fun `features and remasters are dropped`() {
        assertEquals("yesterday", LocalLinkText.title("Yesterday - Remastered 2009"))
        assertEquals("yesterday", LocalLinkText.title("Yesterday (2009 Remaster)"))
        assertEquals("song", LocalLinkText.title("Song feat. Someone"))
        assertEquals("song", LocalLinkText.title("Song [ft. Someone]"))
    }

    @Test
    fun `a version in brackets is kept`() {
        assertEquals("song live", LocalLinkText.title("Song (Live)"))
        assertTrue("live" in LocalLinkText.versionTags("Song (Live)"))
        assertTrue("off vocal" in LocalLinkText.versionTags("Song (Off Vocal)"))
    }

    @Test
    fun `latin accents go`() {
        assertEquals("beyonce", LocalLinkText.title("Beyoncé"))
    }

    @Test
    fun `an artist line splits into its artists`() {
        assertEquals(setOf("yoasobi", "ikura"), LocalLinkText.artists("YOASOBI & ikura"))
        assertEquals(setOf("a", "b", "c"), LocalLinkText.artists("A, B feat. C"))
    }

    @Test
    fun `one shared artist is a full artist match`() {
        assertEquals(1f, LocalLinkText.artistSimilarity(setOf("yoasobi"), setOf("yoasobi", "ikura")))
    }

    @Test
    fun `flac streaminfo gives rate and depth`() {
        // fLaC, a STREAMINFO header, block sizes and frame sizes, then 96000 Hz, 2 channels, 24 bits
        val bytes = ByteArray(22)
        "fLaC".toByteArray().copyInto(bytes)
        // 96000 = 0x17700 -> 20 bits 0001 0111 0111 0000 0000, then 001 (2 channels) and 10111 (24 bits)
        bytes[18] = 0x17
        bytes[19] = 0x70
        bytes[20] = 0x03
        bytes[21] = 0x70.toByte()
        val info = FlacHeader.parse(bytes)!!
        assertEquals(96000, info.sampleRate)
        assertEquals(24, info.bitDepth)
    }

    @Test
    fun `not a flac file`() {
        assertNull(FlacHeader.parse(ByteArray(22)))
    }
}
