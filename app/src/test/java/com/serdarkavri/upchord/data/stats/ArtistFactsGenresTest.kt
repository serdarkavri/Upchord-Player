package com.serdarkavri.upchord.data.stats

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Reading genres out of a MusicBrainz artist search.
 *
 * The answers below are real `ws/2/artist/?query=artist:"…"&fmt=json&limit=5`
 * responses captured on 2026-12-13, cut down to the fields the parser reads and
 * to a sample of each artist's aliases and tags. The tags keep their original
 * order and votes, which is the point: MusicBrainz does not sort them.
 */
class ArtistFactsGenresTest {

    private val radiohead = """
        {"artists": [
          {"id": "a74b1b7f-71a5-4011-9441-d0b5e4122711", "score": 100, "name": "Radiohead",
           "aliases": [{"name": "r/head"}, {"name": "Radio Head"}],
           "tags": [
             {"count": 19, "name": "rock"},
             {"count": 14, "name": "electronic"},
             {"count": 0, "name": "post-rock"},
             {"count": 43, "name": "alternative rock"},
             {"count": 14, "name": "british"},
             {"count": 5, "name": "indie rock"},
             {"count": 30, "name": "art rock"},
             {"count": -1, "name": "england"}
           ]},
          {"id": "3ecaa799-94ae-45cd-9ad1-bcabae4073e1", "score": 57, "name": "radiohead 3"},
          {"id": "118b7a68-9249-4f5a-91f4-1fd046c07f8f", "score": 57, "name": "DJ Radiohead"}
        ]}
    """.trimIndent()

    private val beyonce = """
        {"artists": [
          {"id": "859d0860-d480-4efd-970c-c05d5f1776b8", "score": 100, "name": "Beyoncé",
           "aliases": [{"name": "Sasha Fierce"}, {"name": "Beyoncé Knowles"}],
           "tags": [
             {"count": 20, "name": "pop"},
             {"count": 0, "name": "rap"},
             {"count": 5, "name": "dance"},
             {"count": 5, "name": "hip hop"},
             {"count": -2, "name": "hard rock"},
             {"count": 7, "name": "soul"},
             {"count": -2, "name": "rnb"},
             {"count": 3, "name": "2000s"},
             {"count": 8, "name": "pop rap"},
             {"count": 16, "name": "r&b"},
             {"count": 8, "name": "contemporary r&b"}
           ]},
          {"id": "569f3f0d-ba19-42f8-a12d-a69a6caf9fe1", "score": 62, "name": "Beyonce Bowels"}
        ]}
    """.trimIndent()

    private val tarkan = """
        {"artists": [
          {"id": "4ec2451d-ed0c-4273-b683-4c1312df25fd", "score": 100, "name": "Tarkan",
           "aliases": [{"name": "Tarkan Tevetoğlu"}],
           "tags": [
             {"count": 2, "name": "turkish"},
             {"count": 3, "name": "pop"},
             {"count": 0, "name": "aslı"}
           ]},
          {"id": "a6a70a9c-a17a-46cd-8a12-ba3fe69f1036", "score": 73, "name": "DJ Tarkan",
           "aliases": [{"name": "Tarkan Örs"}]}
        ]}
    """.trimIndent()

    @Test
    fun `tags are taken most voted first`() {
        // "alternative rock" (43) beats "rock" (19), though "rock" is listed first;
        // "art rock" (30) sits between them but is not in the vocabulary.
        assertEquals(listOf("Alternative Rock", "Rock"), ArtistFacts.genresFromMusicBrainz(radiohead, "Radiohead"))
    }

    @Test
    fun `accents and case do not stop a match`() {
        assertEquals(listOf("Pop", "R&B"), ArtistFacts.genresFromMusicBrainz(beyonce, "beyonce"))
    }

    @Test
    fun `an alias identifies the artist`() {
        assertEquals(listOf("Pop"), ArtistFacts.genresFromMusicBrainz(tarkan, "Tarkan Tevetoğlu"))
        assertEquals(
            listOf("Alternative Rock", "Rock"),
            ArtistFacts.genresFromMusicBrainz(radiohead, "r/head"),
        )
    }

    @Test
    fun `tags that are not genres are dropped`() {
        // "turkish" is a nationality, not a genre.
        assertEquals(listOf("Pop"), ArtistFacts.genresFromMusicBrainz(tarkan, "Tarkan"))
    }

    @Test
    fun `a namesake does not lend its tags`() {
        // "DJ Radiohead" is in the answer but has no tags; Radiohead's are not its.
        assertEquals(emptyList<String>(), ArtistFacts.genresFromMusicBrainz(radiohead, "DJ Radiohead"))
        assertEquals(emptyList<String>(), ArtistFacts.genresFromMusicBrainz(radiohead, "Thom Yorke"))
    }

    @Test
    fun `an unreadable answer gives no genres`() {
        assertEquals(emptyList<String>(), ArtistFacts.genresFromMusicBrainz("", "Radiohead"))
        assertEquals(
            emptyList<String>(),
            ArtistFacts.genresFromMusicBrainz(
                """{"error": "The MusicBrainz web server is currently busy. Please try again later."}""",
                "Radiohead",
            ),
        )
    }
}
