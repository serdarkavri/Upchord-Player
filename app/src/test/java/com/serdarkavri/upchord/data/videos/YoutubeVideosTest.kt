package com.serdarkavri.upchord.data.videos

import com.serdarkavri.upchord.data.model.PlaybackSourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Reading youtube.com's video search answer.
 *
 * [firstPage] is cut down from a real answer for "trending" captured on
 * 2026-12-13: two of its videos, with only the fields read here, plus a live
 * stream (its length removed) and a repeat of the first video to check both are
 * dropped.
 */
class YoutubeVideosTest {

    private val firstPage = """
{
  "estimatedResults": "1000",
  "contents": {"twoColumnSearchResultsRenderer": {"primaryContents": {"sectionListRenderer": {"contents": [
    {"itemSectionRenderer": {"contents": [
      {"videoRenderer": {
  "videoId": "Jq4k_0aOmz0",
  "thumbnail": {
    "thumbnails": [
      {
        "url": "https://i.ytimg.com/vi/Jq4k_0aOmz0/hq720.jpg",
        "width": 720,
        "height": 404
      }
    ]
  },
  "title": {
    "runs": [
      {
        "text": "Tiktok Songs 2026 - Tiktok Trending 2026 - These Songs Will Make You Dance"
      }
    ]
  },
  "publishedTimeText": {
    "simpleText": "3 months ago"
  },
  "lengthText": {
    "accessibility": {
      "accessibilityData": {
        "label": "58 minutes, 37 seconds"
      }
    },
    "simpleText": "58:37"
  },
  "viewCountText": {
    "simpleText": "1,533,151 views"
  },
  "ownerText": {
    "runs": [
      {
        "text": "Love Life Lyrics"
      }
    ]
  }
}},
      {"videoRenderer": {
  "videoId": "LIVEstream1",
  "thumbnail": {
    "thumbnails": [
      {
        "url": "https://i.ytimg.com/vi/WXPfcRnz9Z8/hq720.jpg",
        "width": 720,
        "height": 404
      }
    ]
  },
  "title": {
    "runs": [
      {
        "text": "Trending - Dei V (Official Video)"
      }
    ]
  },
  "publishedTimeText": {
    "simpleText": "3 years ago"
  },
  "viewCountText": {
    "simpleText": "28,407,717 views"
  },
  "ownerText": {
    "runs": [
      {
        "text": "Dei V"
      }
    ]
  }
}},
      {"videoRenderer": {
  "videoId": "GHP804dCwrw",
  "thumbnail": {
    "thumbnails": [
      {
        "url": "https://i.ytimg.com/vi/GHP804dCwrw/hq720.jpg",
        "width": 720,
        "height": 404
      }
    ]
  },
  "title": {
    "runs": [
      {
        "text": "New Trending AI Shorts Niche 2026 | Create Viral AI Videos for Free Using Claude Ai"
      }
    ]
  },
  "publishedTimeText": {
    "simpleText": "1 day ago"
  },
  "lengthText": {
    "accessibility": {
      "accessibilityData": {
        "label": "6 minutes, 49 seconds"
      }
    },
    "simpleText": "6:49"
  },
  "viewCountText": {
    "simpleText": "11,921 views"
  },
  "ownerText": {
    "runs": [
      {
        "text": "Hyrexverse"
      }
    ]
  }
}},
      {"videoRenderer": {
  "videoId": "Jq4k_0aOmz0",
  "thumbnail": {
    "thumbnails": [
      {
        "url": "https://i.ytimg.com/vi/Jq4k_0aOmz0/hq720.jpg",
        "width": 720,
        "height": 404
      }
    ]
  },
  "title": {
    "runs": [
      {
        "text": "Tiktok Songs 2026 - Tiktok Trending 2026 - These Songs Will Make You Dance"
      }
    ]
  },
  "publishedTimeText": {
    "simpleText": "3 months ago"
  },
  "lengthText": {
    "accessibility": {
      "accessibilityData": {
        "label": "58 minutes, 37 seconds"
      }
    },
    "simpleText": "58:37"
  },
  "viewCountText": {
    "simpleText": "1,533,151 views"
  },
  "ownerText": {
    "runs": [
      {
        "text": "Love Life Lyrics"
      }
    ]
  }
}}
    ]}},
    {"continuationItemRenderer": {"trigger": "CONTINUATION_TRIGGER_ON_ITEM_SHOWN",
      "continuationEndpoint": {"continuationCommand": {"token": "EpgDEgh0cmVuZGluZw", "request": "CONTINUATION_REQUEST_TYPE_SEARCH"}}}}
  ]}}}}
}
    """

    private val nextPage = """
{
  "onResponseReceivedCommands": [{"appendContinuationItemsAction": {"continuationItems": [
    {"itemSectionRenderer": {"contents": [
      {"videoRenderer": {
  "videoId": "GHP804dCwrw",
  "thumbnail": {
    "thumbnails": [
      {
        "url": "https://i.ytimg.com/vi/GHP804dCwrw/hq720.jpg",
        "width": 720,
        "height": 404
      }
    ]
  },
  "title": {
    "runs": [
      {
        "text": "New Trending AI Shorts Niche 2026 | Create Viral AI Videos for Free Using Claude Ai"
      }
    ]
  },
  "publishedTimeText": {
    "simpleText": "1 day ago"
  },
  "lengthText": {
    "accessibility": {
      "accessibilityData": {
        "label": "6 minutes, 49 seconds"
      }
    },
    "simpleText": "6:49"
  },
  "viewCountText": {
    "simpleText": "11,921 views"
  },
  "ownerText": {
    "runs": [
      {
        "text": "Hyrexverse"
      }
    ]
  }
}}
    ]}}
  ]}}]
}
    """

    @Test
    fun readsVideosInOrderAndTheNextPageToken() {
        val page = YoutubeVideos.parse(firstPage)

        assertEquals(listOf("Jq4k_0aOmz0", "GHP804dCwrw"), page.videos.map { it.videoId })
        assertEquals("EpgDEgh0cmVuZGluZw", page.continuation)
    }

    @Test
    fun aVideoIsAPlayableVideoWithItsChannelAndLength() {
        val video = YoutubeVideos.parse(firstPage).videos.first()

        assertEquals("Tiktok Songs 2026 - Tiktok Trending 2026 - These Songs Will Make You Dance", video.title)
        assertEquals("Love Life Lyrics", video.artist)
        assertEquals("58:37", video.durationText)
        assertEquals("https://i.ytimg.com/vi/Jq4k_0aOmz0/hq720.jpg", video.thumbnailUrl)
        assertTrue(video.isVideo)
        assertNull(video.artistId)
    }

    @Test
    fun streamsWithNoLengthAreLeftOut() {
        val ids = YoutubeVideos.parse(firstPage).videos.map { it.videoId }

        assertTrue("LIVEstream1" !in ids)
    }

    @Test
    fun aContinuationAnswerHasItsRowsElsewhereAndNoFurtherPage() {
        val page = YoutubeVideos.parse(nextPage)

        assertEquals(listOf("GHP804dCwrw"), page.videos.map { it.videoId })
        assertNull(page.continuation)
    }

    @Test
    fun anAnswerWithNothingInItIsAnEmptyPage() {
        val page = YoutubeVideos.parse("{}")

        assertTrue(page.videos.isEmpty())
        assertNull(page.continuation)
    }

    @Test
    fun theFirstRequestCarriesTheQueryAndTheVideoFilter() {
        val body = YoutubeVideos.requestBody("jazz", null, Locale.forLanguageTag("tr-TR"))

        assertEquals("\"jazz\"", body["query"].toString())
        assertEquals("\"EgIQAQ==\"", body["params"].toString())
        assertTrue(body.toString().contains("\"hl\":\"tr-TR\""))
        assertTrue(body.toString().contains("\"gl\":\"TR\""))
    }

    @Test
    fun onlyAVideoQueuedFromTheTabCountsAsOne() {
        val video = YoutubeVideos.parse(firstPage).videos.first()
        val fromTab = video.copy(
            playbackSourceType = PlaybackSourceType.SEARCH,
            playbackSourceId = YoutubeVideos.QUEUE_SOURCE_ID,
        )

        assertTrue(YoutubeVideos.isFromVideosTab(fromTab))
        // The same video found through the music search is a music video.
        assertFalse(YoutubeVideos.isFromVideosTab(fromTab.copy(playbackSourceId = null)))
        // A song is never one, whatever list it was played from.
        assertFalse(YoutubeVideos.isFromVideosTab(fromTab.copy(isVideo = false)))
    }

    @Test
    fun aContinuationRequestSendsOnlyTheToken() {
        val body = YoutubeVideos.requestBody("jazz", "TOKEN", Locale.US)

        assertEquals("\"TOKEN\"", body["continuation"].toString())
        assertNull(body["query"])
        assertNull(body["params"])
    }
}
