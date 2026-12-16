package us.chaosis.music

import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.File

class StorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val copy = File(context.filesDir, "app.json")
    private val tag = File(context.filesDir, "app.json.etag")

    @Before fun reset() {
        check(context.packageName.endsWith(".qa"))
        copy.delete()
        tag.delete()
    }

    @Test fun brokenCacheFallsBackToBundledCatalogue() {
        copy.writeText("[{}]")
        tag.writeText("stale")
        val bands = Catalogue.initial(context)
        assertTrue(bands.any { it.playable.isNotEmpty() })
        assertFalse(copy.exists())
        assertFalse(tag.exists())
    }

    @Test fun conditionalRefreshKeepsLastGoodCatalogue() {
        MockWebServer().use { server ->
            val url = server.url("/app.json").toString()
            val good = """[{"name":"One","slug":"one"}]"""
            server.enqueue(MockResponse().setBody(good).setHeader("ETag", "v1"))
            assertEquals("one", Catalogue.refresh(context, url)!!.single().slug)
            assertNull(server.takeRequest().getHeader("If-None-Match"))
            server.enqueue(MockResponse().setResponseCode(304))
            assertNull(Catalogue.refresh(context, url))
            assertEquals("v1", server.takeRequest().getHeader("If-None-Match"))
            for (bad in listOf("[]", "[{}]", "broken")) {
                server.enqueue(MockResponse().setBody(bad).setHeader("ETag", "bad"))
                assertNull(Catalogue.refresh(context, url))
                assertEquals(good, copy.readText())
                assertEquals("v1", tag.readText())
            }
        }
    }

    @Test fun partialAlbumStreamsButCannotBeMarkedComplete() {
        val fixture = Fixture()
        fixture.server.use { server ->
            val record = Release("Artist", "Partial", "", "bandcamp", server.url("/Partial").toString())
            assertEquals("Partial", Library.online(context, record).single().title)
            assertThrows(IllegalStateException::class.java) { Library.download(context, record) { false } }
            assertFalse(Library.saved(context, record))
            assertFalse(File(context.filesDir, "music/${record.key}.partial").exists())
        }
    }

    @Test fun cancellingMidDownloadRemovesStagingFiles() {
        val fixture = Fixture()
        fixture.server.use { server ->
            val record = Release("Artist", "Multi", "", "bandcamp", server.url("/Multi").toString())
            var checks = 0
            assertThrows(Library.Cancelled::class.java) { Library.download(context, record) { ++checks > 2 } }
            assertTrue(server.requestCount >= 2)
            assertFalse(Library.saved(context, record))
            assertFalse(File(context.filesDir, "music/${record.key}.partial").exists())
        }
    }

    @Test fun explicitYouTubePlaylistPreservesVideoOrder() {
        val record = Release("Band", "LP", "", "youtube", "https://www.youtube.com/playlist?list=test",
            JSONObject("""{"videos":["second","first"]}"""))
        val urls = Library.youtubeParts(context, record)!!
        assertEquals(listOf("second", "first"), urls.map { it.substringAfter("v=") })
    }

    @Test fun archiveEncodesEachPathSegmentAndPreservesTrackOrder() {
        val record = Release("Band", "LP", "", "archive", "https://archive.org/details/test",
            JSONObject("""{"item":"test","files":["disc 1/a #1.mp3","b.mp3"]}"""))
        val tracks = Library.online(context, record)
        assertEquals(listOf("a #1", "b"), tracks.map { it.title })
        assertEquals("https://archive.org/download/test/disc%201/a%20%231.mp3", tracks.first().uri.toString())
    }

    @Test fun offlineAlbumRetainsTrackOrderAfterMovingToCacheAndBack() {
        val fixture = Fixture()
        fixture.server.use { server ->
            val record = Release("Artist", "Multi", "", "bandcamp", server.url("/Multi").toString())
            Library.download(context, record) { false }
            Library.release(context, record.key)
            assertTrue(Library.isCached(context, record.key))
            assertTrue(Library.keep(context, record.key))
            assertFalse(Library.isCached(context, record.key))
            assertEquals(listOf("Multi", "Last"), Library.local(context, record).map { it.title })
        }
    }
}
