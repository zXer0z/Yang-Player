package com.yang.player.online

import com.grack.nanojson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InnerTubeAudioClientTest {

    private val sampleUa = InnerTubeAudioClient.visionOsUserAgent("US")

    @Test
    fun parsePlayerResponsePrefersOriginalOpus251AndSkipsCipherDrcDubAndSurround() {
        val json = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": {
                "lengthSeconds": "215",
                "isLiveContent": false,
                "thumbnail": {
                  "thumbnails": [
                    { "url": "https://i.ytimg.com/vi/abc12345678/default.jpg", "width": 120 },
                    { "url": "https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg", "width": 1280 }
                  ]
                }
              },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 160000,
                    "signatureCipher": "s=abc&url=https://rr1.googlevideo.com/videoplayback?itag=251"
                  },
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 160000,
                    "isDrc": true,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=251&drc=1"
                  },
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 160000,
                    "audioTrack": { "id": "en.10", "audioIsDefault": false },
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=251&dub=1"
                  },
                  {
                    "itag": 328,
                    "mimeType": "audio/mp4; codecs=\"ec-3\"",
                    "averageBitrate": 384000,
                    "audioChannels": 6,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=328&surround=1"
                  },
                  {
                    "itag": 140,
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 129000,
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=140&ok=1"
                  },
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 135000,
                    "audioTrack": { "id": "es.4", "audioIsDefault": true },
                    "url": "https://rr1.googlevideo.com/videoplayback?itag=251&best=1"
                  }
                ]
              }
            }
        """.trimIndent()

        val result = InnerTubeAudioClient.parsePlayerResponse(
            json = json,
            blockedItags = emptySet(),
            requiredItag = null,
            userAgent = sampleUa,
            clientName = "VISIONOS"
        )

        assertNotNull(result)
        result!!
        assertEquals("251", result.itag)
        assertTrue(result.url.endsWith("best=1"))
        assertEquals(sampleUa, result.userAgent)
        assertEquals("VISIONOS", result.clientName)
        assertEquals(215_000L, result.durationMs)
        assertEquals("https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg", result.thumbnailUrl)
    }

    @Test
    fun parsePlayerResponseRespectsBlockedItagsAndRequiredItag() {
        val json = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "lengthSeconds": "180", "isLiveContent": false },
              "streamingData": {
                "adaptiveFormats": [
                  {
                    "itag": 251,
                    "mimeType": "audio/webm; codecs=\"opus\"",
                    "averageBitrate": 140000,
                    "url": "https://rr2.googlevideo.com/videoplayback?itag=251"
                  },
                  {
                    "itag": 140,
                    "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                    "averageBitrate": 128000,
                    "url": "https://rr2.googlevideo.com/videoplayback?itag=140"
                  }
                ]
              }
            }
        """.trimIndent()

        val fallback = InnerTubeAudioClient.parsePlayerResponse(
            json = json,
            blockedItags = setOf("251"),
            requiredItag = null,
            userAgent = sampleUa,
            clientName = "VISIONOS"
        )
        assertEquals("140", fallback?.itag)

        val exact = InnerTubeAudioClient.parsePlayerResponse(
            json = json,
            blockedItags = emptySet(),
            requiredItag = "140",
            userAgent = sampleUa,
            clientName = "VISIONOS"
        )
        assertEquals("140", exact?.itag)

        val missing = InnerTubeAudioClient.parsePlayerResponse(
            json = json,
            blockedItags = emptySet(),
            requiredItag = "141",
            userAgent = sampleUa,
            clientName = "VISIONOS"
        )
        assertNull(missing)
    }

    @Test
    fun parsePlayerResponseRejectsNonOkStatusLiveContentAndUnsafeUrls() {
        val unplayable = """
            {
              "playabilityStatus": { "status": "LOGIN_REQUIRED" },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 140, "mimeType": "audio/mp4", "url": "https://rr1.googlevideo.com/videoplayback?itag=140" }
                ]
              }
            }
        """.trimIndent()
        assertNull(InnerTubeAudioClient.parsePlayerResponse(unplayable, emptySet(), null, sampleUa, "VISIONOS"))

        val live = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "lengthSeconds": "0", "isLiveContent": true },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 140, "mimeType": "audio/mp4", "url": "https://rr1.googlevideo.com/videoplayback?itag=140" }
                ]
              }
            }
        """.trimIndent()
        assertNull(InnerTubeAudioClient.parsePlayerResponse(live, emptySet(), null, sampleUa, "VISIONOS"))

        val unsafeHostAndHttp = """
            {
              "playabilityStatus": { "status": "OK" },
              "videoDetails": { "lengthSeconds": "100", "isLiveContent": false },
              "streamingData": {
                "adaptiveFormats": [
                  { "itag": 251, "mimeType": "audio/webm", "url": "http://rr1.googlevideo.com/videoplayback?itag=251" },
                  { "itag": 140, "mimeType": "audio/mp4", "url": "https://evil.example.com/videoplayback?itag=140" }
                ]
              }
            }
        """.trimIndent()
        assertNull(InnerTubeAudioClient.parsePlayerResponse(unsafeHostAndHttp, emptySet(), null, sampleUa, "VISIONOS"))
    }

    @Test
    fun buildRequestBodyProducesValidVisionOsPayload() {
        val json = JsonParser.`object`().from(
            InnerTubeAudioClient.buildRequestBody(
                videoId = "t4-VG8vqbu8",
                visitorData = "CgsVisitorDataExample",
                cpn = "AbCdEfGhIjKlMnOp",
                hl = "es",
                gl = "PE"
            )
        )
        assertEquals("t4-VG8vqbu8", json.getString("videoId"))
        assertEquals("AbCdEfGhIjKlMnOp", json.getString("cpn"))
        assertEquals(true, json.getBoolean("contentCheckOk"))
        assertEquals(true, json.getBoolean("racyCheckOk"))
        val client = json.getObject("context").getObject("client")
        assertEquals("VISIONOS", client.getString("clientName"))
        assertEquals("1.04", client.getString("clientVersion"))
        assertEquals("CgsVisitorDataExample", client.getString("visitorData"))
        assertEquals("MOBILE", client.getString("platform"))
        assertEquals("WATCH", client.getString("clientScreen"))
        assertEquals("RealityDevice17,1", client.getString("deviceModel"))
        assertEquals("es", client.getString("hl"))
        assertEquals("PE", client.getString("gl"))
    }

    @Test
    fun appendCpnAppendsWithoutDuplicating() {
        val base = "https://rr1.googlevideo.com/videoplayback?itag=251&n=abc"
        val withCpn = InnerTubeAudioClient.appendCpn(base, "NonCe123")
        assertEquals("$base&cpn=NonCe123", withCpn)
        assertEquals(withCpn, InnerTubeAudioClient.appendCpn(withCpn, "Other456"))
    }
}
