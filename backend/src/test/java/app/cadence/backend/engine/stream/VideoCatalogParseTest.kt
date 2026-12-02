package app.cadence.backend.engine.stream

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCatalogParseTest {
    @Test
    fun parsesMusicVideoAttributesAndMetadata() {
        val json = JSONObject(
            """
            {
              "id": "1539912033",
              "attributes": {
                "name": "Therefore I Am",
                "artistName": "Billie Eilish",
                "durationInMillis": 280346,
                "has4K": true,
                "hasHDR": false,
                "albumName": "Happier Than Ever",
                "releaseDate": "2020-11-12",
                "genreNames": ["Alternative", "Music"],
                "contentRating": "explicit",
                "artwork": { "url": "https://is1-ssl.mzstatic.com/image/{w}x{h}mv.jpg" },
                "previews": [{ "url": "https://video-ssl.itunes.apple.com/preview.m4v" }],
                "url": "https://music.apple.com/us/music-video/therefore-i-am/1539912033"
              }
            }
            """.trimIndent(),
        )
        val mv = VideoCatalog.parseOne(json)!!
        assertEquals("1539912033", mv.id)
        assertEquals("Therefore I Am", mv.title)
        assertEquals("Billie Eilish", mv.artist)
        assertEquals(280346L, mv.durationMs)
        assertTrue(mv.has4K)
        assertFalse(mv.hasHDR)
        assertEquals("Happier Than Ever", mv.albumName)
        assertEquals(2020, mv.year)
        assertEquals("Alternative", mv.genre)
        assertTrue(mv.isExplicit)
        assertEquals("https://is1-ssl.mzstatic.com/image/600x600mv.jpg", mv.artworkUrl)
        assertEquals("https://video-ssl.itunes.apple.com/preview.m4v", mv.previewUrl)
    }

    @Test
    fun missingIdReturnsNull() {
        assertNull(VideoCatalog.parseOne(JSONObject("{}")))
    }
}
