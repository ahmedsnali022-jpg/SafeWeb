package com.safeweb.browser.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an HLS download can and cannot do, pinned so the UI cannot overpromise it. */
class HlsPlaylistTest {

    @Test
    fun aFinishedPlaylistBecomesItsSegmentsInOrder() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXTINF:10,
            seg1.ts
            #EXTINF:10,
            /abs/seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val result = HlsPlaylist.parse(playlist, "https://cdn.example.com/video/index.m3u8")
        assertTrue(result is HlsPlaylist.Result.Segments)
        val urls = (result as HlsPlaylist.Result.Segments).urls
        assertEquals(2, urls.size)
        assertEquals("https://cdn.example.com/video/seg1.ts", urls[0])
        assertEquals("https://cdn.example.com/abs/seg2.ts", urls[1])
    }

    @Test
    fun aLivePlaylistIsRefused() {
        val playlist = "#EXTM3U\n#EXTINF:10,\nseg1.ts\n"
        val result = HlsPlaylist.parse(playlist, "https://cdn.example.com/live.m3u8")
        assertTrue(result is HlsPlaylist.Result.Refused)
        assertTrue((result as HlsPlaylist.Result.Refused).reason.contains("live"))
    }

    @Test
    fun anEncryptedPlaylistIsRefused() {
        val playlist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:10,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertTrue(HlsPlaylist.parse(playlist, "https://cdn.example.com/v.m3u8") is HlsPlaylist.Result.Refused)
    }

    @Test
    fun aMasterPlaylistSaysWhatToDoInsteadOfSilentlyPickingOne() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            low.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2000000
            high.m3u8
        """.trimIndent()
        val result = HlsPlaylist.parse(playlist, "https://cdn.example.com/master.m3u8")
        assertTrue(result is HlsPlaylist.Result.Refused)
        assertTrue((result as HlsPlaylist.Result.Refused).reason.contains("high.m3u8"))
    }
}
