package us.chaosis.music

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.CalendarContract
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.location.LocationManagerCompat
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.resume

internal data class Show(
    val date: LocalDate, val end: LocalDate, val city: String, val country: String,
    val lat: Double, val lon: Double, val venue: String, val flyer: String,
    val bands: List<String>, val links: List<Pair<String, String>>
) {
    val nation = when (country) { "UK" -> "United Kingdom"; "US" -> "United States"; else -> country }
    val place = "$city, $country"
    fun distance(point: DoubleArray): Float {
        val result = FloatArray(1)
        Location.distanceBetween(point[0], point[1], lat, lon, result)
        return result[0] / 1000
    }
}

internal fun parseShows(text: String): List<Show> {
    val rows = JSONArray(text)
    val shows = (0 until rows.length()).mapNotNull { i ->
        try {
            parseShow(rows.getJSONObject(i))
        } catch (_: org.json.JSONException) {
            null
        } catch (_: java.time.format.DateTimeParseException) {
            null
        }
    }
    // A wholly invalid response must preserve the previous offline copy.
    require(rows.length() == 0 || shows.isNotEmpty())
    return shows
}

private fun parseShow(row: org.json.JSONObject): Show {
    val date = row.getString("date")
    val bands = row.getJSONArray("bands")
    return Show(LocalDate.parse(date), LocalDate.parse(row.label("end_date").ifEmpty { date }),
        row.getString("city"), row.getString("country"), row.getDouble("lat"), row.getDouble("lon"),
        listOf(row.label("festival"), row.label("venue")).distinct().filter { it.isNotBlank() }.joinToString(" · "),
        row.label("flyer"), List(bands.length()) { bands.getString(it) },
        row.rows("src").map { it.label("label").lowercase() to it.getString("url") })
}

private suspend fun locate(app: CatalogueActivity): Location? {
    val manager = app.getSystemService(LocationManager::class.java) ?: return null
    val providers = listOf("fused", "network").filter { manager.isProviderEnabled(it) }
    val provider = providers.firstOrNull() ?: return null
    // Coarse updates can be throttled for several minutes between requests.
    val recent = providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.elapsedRealtimeNanos }
    if (recent != null && android.os.SystemClock.elapsedRealtimeNanos() - recent.elapsedRealtimeNanos < 300_000_000_000L) return recent
    return withTimeoutOrNull(12000) {
        suspendCancellableCoroutine { continuation ->
            val signal = android.os.CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(manager, provider, signal, androidx.core.content.ContextCompat.getMainExecutor(app)) {
                continuation.resume(it)
            }
        }
    }
}

internal class ShowListings {
    var shows by mutableStateOf<List<Show>?>(null)
    var offline by mutableStateOf(false)
    var reload by mutableIntStateOf(0)
}

// Keep the feed alive while a band page or another tab is on screen.
@Composable internal fun rememberShowListings(app: CatalogueActivity, active: Boolean): ShowListings {
    val listings = remember { ShowListings() }
    val requests = remember { kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED) }
    LaunchedEffect(active, listings.reload) {
        if (active) requests.trySend(Unit)
    }
    LaunchedEffect(Unit) {
        val feed = JsonFeed(app.filesDir, "gig.json", ::parseShows)
        listings.shows = withContext(Dispatchers.IO) { feed.cached() }
        for (request in requests) {
            listings.offline = false
            val result = withContext(Dispatchers.IO) {
                runCatching { feed.refresh(app.getString(R.string.shows_url)) }
            }
            result.getOrNull()?.let { listings.shows = it }
            listings.offline = result.isFailure
        }
    }
    return listings
}

@Composable internal fun Shows(app: CatalogueActivity, listings: ShowListings, open: (String) -> Unit) {
    val shows = listings.shows
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(Unit) { while (true) { delay(60000); today = LocalDate.now() } }
    val upcoming = remember(shows, today) { shows.orEmpty().filter { it.end >= today }.sortedBy { it.date } }
    var point by rememberSaveable { mutableStateOf<DoubleArray?>(null) }
    var area by rememberSaveable { mutableStateOf("") }
    var country by rememberSaveable { mutableStateOf("") }
    var radius by rememberSaveable { mutableIntStateOf(10) }
    var query by rememberSaveable { mutableStateOf("") }
    var locating by rememberSaveable { mutableStateOf(true) }
    var notice by rememberSaveable { mutableStateOf("") }
    val permission = Manifest.permission.ACCESS_COARSE_LOCATION
    var granted by remember { mutableStateOf(app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) { locating = false; notice = "Location permission off. Choose a city or country." }
    }
    LaunchedEffect(locating, granted) {
        if (!locating) return@LaunchedEffect
        if (!granted) { request.launch(permission); return@LaunchedEffect }
        val fix = try { locate(app) } catch (_: SecurityException) { granted = false; null }
        if (fix != null) {
            point = doubleArrayOf(fix.latitude, fix.longitude)
            area = "My location"
            country = ""
        } else notice = "Location unavailable. Choose a city or country."
        locating = false
    }
    val focus = LocalFocusManager.current
    fun select(name: String, coordinates: DoubleArray?, code: String = "") {
        locating = false
        notice = ""
        query = ""
        focus.clearFocus()
        area = name
        point = coordinates
        country = code
    }
    val matches = remember(upcoming, query, point, country, radius, app.bands) {
        val terms = query.lowercase().trim().split(" ")
        upcoming.filter { show ->
            if (query.isBlank()) (country.isEmpty() || show.country == country) &&
                (point?.let { show.distance(it) <= radius } ?: true)
            else {
                val text = (show.place + " " + show.nation + " " + show.venue + " " +
                    show.bands.joinToString(" ") { app.lookup[it]?.name ?: it }).lowercase()
                terms.all { it in text }
            }
        }
    }
    val lookup = remember(app.bands) { app.lookup }
    val state = rememberLazyListState()
    var previousFilter by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(query, area, radius) {
        val filter = "$query|$area|$radius"
        if (previousFilter != filter) state.scrollToItem(0)
        previousFilter = filter
    }
    val width = discoveryCardWidth(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp)
    Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp)) {
        Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) {
            T("upcoming shows", 22.sp, bold = true)
        }
        TextField(query, { query = it; locating = false; notice = "" }, singleLine = true,
            modifier = Modifier.fillMaxWidth(), placeholder = { T("city, country, venue or band", color = Ink.muted) },
            colors = TextFieldDefaults.colors(focusedContainerColor = Ink.field, unfocusedContainerColor = Ink.field,
                focusedTextColor = Ink.ink, unfocusedTextColor = Ink.ink, focusedIndicatorColor = Ink.ink),
            trailingIcon = {
                IconButton(onClick = { select("", null); locating = true }) {
                    Icon(Icons.Default.MyLocation, "use my location", tint = Ink.ink)
                }
            })
        if (query.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Pill("cancel") { query = ""; focus.clearFocus() }
                upcoming.distinctBy { it.country }.filter { it.nation.contains(query,true) || it.country.contains(query,true) }.take(4).forEach {
                    Pill(it.nation) { select(it.nation, null, it.country) }
                }
                upcoming.distinctBy { it.place }.filter { it.city.contains(query,true) }.take(8).forEach {
                    Pill(it.place) { select(it.place, doubleArrayOf(it.lat, it.lon)) }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(if (locating) "Finding your location…" else area.ifBlank { "Worldwide" }, 15.sp, bold = true, modifier = Modifier.weight(1f))
                if (area.isNotEmpty() || locating) IconButton(onClick = { select("", null) }) {
                    Icon(Icons.Default.Close, "clear location", tint = Ink.ink)
                } else Spacer(Modifier.height(44.dp))
                if (!locating && shows != null) T(if (matches.size == 1) "1 show" else "${matches.size} shows", color = Ink.muted)
            }
            if (notice.isNotEmpty()) T(notice, lines = 2)
            if (point != null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10,25,50,100,250,500).forEach { km -> Pill("$km km", radius == km) { radius = km } }
            }
        }
        if (listings.offline) TextButton(onClick = { listings.reload++ }) {
            T(if (shows == null) "Couldn’t load shows · tap to retry" else "Saved listings · tap to retry")
        } else if (shows == null && !locating) T("Loading shows…")
        if (shows == null || locating) return@Column
        LazyColumn(state = state, modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(vertical = 12.dp)) {
            if (matches.isEmpty()) item {
                T(when {
                    point != null && query.isBlank() -> "No shows within $radius km. Try a wider radius."
                    else -> "No matching shows."
                }, lines = 2)
            }
            itemsIndexed(matches) { index, show ->
                if (matches.getOrNull(index - 1)?.date?.withDayOfMonth(1) != show.date.withDayOfMonth(1))
                    T(show.date.format(month), 18.sp, bold = true, modifier = Modifier.padding(vertical = 8.dp))
                key(show) { ShowCard(app, lookup, show, if (query.isBlank()) point else null, width, open) }
            }
        }
    }
}

private val month = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)
private val day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

@Composable private fun ShowCard(app: CatalogueActivity, lookup: Map<String, Band>, show: Show, point: DoubleArray?, width: androidx.compose.ui.unit.Dp, open: (String) -> Unit) {
    val date = show.date.format(day) + if (show.end != show.date) " - " + show.end.format(day) else ""
    val place = show.place + (point?.let { " · ~${Math.round(show.distance(it))} km" } ?: "")
    var zoom by remember(show) { mutableStateOf(false) }
    if (zoom) Dialog(onDismissRequest = { zoom = false }) {
        AsyncImage(show.flyer, "close flyer", Modifier.fillMaxSize().clickable { zoom = false })
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).background(Ink.card).padding(12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (show.flyer.isNotBlank()) Picture(listOf(show.flyer), Modifier.size(72.dp, 96.dp).clickable { zoom = true }, fallback = "flyer")
            Column(Modifier.weight(1f)) {
                T(date, color = Ink.green, bold = true, lines = 2)
                T(show.venue, 16.sp, bold = true, lines = 3)
                T(place, color = Ink.muted, lines = 2)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    show.links.forEach { (label, url) ->
                        T("$label ↗", modifier = Modifier.clickable { app.link(url) }.padding(vertical = 10.dp))
                    }
                }
            }
            IconButton(onClick = { addToCalendar(app, show, lookup) }) {
                Icon(Icons.Default.EventAvailable, "add to calendar", tint = Ink.ink)
            }
        }
        LazyRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(show.bands) { slug ->
                val band = lookup[slug]
                if (band == null) {
                    Pill(slug) { app.link("https://chaosis.us/bands/$slug/") }
                } else {
                    BandCard(band, Modifier.width(width)) { open(slug) }
                }
            }
        }
    }
}

// Android calendar editors use UTC midnight and an exclusive end for all-day events.
internal fun Show.calendarRange() = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() to
    end.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun addToCalendar(app: CatalogueActivity, show: Show, lookup: Map<String, Band>) {
    val (start, end) = show.calendarRange()
    val bands = show.bands.joinToString(", ") { lookup[it]?.name ?: it }
    val links = show.links.joinToString("\n") { it.second }
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
        putExtra(CalendarContract.Events.TITLE, "$bands @ ${show.venue}")
        putExtra(CalendarContract.Events.EVENT_LOCATION, "${show.venue}, ${show.place}")
        putExtra(CalendarContract.Events.DESCRIPTION, links)
        putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end)
    }
    try {
        app.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        app.message("No calendar app available")
    }
}
