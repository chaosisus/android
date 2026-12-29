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

    @Test fun fullVideoUsesCatalogueMetadataEvenForOldDownloads() {
        val ep = Release("Kulara", "5 Pieces Songs", "1999", "youtube", "https://example.org/kulara")
        val dir = Library.cached(context, ep.key)
        dir.mkdirs()
        try {
            val rows = File(dir, "tracks.json")
            rows.writeText("""[["Kulara - 5 Pieces Songs (1999) [Full EP]", "ep.webm"]]""")
            val metadata = Library.local(context, ep).single().item(ep).mediaMetadata
            assertEquals(ep.title, metadata.title)
            assertEquals(ep.title, metadata.albumTitle)
            assertEquals(ep.band, metadata.artist)
            rows.writeText("""[["Two Suns Day", "1.webm"], ["Your Own Gain", "2.webm"]]""")
            assertEquals(listOf("Two Suns Day", "Your Own Gain"), Library.local(context, ep).map { it.title })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun legacyFeedRetainsDatesFromBundleAndUpdatesOtherFields() {
        val band = Catalogue.initial(context).first { b -> b.records.any { it.releaseDate() != null } }
        val record = band.records.first { it.releaseDate() != null }
        val date = record.releaseDate()
        band.records.forEach { it.remove("release_date") }
        band.data.put("name", "Updated")
        copy.writeText("[${band.data}]")
        val updated = Catalogue.initial(context).single()
        assertEquals("Updated", updated.name)
        assertEquals(date, updated.records.first { it.label("key") == record.label("key") }.releaseDate())
    }

    @Test fun brokenCacheFallsBackToBundledCatalogue() {
        copy.writeText("[{}]")
        tag.writeText("stale")
        val bands = Catalogue.initial(context)
        assertTrue(bands.any { it.playable.isNotEmpty() })
        assertFalse(copy.exists())
        assertFalse(tag.exists())
    }

    @Test fun refreshedReleaseDatesDriveNewReleasesAfterRestart() {
        MockWebServer().use { server ->
            val feed = """[{"name":"One","slug":"one","releases":[
                {"title":"First","year":2001,"release_date":"2001-02-01","listen":{"url":"a","embed":{}}},
                {"title":"Second","year":2001,"release_date":"2001-07-12","listen":{"url":"b","embed":{}}}
            ]}]"""
            server.enqueue(MockResponse().setBody(feed))
            val fresh = Catalogue.refresh(context, server.url("/app.json").toString())!!
            for (bands in listOf(fresh, Catalogue.initial(context))) {
                val band = bands.single()
                val shelf = recordShelves(band.playable.map { band to it }).first { it.title == "new releases" }
                assertEquals(listOf("Second", "First"), shelf.records.map { it.second.label("title") })
            }
        }
    }

    @Test fun showsUseCachedJsonWhenUnchangedOfflineOrInvalid() {
        val dir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "shows").toFile()
        try {
            val feed = JsonFeed(dir, "gig.json", ::parseShows)
            assertNull(feed.cached())
            val url = MockWebServer().use { server ->
                val url = server.url("/gig.json").toString()
                val json = """[{"date":"2027-01-23","city":"London","country":"UK","lat":51.5,"lon":-0.1,
                    "venue":"Hall","bands":["one"]}]"""
                server.enqueue(MockResponse().setBody(json).setHeader("ETag", "v1"))
                assertEquals("Hall", feed.refresh(url)!!.single().venue)
                assertNull(server.takeRequest().getHeader("If-None-Match"))
                server.enqueue(MockResponse().setResponseCode(304))
                assertNull(feed.refresh(url))
                assertEquals("v1", server.takeRequest().getHeader("If-None-Match"))
                server.enqueue(MockResponse().setBody("[{}]").setHeader("ETag", "bad"))
                assertTrue(runCatching { feed.refresh(url) }.isFailure)
                assertEquals("Hall", feed.cached()!!.single().venue)
                server.takeRequest()
                server.enqueue(MockResponse().setBody(json.replace("Hall", "Club")).setHeader("ETag", "v2"))
                assertEquals("Club", feed.refresh(url)!!.single().venue)
                assertEquals("v1", server.takeRequest().getHeader("If-None-Match"))
                url
            }
            assertTrue(runCatching { feed.refresh(url) }.isFailure)
            assertEquals("Club", JsonFeed(dir, "gig.json", ::parseShows).cached()!!.single().venue)
        } finally {
            dir.deleteRecursively()
        }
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
            val progress = mutableListOf<DownloadProgress>()
            Library.download(context, record, progress = { progress.add(it) }) { false }
            assertEquals(listOf(1, 2), progress.filter { it.percent == 100 }.map { it.track })
            assertTrue(progress.any { it.percent != null && it.percent in 1..99 })
            assertEquals(1f, progress.last().albumFraction)
            Library.release(context, record.key)
            assertTrue(Library.isCached(context, record.key))
            assertTrue(Library.keep(context, record.key))
            assertFalse(Library.isCached(context, record.key))
            assertEquals(listOf("Multi", "Last"), Library.local(context, record).map { it.title })
        }
    }
}
