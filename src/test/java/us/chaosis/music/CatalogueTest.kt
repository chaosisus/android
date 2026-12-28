package us.chaosis.music

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogueTest {
    private fun band(name: String, rank: Int, vararg titles: String): Band {
        val records = titles.map { title ->
            JSONObject().put("title", title).put("type", "lp").put("year", 2000)
                .put("listen", JSONObject().put("embed", JSONObject()).put("url", "https://example.test/$rank/$title"))
        }
        return Band(JSONObject().put("name", name).put("slug", name.lowercase()).put("rank", rank)
            .put("releases", JSONArray(records)).put("country", if (rank == 1) "Japan" else "Italy")
            .put("city", "Tokyo").put("status", "active").put("formed", 1999 + rank)
            .put("added", "2025-01-0$rank").put("aka", JSONArray(listOf("alias-$rank")))
            .put("members", JSONArray(listOf("member-$rank"))))
    }

    private val first = band("Zulu", 1, "Winter")
    private val second = band("Alpha", 2, "Summer")
    private val bands = listOf(first, second)
    private fun shelves(input: List<Band>) = recordShelves(input.flatMap { b -> b.playable.map { b to it } })
        .associate { it.title to it.records }

    @Test fun searchIncludesAliasesMembersAndTitles() {
        for (term in listOf("  ZULU ", "alias-1", "Member-1", "winter", "japan")) {
            assertEquals(term, listOf(first), Filters().apply { query = term }.apply(bands))
        }
    }

    @Test fun filtersIntersectAndClearPreservesText() {
        val filters = Filters().apply { query = "Tokyo"; country = "Japan"; decade = "2000s"; status = "active" }
        assertEquals(listOf(first), filters.apply(bands))
        filters.status = "inactive"
        assertTrue(filters.apply(bands).isEmpty())
        filters.clear()
        assertFalse(filters.active)
        assertEquals("Tokyo", filters.query)
        assertEquals(bands, filters.apply(bands))
    }

    @Test fun sortAndReverseRespectCurrentFilters() {
        val filters = Filters()
        for (sort in listOf("", "a-z", "formed", "added")) {
            filters.sort = sort
            filters.reversed = false
            val expected = if (sort == "" || sort == "formed") bands else bands.reversed()
            assertEquals(expected, filters.apply(bands))
            filters.reversed = true
            assertEquals(expected.reversed(), filters.apply(bands))
        }
    }

    @Test fun essentialsAreRankedAndUniqueWithOnePlayableLpPerBand() {
        val all = (120 downTo 1).map { band("Band$it", it, "First", "Second") }
        val picks = shelves(all).getValue("essentials")
        assertEquals((1..100).toList(), picks.map { it.first.rank })
        assertTrue(picks.all { it.second.getString("title") == "First" })
    }

    @Test fun essentialsChooseEarliestPlayableLpAndHiddenGemsUseRank() {
        val popular = band("Popular", 1, "Later", "Debut", "Undated", "Earlier EP")
        popular.records[1].put("year", 1999)
        popular.records[2].remove("year")
        popular.records[3].put("year", 1998).put("type", "ep")
        val rows = shelves(listOf(popular, band("Boundary", 350, "Border"), band("Rare", 351, "First", "Second")))
        assertEquals("Debut", rows.getValue("essentials").first().second.getString("title"))
        assertEquals(listOf("Rare"), rows.getValue("hidden gems").map { it.first.name })
    }

    @Test fun catalogueDateMustBeValidAndMatchYear() {
        val record = JSONObject().put("year", 2000)
        assertNull(record.releaseDate())
        assertNull(record.put("release_date", "2000-02-30").releaseDate())
        assertNull(record.put("release_date", "2026-04-04").releaseDate())
        assertEquals("2000-02-29", record.put("release_date", "2000-02-29").releaseDate().toString())
    }

    @Test fun newestRecordsUseFullDatesAndExcludeFutureAndDuplicateStreams() {
        val b = band("Example", 1, "Early", "Late", "Unknown", "Future", "Late")
        b.records[0].put("release_date", "2000-01-05")
        b.records[1].put("release_date", "2000-12-05")
        val tomorrow = java.time.LocalDate.now().plusDays(1)
        b.records[3].put("year", tomorrow.year).put("release_date", tomorrow.toString())
        assertEquals(listOf("Late", "Early", "Unknown"),
            shelves(listOf(b)).getValue("new releases").map { it.second.label("title") })
    }

    @Test fun shelvesHandleSplitDemoAndMissingYear() {
        val b = band("Example", 1, "Demo 1999", "Split", "Demolition", "Undated")
        b.records[0].put("year", 1999).put("type", "ep")
        b.records[1].put("type", "split").put("year", 2002)
        b.records[3].remove("year")
        val rows = shelves(listOf(b))
        fun titles(row: String) = rows.getValue(row).map { it.second.getString("title") }
        assertEquals(listOf("Split", "Demolition", "Demo 1999"), titles("new releases"))
        assertEquals(listOf("Split"), titles("splits"))
        assertEquals(listOf("Demo 1999"), titles("demos"))
    }

    @Test fun releaseRoundTripPreservesStreamIdentity() {
        val release = Release("Band", "Split", "2005", "youtube", "https://example.test/1",
            JSONObject().put("video", "clip"), "cover", "band")
        val restored = Release.read(JSONArray(release.json().toString()))
        assertEquals(release.json().toString(), restored.json().toString())
        assertEquals(release.key, restored.key)
        assertNotEquals(release.key, release.copy(url = "https://example.test/2").key)
    }

    @Test fun fileProgressDistinguishesAlbumAndTrackCompletion() {
        val state = DownloadProgress.youtube("offline:/files/music/00002.webm:3: 25.0%", null)!!
        assertEquals("Track 2 of 3 · 25%", state.label)
        assertEquals(1.25f / 3, state.albumFraction)
        assertEquals(0.5f, DownloadProgress.youtube("offline:00001.m4a:NA:50%", 1)!!.albumFraction)
        assertNull(DownloadProgress.youtube("offline:00001.m4a:NA:50%", null)!!.albumFraction)
        assertNull(DownloadProgress.youtube("unrelated log", 1))
    }

    @Test fun artworkUsesHostThumbnailSizes() {
        assertEquals("https://f4.bcbits.com/img/a1_4.jpg", Images.sized("https://f4.bcbits.com/img/a1_2.jpg", 200))
        assertEquals("https://i.ytimg.com/vi/abc/hqdefault.jpg", Images.sized("https://i.ytimg.com/vi/abc/maxresdefault.jpg", 160))
        assertEquals("https://example.test/photo.jpg", Images.sized("https://example.test/photo.jpg", 128))
    }
}
