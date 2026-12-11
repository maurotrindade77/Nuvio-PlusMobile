package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Media3ControlledSourceTest {
    private val hls = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:42
        #EXTINF:6.0,
        segment.ts
    """.trimIndent()

    @Test
    fun negotiatedHlsAndDashBodiesAreAcceptedByRealMedia3Parsers() = runBlocking {
        val dash = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- fixture -->
            <MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT6S">
              <Period id="p0" start="PT0S">
                <AdaptationSet mimeType="video/mp4">
                  <Representation id="v0" bandwidth="1000">
                    <BaseURL>movie.mp4</BaseURL>
                  </Representation>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val uri = Uri.parse("https://example.test/media")
        assertEquals(MimeTypes.APPLICATION_MPD, ManifestPrefix.read(("\uFEFF" + dash).byteInputStream()))
        assertEquals(1, DashManifestParser().parse(uri, ("\uFEFF" + dash).byteInputStream()).periodCount)
        val extendedDash = dash.replace("<!-- fixture -->", "<?fixture settings?>\n<!DOCTYPE MPD [<!ELEMENT MPD ANY>]>")
        assertEquals(MimeTypes.APPLICATION_MPD, ManifestPrefix.read(extendedDash.byteInputStream()))
        assertEquals(1, DashManifestParser().parse(uri, extendedDash.byteInputStream()).periodCount)
        assertNull(ManifestPrefix.read("<!DOCTYPE MPD SYSTEM 'https://example.test/dtd'><MPD/>".byteInputStream()))
        assertNull(ManifestPrefix.read("<!DOCTYPE MPD [<!ENTITY t SYSTEM 'file:///private'>]><MPD/>".byteInputStream()))
        assertNull(ManifestPrefix.read("<?fixture settings?><MPD type=\"static\"".byteInputStream()))

        MockWebServer().use { server ->
            server.enqueue(MockResponse().addHeader("Content-Type", "application/octet-stream"))
            server.enqueue(MockResponse().setResponseCode(206).setBody(hls))
            val url = server.url("/playlist.txt")
            assertEquals(MimeTypes.APPLICATION_M3U8, probeMimeType(url.toString(), emptyMap()))
            assertEquals(2, server.requestCount)
            val playlist = assertIs<HlsMediaPlaylist>(HlsPlaylistParser().parse(Uri.parse(url.toString()), hls.byteInputStream()))
            assertEquals(42L, playlist.mediaSequence)
            assertEquals("segment.ts", playlist.segments.single().url)
        }
    }

    @Test
    fun lateMedia3RequestsUseTheEffectivePlaylistOriginAndRestoreHeadersOnlyAtOriginalOrigin() {
        MockWebServer().use { original ->
            MockWebServer().use { cdn ->
                val url = original.url("/master.m3u8")
                original.enqueue(MockResponse().setResponseCode(307).addHeader("Location", cdn.url("/live/index.m3u8").toString()))
                cdn.enqueue(MockResponse().setBody(hls))
                val factory = PlayerPlaybackNetworking.createHttpDataSourceFactory(
                    defaultHeaders = mapOf("Authorization" to "Bearer synthetic", "X-Provider" to "fixture"),
                    sourceUrl = url.toString(),
                )
                val manifest = factory.createDataSource()
                manifest.open(DataSpec(Uri.parse(url.toString())))
                val resolved = requireNotNull(manifest.uri).toString()
                manifest.close()

                assertEquals(cdn.url("/live/index.m3u8").toString(), resolved)
                assertEquals("Bearer synthetic", original.takeRequest().getHeader("Authorization"))
                assertNull(cdn.takeRequest().getHeader("Authorization"))

                val resources = listOf("segment.ts", "audio.aac", "key.bin", "subs.vtt")
                for (path in resources) {
                    cdn.enqueue(MockResponse().setResponseCode(206).addHeader("Content-Range", "bytes 5-6/20").setBody("ok"))
                    val resourceUrl = java.net.URI.create(resolved).resolve(path).toString()
                    val source = factory.createDataSource()
                    source.open(DataSpec.Builder().setUri(resourceUrl).setPosition(5).setLength(2).build())
                    source.close()
                    val request = cdn.takeRequest()
                    assertEquals("/live/$path", request.path)
                    assertEquals("bytes=5-6", request.getHeader("Range"))
                    assertNull(request.getHeader("Authorization"))
                    assertNull(request.getHeader("X-Provider"))
                }

                original.enqueue(MockResponse().setBody(hls))
                val reload = factory.createDataSource()
                reload.open(DataSpec(Uri.parse(url.toString())))
                reload.close()
                assertEquals("Bearer synthetic", original.takeRequest().getHeader("Authorization"))
                assertEquals(2, original.requestCount)
                assertEquals(5, cdn.requestCount)
            }
        }
    }
}
