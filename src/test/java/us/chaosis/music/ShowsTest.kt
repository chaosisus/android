package us.chaosis.music

import org.junit.Assert.assertEquals
import org.junit.Test

class ShowsTest {
    @Test fun badRowsDoNotHideValidShows() {
        val good = """{"date":"2027-01-30","lat":51.5,"lon":-0.1,"country":"UK","city":"London","venue":"Hall","bands":["one"]}"""
        val badDate = good.replace("2027-01-30", "2027-01")
        val missingLat = good.replace("\"lat\":51.5,", "")
        assertEquals("Hall", parseShows("[$badDate,$good,$missingLat,null]").single().venue)
        assertEquals(emptyList<Show>(), parseShows("[]"))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { parseShows("[$badDate]") }
    }

    @Test fun festivalIncludesAllDaysAndLineup() {
        val listings = parseShows("""[{"date":"2027-01-30","end_date":"2027-02-01",
            "lat":51.5,"lon":-0.1,"country":"UK","city":"London","venue":"Hall",
            "festival":"Weekend","bands":["one","two"],"flyer":"poster.jpg",
            "src":[{"label":"Tickets","url":"https://example.org"}]}]""")
        val show = listings.single()
        assertEquals("Weekend · Hall", show.venue)
        assertEquals(listOf("one", "two"), show.bands)
        val (start, end) = show.calendarRange()
        assertEquals(java.time.Instant.parse("2027-01-30T00:00:00Z").toEpochMilli(), start)
        assertEquals(java.time.Instant.parse("2027-02-02T00:00:00Z").toEpochMilli(), end)
        assertEquals(start + 86_400_000L, show.copy(end = show.date).calendarRange().second)
    }
}
