package com.serdarkavri.upchord

import com.serdarkavri.upchord.data.VideoAiSignals
import com.serdarkavri.upchord.playback.audio.AiBlockStore
import com.serdarkavri.upchord.playback.audio.AiSongGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AiSongGuardTest {

    @Before
    fun setUp() {
        AiBlockStore.clear()
        AiSongGuard.clearSessionState()
    }

    @Test
    fun detectsExplicitAiAndAiCoverTitlesAcrossTurkishAndEnglish() {
        val positives = listOf(
            "Müslüm Gürses - Affet (AI Cover)" to "Müzik Kanalı",
            "Sezen Aksu Yapay Zeka Versiyon" to "Cover Kanalı",
            "Ahmet Kaya - Kum Gibi [A.I.]" to "Kayıt",
            "Tarkan - Şımarık RVC v2" to "Demo",
            "Neşet Ertaş - Gönül Dağı | AI" to "Test",
            "Drake - Song (So-VITS Cover)" to "Channel",
            "Neon Dreams - Suno v4" to "Synth",
            "Track Name (Voice Clone)" to "Studio",
            "Şarkı - Ses Klonu" to "Kanal",
            "YZ Cover - Yeni Şarkı" to "Kanal",
            "Kits.ai Vocal Cover" to "User",
            "Song #aicover #yapayzeka" to "User",
            "Normal Title" to "Turkish AI Covers",
            "Normal Title" to "Suno Music Studio",
        )
        for ((title, artist) in positives) {
            assertTrue(
                "Expected AI detection for title='$title', artist='$artist'",
                AiSongGuard.shouldHideFromSearch("vid_${title.hashCode()}", title, artist),
            )
        }
    }

    @Test
    fun preservesLegitimateSongsAndHumanCovers() {
        val negatives = listOf(
            "Rain On Me" to "Lady Gaga",
            "Drops of Jupiter" to "Train",
            "Aitana - Vas A Quedarte" to "Aitana",
            "Maiden Voyage" to "Herbie Hancock",
            "Get Lucky" to "Daft Punk",
            "Affet (Acoustic Cover)" to "Canlı Sahne",
            "Kum Gibi (Piano Cover)" to "Piyano Stüdyo",
            "Gönül Dağı (Bağlama Cover)" to "Halk Müziği",
            "Live Cover Session" to "Unplugged Band",
        )
        for ((title, artist) in negatives) {
            assertFalse(
                "False positive for title='$title', artist='$artist'",
                AiSongGuard.shouldHideFromSearch("clean_${title.hashCode()}", title, artist),
            )
        }
    }

    @Test
    fun identifiesSuspiciousCoversWithoutFlaggingHumanAcousticCovers() {
        assertTrue(AiSongGuard.isSuspiciousCoverCandidate("Müslüm Gürses - Affet (Cover)", "Kanal"))
        assertTrue(AiSongGuard.isSuspiciousCoverCandidate("Ahmet Kaya sesinden Unutamadım", "Kanal"))
        assertTrue(AiSongGuard.isSuspiciousCoverCandidate("Sezen Aksu söyleseydi", "Kanal"))
        assertFalse(AiSongGuard.isSuspiciousCoverCandidate("Affet (Acoustic Cover)", "Gitarist"))
        assertFalse(AiSongGuard.isSuspiciousCoverCandidate("Kum Gibi (Piano Cover)", "Piyanist"))
        assertFalse(AiSongGuard.isSuspiciousCoverCandidate("Affet", "Müslüm Gürses"))
    }

    @Test
    fun flagsHiddenYoutubeTagsAndSyntheticContentDisclosure() {
        val synthSignals = VideoAiSignals(
            description = "Normal description",
            keywords = emptyList(),
            channelId = "UC_synth_01",
            author = "Secret Covers",
            syntheticContentDisclosed = true,
        )
        val v1 = AiSongGuard.evaluateWatchSignals("vid_synth_1", synthSignals)
        assertNotNull(v1)
        assertEquals("youtube-synthetic", v1?.reason)
        assertTrue(AiSongGuard.shouldHideFromSearch("vid_synth_1", "Clean Title", "Secret Covers"))

        val tagSignals = VideoAiSignals(
            description = "No mention here",
            keywords = listOf("turkish pop", "rvc v2", "ai cover"),
            channelId = "UC_synth_01",
            author = "Secret Covers",
            syntheticContentDisclosed = false,
        )
        val v2 = AiSongGuard.evaluateWatchSignals("vid_synth_2", tagSignals)
        assertNotNull(v2)
        assertEquals("youtube-tags", v2?.reason)

        // Two explicit strikes from UC_synth_01 should promote the channel to the persistent blocklist
        assertTrue(
            AiSongGuard.shouldHideFromSearch(
                videoId = "vid_future_3",
                title = "Brand New Sneaky Cover",
                artist = "Secret Covers",
                artistId = "UC_synth_01",
            ),
        )
    }

    @Test
    fun multiArtistCreditNeverPoisonsChannelBlocklist() {
        assertNull(AiBlockStore.normalizeChannelName("Tarkan, Sezen Aksu"))
        assertNull(AiBlockStore.normalizeChannelName("Various Artists"))
        assertNull(AiBlockStore.normalizeChannelName("Müslüm Gürses - Topic"))
        assertEquals("cover bot", AiBlockStore.normalizeChannelName("Cover Bot"))
    }

    @Test
    fun rustCoverForensicsTriggersLowerThresholdOnSuspiciousCovers() {
        AiSongGuard.onTrackChanged("vid_cover_test")
        AiSongGuard.publishAudioMetrics(combined = 74, cover = 74, generative = 20, vocalWindows = 180)

        // Official album track stays protected at 74 even in strict mode (< 84)
        val officialVerdict = AiSongGuard.evaluateForSkip(
            videoId = "vid_cover_test",
            title = "Sen Allahın Bir Lütfusun",
            artist = "Ceren Sagu",
            album = "Sagu'dan",
            positionMs = 15_000L,
            strict = true,
            isVideo = false,
        )
        assertNull(officialVerdict)

        // Suspicious cover title triggers at >= 72 in balanced mode
        val coverVerdict = AiSongGuard.evaluateForSkip(
            videoId = "vid_cover_test",
            title = "Real Artist - Song (Cover)",
            artist = "Unknown Uploader",
            album = null,
            positionMs = 15_000L,
            strict = false,
            isVideo = true,
        )
        assertNotNull(coverVerdict)
        assertEquals("rust-ai-cover", coverVerdict?.reason)
        assertEquals(74, coverVerdict?.score)
    }

    @Test
    fun manualReplayOverridesHeuristicRustSkipButNotExplicitAi() {
        AiSongGuard.onTrackChanged("vid_fp_test")
        AiSongGuard.publishAudioMetrics(combined = 88, cover = 88, generative = 15, vocalWindows = 200)

        val first = AiSongGuard.evaluateForSkip(
            videoId = "vid_fp_test",
            title = "Normal Song",
            artist = "Real Artist",
            album = null,
            positionMs = 15_000L,
            strict = true,
        )
        assertNotNull(first)
        AiSongGuard.markBlocked("vid_fp_test", first!!)

        // Listener manually selects the same track again -> heuristic block is overridden for the session
        AiSongGuard.onUserSelectedTrack("vid_fp_test")
        AiSongGuard.onTrackChanged("vid_fp_test")
        AiSongGuard.publishAudioMetrics(combined = 88, cover = 88, generative = 15, vocalWindows = 200)
        val afterOverride = AiSongGuard.evaluateForSkip(
            videoId = "vid_fp_test",
            title = "Normal Song",
            artist = "Real Artist",
            album = null,
            positionMs = 15_000L,
            strict = true,
        )
        assertNull(afterOverride)
    }
}
