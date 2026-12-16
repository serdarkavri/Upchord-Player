package com.serdarkavri.upchord.data.blocklist

import com.serdarkavri.upchord.data.model.ArtistRef
import com.serdarkavri.upchord.data.model.HomeShelf
import com.serdarkavri.upchord.data.model.ShelfItem
import com.serdarkavri.upchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockRulesTest {

    private fun song(id: String, artist: String, artistId: String? = null, credits: List<ArtistRef> = emptyList()) =
        Song(videoId = id, title = "t", artist = artist, thumbnailUrl = null, artistId = artistId, artists = credits)

    private fun card(title: String, subtitle: String, videoId: String? = null, browseId: String? = null) =
        ShelfItem(title = title, subtitle = subtitle, thumbnailUrl = null, videoId = videoId, browseId = browseId)

    @Test
    fun `nothing is hidden by empty rules`() {
        assertFalse(BlockRules.EMPTY.blocks(song("a", "Anyone")))
        assertFalse(BlockRules.EMPTY.blocks(card("x", "Anyone")))
    }

    @Test
    fun `a hidden song is hidden by id and nothing else`() {
        val rules = BlockRules(songs = listOf(BlockedSong("abc", "Song", "Artist")))
        assertTrue(rules.blocks(song("abc", "Someone")))
        assertFalse(rules.blocks(song("abd", "Artist")))
        assertTrue(rules.blocks(card("Song", "Artist", videoId = "abc")))
    }

    @Test
    fun `an artist is matched by channel id, by credit and by folded name`() {
        val rules = BlockRules(artists = listOf(BlockedArtist("UCbey", "Beyoncé")))
        assertTrue(rules.blocks(song("1", "Somebody", artistId = "UCbey")))
        assertTrue(rules.blocks(song("2", "Jay-Z", credits = listOf(ArtistRef("Jay-Z"), ArtistRef("Other", "UCbey")))))
        assertTrue(rules.blocks(song("3", "BEYONCE")))
        assertTrue(rules.blocks(song("4", "Jay-Z & Beyoncé")))
        assertTrue(rules.blocks(song("5", "Kendrick Lamar feat. Beyoncé")))
        assertFalse(rules.blocks(song("6", "Beyoncé Tribute Band")))
    }

    @Test
    fun `a band whose name contains another name is not caught by it`() {
        val rules = BlockRules(artists = listOf(BlockedArtist(null, "Florence")))
        assertFalse(rules.blocks(song("1", "Florence and the Machine")))
        assertTrue(rules.blocks(song("2", "Florence, Someone Else")))
    }

    @Test
    fun `feed cards are hidden by byline, by artist page and by artist card title`() {
        val rules = BlockRules(artists = listOf(BlockedArtist("UCx", "Tarkan")))
        assertTrue(rules.blocks(card("Şımarık", "Song • Tarkan", videoId = "v1")))
        assertTrue(rules.blocks(card("Karma", "Album • Tarkan • 2001", browseId = "MPRE1")))
        assertTrue(rules.blocks(card("Whatever", "Artist", browseId = "UCx")))
        assertTrue(rules.blocks(card("TARKAN", "Artist", browseId = "UCother")))
        assertFalse(rules.blocks(card("Tarkan Hits", "Playlist • YouTube Music", browseId = "VLPL1")))
    }

    @Test
    fun `shelves lose hidden cards and empty shelves go`() {
        val rules = BlockRules(songs = listOf(BlockedSong("v1", "", "")))
        val keep = HomeShelf("Keep", listOf(card("a", "b", videoId = "v2")))
        val mixed = HomeShelf("Mixed", listOf(card("a", "b", videoId = "v1"), card("c", "d", videoId = "v3")))
        val gone = HomeShelf("Gone", listOf(card("a", "b", videoId = "v1")))
        val out = listOf(keep, mixed, gone).withoutBlocked(rules)
        assertEquals(listOf("Keep", "Mixed"), out.map { it.title })
        assertEquals(listOf("v3"), out[1].items.map { it.videoId })
    }

    @Test
    fun `the lead credit is the first name in a byline`() {
        assertEquals("Jay-Z", BlockRules.leadName("Jay-Z & Beyoncé"))
        assertEquals("Florence and the Machine", BlockRules.leadName("Florence and the Machine"))
        assertNull(BlockRules.leadName("  "))
    }
}
