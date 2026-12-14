package com.nuvio.app.features.player

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ScopedManifestTest {
    @Test fun signedRedirectPlaylistUsesFinalBaseAndPerOriginAuthIncludingKeyAndMap() {
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                val mode = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
                val scope = PlaybackHttpScope(mode, currentConfiguration = { mode })
                val upstream = OkHttpClient.Builder().dispatcher(scope.dispatcher).followRedirects(false)
                    .addInterceptor(MediaRedirects()).build()
                val local = OkHttpClient()
                fun read(url: String) = local.newCall(Request.Builder().url(url).build()).execute().use {
                    assertEquals(200, it.code)
                    it.body.string()
                }
                MpvSessionTransport(scope, upstream) { true }.use { transport ->
                    val root = transport.register(a.url("/start").toString(), mapOf("Authorization" to "private"))
                    a.enqueue(MockResponse().setResponseCode(307).setHeader("Location", b.url("/new/master?token=hidden")))
                    b.enqueue(MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1234\nchild.m3u8\n"))
                    b.enqueue(MockResponse().setBody("""#EXTM3U
#EXT-X-KEY:METHOD=AES-128,URI="${a.url("/key?token=hidden")}"
#EXT-X-MAP:URI="init.mp4"
#EXT-X-DISCONTINUITY
#EXT-X-BYTERANGE:256@0
part.m4s
"""))
                    val playlist = read(read(root).trim().substringAfterLast('\n'))
                    assertFalse("hidden" in playlist)
                    assertTrue("#EXT-X-BYTERANGE:256@0" in playlist)
                    val children = Regex("http://[^\\s\"]+").findAll(playlist).map { it.value }.toList()
                    assertEquals(3, children.size)
                    a.enqueue(MockResponse().setBody("key"))
                    b.enqueue(MockResponse().setBody("init"))
                    b.enqueue(MockResponse().setBody("part"))
                    assertEquals(listOf("key","init","part"), children.map(::read))
                    repeat(2) { assertEquals("private", a.takeRequest().getHeader("Authorization")) }
                    for (path in listOf("/new/master?token=hidden", "/new/child.m3u8","/new/init.mp4","/new/part.m4s")) {
                        val req = b.takeRequest()
                        assertEquals(path, req.path)
                        assertNull(req.getHeader("Authorization"))
                    }
                }
            }
        }
    }

    @Test fun dashResolvesTimelineTemplateAndInitializationUsingBaseUrl() {
        val xml = """<MPD type="static" mediaPresentationDuration="PT4S" minBufferTime="PT1S">
            <BaseURL>dir/</BaseURL><Period><AdaptationSet contentType="video" mimeType="video/mp4">
            <Representation id="0" codecs="avc1.42c01f" bandwidth="200000" width="320" height="180">
            <SegmentTemplate timescale="1" initialization="start.mp4" media="s${'$'}Number${'$'}.m4s" startNumber="10">
            <SegmentTimeline><S t="0" d="2" r="1"/></SegmentTimeline></SegmentTemplate>
            </Representation></AdaptationSet></Period></MPD>"""
        val base = "https://media.example/new/main.mpd".toHttpUrl()
        val urls = mutableListOf<String>()
        val rewrite = ScopedManifest { url, ext, index -> urls += url; "local$index.$ext" }
        assertTrue("local0.m3u8" in rewrite.dash(xml, base, null))
        assertTrue("#EXT-X-ENDLIST" in rewrite.dash(xml, base, 0))
        assertEquals(listOf("start.mp4","s10.m4s","s11.m4s").map { "https://media.example/new/dir/$it" }, urls.drop(1))
        assertFails { rewrite.dash(xml.replace("r=\"1\"", "r=\"999999999\""), base, null) }
        assertFails { rewrite.dash(xml.replace("<Period>", "<Period><ContentProtection/>"), base, null) }
        assertFails { rewrite.hls("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"other\"") }
    }

    @Test fun rollingDashRenditionFetchesTheNewMpdWithoutLeakingTheSignedBase() {
        MockWebServer().use { origin ->
            val config = PlaybackHttpConfiguration(PlaybackHttpMode.AlwaysAllow)
            val scope = PlaybackHttpScope(config, currentConfiguration = { config })
            val client = OkHttpClient.Builder().dispatcher(scope.dispatcher).build()
            fun fetch(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use {
                assertEquals(200, it.code)
                it.body.string()
            }
            fun enqueue(sequence: Int) {
                origin.enqueue(MockResponse().setHeader("Content-Type","application/octet-stream").setBody("""
                    <MPD type="dynamic" availabilityStartTime="2026-01-01T00:00:00Z" minimumUpdatePeriod="PT2S" minBufferTime="PT1S">
                      <Period start="PT0S"><AdaptationSet contentType="video" mimeType="video/mp4">
                        <Representation id="v" codecs="avc1.42c01f" bandwidth="200000" width="320" height="180">
                          <SegmentTemplate timescale="1" initialization="init.mp4" media="v${'$'}Number${'$'}.m4s" startNumber="$sequence">
                            <SegmentTimeline><S t="${sequence * 2}" d="2" r="1"/></SegmentTimeline>
                          </SegmentTemplate>
                        </Representation>
                      </AdaptationSet></Period>
                    </MPD>""".trimIndent()))
            }
            MpvSessionTransport(scope, client) { true }.use { transport ->
                val root = transport.register(origin.url("/stream?ticket=private").toString(), emptyMap())
                enqueue(15)
                val master = fetch(root)
                assertFalse("private" in master)
                val rendition = master.trim().substringAfterLast('\n')
                enqueue(15)
                val previous = fetch(rendition)
                enqueue(16)
                val updated = fetch(rendition)
                assertTrue("#EXT-X-MEDIA-SEQUENCE:15" in previous)
                assertTrue("#EXT-X-MEDIA-SEQUENCE:16" in updated)
                assertFalse("#EXT-X-ENDLIST" in updated)
                assertTrue(previous.trim().substringAfterLast('\n') in updated)
                repeat(3) { assertEquals("/stream?ticket=private",origin.takeRequest().path) }
                origin.enqueue(MockResponse().setBody("fragment"))
                assertEquals("fragment",fetch(updated.trim().substringAfterLast('\n')))
                assertEquals("/v17.m4s",origin.takeRequest().path)
            }
        }
    }
}
