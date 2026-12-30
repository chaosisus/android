package us.chaosis.music

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

class Filters {
    var query by mutableStateOf("")
    var country by mutableStateOf("")
    var decade by mutableStateOf("")
    var status by mutableStateOf("")
    var sort by mutableStateOf("")
    var reversed by mutableStateOf(false)
    var grid by mutableStateOf(true)
    val active get() = country.isNotEmpty() || decade.isNotEmpty() || status.isNotEmpty() || sort.isNotEmpty() || reversed
    fun clear() { country = ""; decade = ""; status = ""; sort = ""; reversed = false }
    fun apply(bands: List<Band>): List<Band> {
        val q = query.trim().lowercase()
        val subset = bands.filter { (q.isEmpty() || it.searchable.contains(q)) && (country.isEmpty() || it.country == country) &&
            (status.isEmpty() || it.status == status) && (decade.isEmpty() || it.formed.take(3) + "0s" == decade) }
        return when (sort) {
            "a-z" -> subset.sortedBy { it.name.lowercase() }
            "formed" -> subset.sortedBy { it.formed.ifEmpty { "9999" } }
            "added" -> subset.sortedByDescending { it.data.label("added") }
            else -> subset
        }.let { if (reversed) it.reversed() else it }
    }
}

@Composable fun ChaosUi(app: CatalogueActivity) = ChaosTheme {
    var tab by rememberSaveable { mutableStateOf("discover") }
    val stack = rememberSaveable(saver = listSaver<SnapshotStateList<String>, String>(save = { it.toList() }, restore = { it.toMutableStateList() })) { mutableStateListOf<String>() }
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var discoveryRecords by rememberSaveable { mutableStateOf(false) }
    var discoveryCategory by rememberSaveable { mutableStateOf("") }
    val discoveryGrid = rememberLazyGridState()
    val screenState = rememberSaveableStateHolder()
    var bandOrder by remember { mutableStateOf<List<Band>?>(null) }
    val filters = remember { Filters() }
    val listings = rememberShowListings(app, tab == "shows")
    val bands = app.bands
    val matches by produceState(bands, bands, filters.query, filters.country, filters.status, filters.decade, filters.sort, filters.reversed) {
        kotlinx.coroutines.delay(if (filters.query.isEmpty()) 0 else 120)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { filters.apply(bands) }
    }
    val state = rememberLazyGridState()
    LaunchedEffect(filters.query, filters.country, filters.status, filters.decade, filters.sort, filters.reversed) { state.scrollToItem(0) }
    val open: (String) -> Unit = { slug -> if (stack.lastOrNull() != slug) stack.add(slug); app.preview = null; playerOpen = false }
    BackHandler(playerOpen || stack.isNotEmpty() || tab != "discover") {
        when { playerOpen -> playerOpen = false; stack.isNotEmpty() -> stack.removeAt(stack.lastIndex); else -> tab = "discover" }
    }
    Box(Modifier.fillMaxSize().background(Ink.bg)) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                val band = stack.lastOrNull()?.let { app.lookup[it] }
                AnimatedContent(band?.slug ?: "tab:$tab",
                    modifier = if (app.preview == null) Modifier else Modifier.clearAndSetSemantics {},
                    transitionSpec = {
                    (fadeIn() + slideInHorizontally { it / 6 }) togetherWith fadeOut()
                }, label = "screen") { key ->
                    val b = if (key.startsWith("tab:")) null else app.lookup[key]
                    when {
                        b != null -> BandPage(app, b, if (stack.size == 1) bandOrder else null, back = { stack.removeAt(stack.lastIndex) }, open = open)
                        key == "tab:search" -> Search(app, filters, state, matches, open)
                        key == "tab:shows" -> screenState.SaveableStateProvider("shows") { Shows(app, listings, open) }
                        key == "tab:saved" -> screenState.SaveableStateProvider("saved") { Saved(app, open) }
                        key == "tab:discover" -> screenState.SaveableStateProvider("discover") {
                            Discover(app, discoveryRecords, discoveryCategory, discoveryGrid, { discoveryCategory = it; discoveryGrid.requestScrollToItem(0) },
                                active = !playerOpen && app.preview == null && stack.isEmpty(), showPlayer = { playerOpen = true }) { slug, order ->
                                bandOrder = order
                                open(slug)
                            }
                        }
                    }
                }
                app.preview?.let { album ->
                    BackHandler(!playerOpen) { app.preview = null }
                    AlbumScreen(app, album, open)
                }
            }
            MiniPlayer(app) { playerOpen = true }
            if (tab == "discover") DiscoveryTabs(discoveryRecords) { records ->
                if (records != discoveryRecords) {
                    discoveryRecords = records
                    discoveryCategory = ""
                    app.preview = null
                    bandOrder = null
                    stack.clear()
                }
            }
            NavBar(tab, app.stars.size) { selected ->
                app.preview = null
                bandOrder = null
                stack.clear()
                if (selected == tab && selected == "search") filters.query = ""
                tab = selected
            }
        }
        AnimatedVisibility(playerOpen && app.release != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            FullPlayer(app, close = { playerOpen = false }, open = { slug -> open(slug) })
        }
    }
}

@Composable private fun NavBar(tab: String, saved: Int, select: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Ink.soot)) {
        HorizontalDivider(color = Ink.line)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(58.dp)) {
            listOf(Triple("discover", Icons.Outlined.Explore, Icons.Filled.Explore), Triple("search", Icons.Outlined.Search, Icons.Filled.Search),
                Triple("shows", Icons.Outlined.Event, Icons.Filled.Event),
                Triple("saved", Icons.Outlined.BookmarkBorder, Icons.Filled.Bookmark)).forEach { (name, off, on) ->
                val selected = tab == name
                Column(Modifier.weight(1f).fillMaxHeight().clickable { select(name) }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(if (selected) on else off, name, tint = if (selected) Ink.ink else Ink.muted)
                    T(if (name == "saved" && saved > 0) "saved $saved" else name, 11.sp, if (selected) Ink.ink else Ink.muted, bold = selected)
                }
            }
        }
    }
}

@Composable private fun Header(title: String, subtitle: String = "", wordmark: Boolean = false, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp).padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            T(title, if (wordmark) 38.sp else 22.sp, Color.White, bold = !wordmark, display = wordmark, modifier = Modifier.weight(1f)); action?.invoke()
        }
        if (subtitle.isNotEmpty()) T(subtitle, 12.sp, Ink.muted, modifier = Modifier.padding(top = 2.dp))
        Spacer(Modifier.height(8.dp)); HorizontalDivider(color = Ink.line)
    }
}

// ---------- discover ----------

internal fun discoveryCardWidth(width: androidx.compose.ui.unit.Dp) = (width - 28.dp) / 2.5f

internal class Shelf(val title: String, val bands: List<Band> = emptyList(), val records: List<Pair<Band, JSONObject>> = emptyList()) {
    val size get() = bands.size + records.size
}

internal fun JSONObject.releaseDate(): java.time.LocalDate? {
    val value = label("release_date")
    if (value.isBlank()) return null
    val date = runCatching { java.time.LocalDate.parse(value) }.getOrNull() ?: return null
    return date.takeIf { isNull("year") || it.year == optInt("year") }
}

internal fun recordShelves(records: List<Pair<Band, JSONObject>>): List<Shelf> {
    val today = java.time.LocalDate.now()
    val latest = records.mapNotNull { entry ->
        val record = entry.second
        val date = record.releaseDate()
        val year = date?.year ?: record.optInt("year")
        if (year !in 1000..today.year || (date != null && date > today)) return@mapNotNull null
        // ISO dates sort after a bare year, keeping undated records last within their year.
        entry to (date?.toString() ?: year.toString())
    }.sortedByDescending { it.second }.map { it.first }
        .distinctBy { it.second.optJSONObject("listen")?.label("url")?.ifBlank { null } ?: it.second }
    val demo = Regex("""\bdemo\b""", RegexOption.IGNORE_CASE)
    val albums = records.filter { it.second.label("type") == "lp" && (it.second.releaseDate()?.isAfter(today) != true) &&
        it.second.optInt("year") <= today.year }.groupBy { it.first }
    // The catalogue ranks bands. Use each band's earliest playable LP as its entry point.
    val debut = compareBy<Pair<Band, JSONObject>> { it.second.optInt("year", Int.MAX_VALUE) }
        .thenBy { it.second.releaseDate() ?: java.time.LocalDate.MAX }
    val essentials = albums.keys.sortedBy { it.rank }.take(100).map { albums.getValue(it).minWith(debut) }
    val gems = albums.keys.filter { it.rank > 350 }.sortedBy { it.rank }.map { albums.getValue(it).first() }
    return listOf(
        Shelf("new releases", records = latest),
        Shelf("essentials", records = essentials),
        Shelf("hidden gems", records = gems),
        Shelf("splits", records = records.filter { it.second.label("type") == "split" }),
        Shelf("demos", records = records.filter { it.second.label("type") == "demo" || demo.containsMatchIn(it.second.label("title")) })
    )
}

@Composable private fun Discover(
    app: CatalogueActivity, records: Boolean, category: String, grid: LazyGridState, selectCategory: (String) -> Unit,
    active: Boolean, showPlayer: () -> Unit, open: (String, List<Band>?) -> Unit
) {
    // Keep the original recommendation when starting a record updates listening history.
    var seed by rememberSaveable { mutableStateOf("") }
    val bands = app.bands
    val recent = app.history.mapNotNull { app.lookup[it] }
    val source = if (category.isEmpty() || seed.isEmpty()) recent.firstOrNull() else app.lookup[seed]
    val bandRows = remember(bands) {
        val popular = bands.sortedBy { it.rank }
        val continents = JSONObject(app.assets.open("continents.json").bufferedReader().use { it.readText() })
        val decade = java.time.Year.now().value / 10 * 10
        popular.groupBy { continents.label(it.country) }.filterKeys(String::isNotBlank).map { (name, members) ->
            Shelf(if (name == "americas") "best of the americas" else "best of $name", members)
        } + listOf(
            Shelf("new wave", bands.filter { (it.formed.toIntOrNull() ?: 0) >= decade }),
            Shelf("pioneers", bands.filter { (it.formed.toIntOrNull() ?: Int.MAX_VALUE) <= 1995 })
        )
    }
    val added = remember(bands) { Shelf("recently added", bands.sortedByDescending { it.data.label("added") }) }
    val releases = remember(bands) { bands.flatMap { b -> b.playable.map { b to it } } }
    val recordRows by produceState(emptyList<Shelf>(), releases) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { recordShelves(releases) }
    }
    val rows = if (records) recordRows else buildList {
        add(Shelf("jump back in", recent))
        add(added)
        if (source != null) add(Shelf("because you played " + source.name, app.related(source)))
        addAll(bandRows)
    }
    val selected = rows.firstOrNull { it.title == category && it.size > 0 }
    fun close() { selectCategory(""); seed = "" }
    BackHandler(active && selected != null) { close() }
    val bandScroll = rememberLazyListState()
    val recordScroll = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        Header("chaos is...us", wordmark = true, subtitle = if (bands.isEmpty()) "loading catalogue…" else "${bands.size} bands · ${bands.sumOf { it.records.size }} records") {
            Row(Modifier.border(1.dp, Ink.strong).clickable(enabled = bands.isNotEmpty()) {
                if (records) {
                    val list = selected?.records ?: releases
                    list.indices.randomOrNull()?.let { i ->
                        app.playRecord(list, i)
                        showPlayer()
                    }
                } else {
                    val order = selected?.bands ?: bands
                    app.discover(order, followRow = true)?.let { open(it.slug, order) }
                }
            }.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Shuffle, null, Modifier.size(16.dp), tint = Ink.ink)
                Spacer(Modifier.width(6.dp)); T("discover", 12.sp)
            }
        }
        if (selected != null) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ close() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "back", tint = Ink.ink) }
                T(selected.title, 17.sp, bold = true, lines = 2, modifier = Modifier.weight(1f))
            }
            LazyVerticalGrid(GridCells.Fixed(3), state = grid, contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(selected.size) { i -> DiscoveryCard(app, selected, i, Modifier.fillMaxWidth(), open) }
            }
        } else BoxWithConstraints(Modifier.fillMaxSize()) {
            val width = discoveryCardWidth(maxWidth)
            LazyColumn(state = if (records) recordScroll else bandScroll, contentPadding = PaddingValues(bottom = 24.dp)) {
                if (bands.isEmpty()) items(3) { SkeletonRail() }
                items(rows.filter { it.size > 0 }, key = { it.title }) { row ->
                    SectionTitle(row.title, Modifier.padding(horizontal = 16.dp)) {
                        T("see all", 13.sp, Ink.muted, modifier = Modifier.clickable {
                            seed = source?.slug.orEmpty()
                            selectCategory(row.title)
                        }.padding(8.dp))
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(row.size) { i -> DiscoveryCard(app, row, i, Modifier.width(width), open) }
                    }
                }
            }
        }
    }
}

@Composable private fun DiscoveryCard(app: CatalogueActivity, shelf: Shelf, i: Int, modifier: Modifier, open: (String, List<Band>?) -> Unit) {
    if (shelf.records.isEmpty()) {
        val b = shelf.bands[i]
        BandCard(b, modifier) { open(b.slug, shelf.bands) }
    } else {
        val (b, r) = shelf.records[i]
        AlbumCard(app, b, r, modifier, { app.preview = Preview(b, r) { app.play(b, r, false, it, remaining = shelf.records.drop(i + 1)) } }) { open(b.slug, null) }
    }
}

@Composable private fun SkeletonRail() {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Box(Modifier.padding(top = 22.dp, bottom = 10.dp).size(140.dp, 22.dp).shimmer())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { repeat(3) { Box(Modifier.size(150.dp, 180.dp).shimmer()) } }
    }
}

// ---------- search ----------

@Composable private fun Search(app: CatalogueActivity, f: Filters, state: LazyGridState, matches: List<Band>, open: (String) -> Unit) {
    val bands = app.bands
    val decades = remember(bands) { bands.mapNotNull { it.formed.toIntOrNull() }.map { it / 10 * 10 }.distinct().sorted() }
    val statuses = remember(bands) { bands.map { it.status }.filter(String::isNotBlank).distinct().sorted() }
    val countries = remember(bands) { bands.groupingBy { it.country }.eachCount().filterKeys(String::isNotBlank).entries.sortedByDescending { it.value } }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize()) {
        Header("search")
        SearchField(f.query, "bands, places, records", Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp), focus) { f.query = it }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Choice("country", f.country, countries.map { it.key to it.value }) { f.country = it }
            Choice("decade", f.decade, decades.map { "${it}s" to null }) { f.decade = it }
            Choice("status", f.status, statuses.map { it to null }) { f.status = it }
            Choice("sort", f.sort, listOf("a-z" to null, "formed" to null, "added" to null), empty = "popular") { f.reversed = f.sort == it && !f.reversed; f.sort = it }
            if (f.active) Pill("clear", dashed = true) { f.clear() }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            T(if (bands.isEmpty()) "loading…" else if (matches.size == 1) "1 band" else "${matches.size} bands", 12.sp, Ink.muted, modifier = Modifier.weight(1f))
            IconButton({ app.discover(matches)?.let { open(it.slug) } }, enabled = matches.isNotEmpty()) { Icon(Icons.Filled.Shuffle, "discover from results", tint = Ink.ink) }
            IconButton({ f.grid = !f.grid }) { Icon(if (f.grid) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, "toggle layout", tint = Ink.ink) }
        }
        when {
            bands.isEmpty() -> LazyVerticalGrid(GridCells.Fixed(2), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(6) { Box(Modifier.aspectRatio(.85f).shimmer()) }
            }
            matches.isEmpty() -> Empty("no bands found", if (f.active) "try removing a filter" else "try another name or place")
            else -> LazyVerticalGrid(GridCells.Fixed(if (f.grid) 2 else 1), state = state, contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(if (f.grid) 8.dp else 0.dp)) {
                items(matches, key = { it.slug }, contentType = { "band" }) { b -> if (f.grid) BandCard(b) { focus.clearFocus(); open(b.slug) } else BandRow(b) { focus.clearFocus(); open(b.slug) } }
            }
        }
    }
}

@Composable private fun Choice(title: String, value: String, options: List<Pair<String, Int?>>, empty: String = "all", update: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Pill(if (value.isEmpty()) "$title ▾" else "$value ▾", value.isNotEmpty()) { expanded = true }
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 380.dp).background(Ink.field)) {
            (listOf("" to null) + options).forEach { (option, n) ->
                DropdownMenuItem({ Row { T(option.ifEmpty { empty }, 14.sp, bold = option == value, modifier = Modifier.weight(1f, false)); n?.let { T("  $it", 11.sp, Ink.muted) } } },
                    { update(option); expanded = false })
            }
        }
    }
}

@Composable private fun Empty(title: String, hint: String, icon: ImageVector = Icons.Outlined.SearchOff, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(44.dp), tint = Ink.dim); Spacer(Modifier.height(12.dp))
        T(title, 16.sp, bold = true); T(hint, 12.sp, Ink.muted, lines = 3); action?.let { Spacer(Modifier.height(16.dp)); it() }
    }
}

// ---------- saved ----------


@Composable private fun Saved(app: CatalogueActivity, open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf("a-z") }
    var shelves by rememberSaveable { mutableStateOf(false) }
    // One position per order, so a new order starts at the top instead of following the band that was there.
    val scroll = key(order) { rememberLazyListState() }
    val focus = LocalFocusManager.current
    val q = query.trim().lowercase()
    // The last-added sort uses each band's latest bookmark timestamp.
    val sections = app.stars.values.mapNotNull { s -> app.lookup[s.label("slug")]?.let { b -> b.records.firstOrNull { it.label("key") == s.label("key") }?.let { Triple(b, it, s.optLong("at")) } } }
        .filter { (b, r, _) -> q.isEmpty() || b.name.lowercase().contains(q) || r.label("title").lowercase().contains(q) || r.words("with").lowercase().contains(q) || r.label("year").startsWith(q) || r.label("type").lowercase() == q }
        .groupBy { it.first.slug }.values
        .let { groups -> when (order) {
            "a-z" -> groups.sortedBy { it.first().first.name.lowercase() }
            "popular" -> groups.sortedBy { it.first().first.data.optInt("rank", Int.MAX_VALUE) }
            else -> groups.sortedByDescending { rows -> rows.maxOf { it.third } }
        } }
        .map { rows -> rows.first().first to rows.map { it.second }.sortedBy { it.label("year") } }
    Column(Modifier.fillMaxSize()) {
        Header("saved", if (app.stars.isEmpty()) "" else if (app.stars.size == 1) "1 record" else "${app.stars.size} records") {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "backup saved records", tint = Ink.ink) }
                DropdownMenu(menu, { menu = false }, Modifier.background(Ink.field)) {
                    DropdownMenuItem({ T("import bookmarks", 14.sp) }, { menu = false; app.importFile.launch(arrayOf("application/json", "text/plain")) })
                    DropdownMenuItem({ T("export bookmarks", 14.sp) }, { menu = false; app.exportFile.launch("chaos-is-us-saved.json") }, enabled = app.stars.isNotEmpty())
                }
            }
        }
        if (app.stars.isNotEmpty()) {
            SearchField(query, "search saved", Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp), focus) { query = it }
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("a-z", "last added", "popular").forEach { o -> Pill(o, order == o) { order = o } }
                Spacer(Modifier.weight(1f))
                IconButton({ shelves = !shelves }, Modifier.size(36.dp)) {
                    Icon(if (shelves) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.ViewModule, if (shelves) "show as list" else "show as shelves", tint = Ink.ink)
                }
            }
        }
        when {
            app.stars.isEmpty() -> Empty("no saved records", "tap the bookmark to save a record offline", Icons.Outlined.BookmarkBorder)
            sections.isEmpty() -> Empty("no saved records found", "try another band or title")
            else -> LazyColumn(state = scroll, contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)) {
                sections.forEach { (b, records) ->
                    if (shelves) {
                        item(key = "band:" + b.slug) {
                            T(b.name, 18.sp, bold = true, modifier = Modifier.fillMaxWidth().clickable { focus.clearFocus(); open(b.slug) }.padding(16.dp, 18.dp, 16.dp, 10.dp))
                        }
                        item(key = "shelf:" + b.slug) {
                            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(records, key = { it.label("key") }) { r -> ShelfCover(app, b, r) }
                            }
                        }
                    } else {
                        item(key = "band:" + b.slug) {
                            Column {
                                HorizontalDivider(color = Ink.line)
                                Row(Modifier.fillMaxWidth().clickable { focus.clearFocus(); open(b.slug) }.padding(16.dp, 14.dp, 16.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    BandPhoto(b, Modifier.size(28.dp).clip(androidx.compose.foundation.shape.CircleShape))
                                    Spacer(Modifier.width(10.dp))
                                    T(b.name, 18.sp, bold = true)
                                }
                            }
                        }
                        items(records, key = { it.label("key") }) { r -> Box(Modifier.padding(horizontal = 16.dp)) { RecordRow(app, b, r, showType = false, compact = true) } }
                    }
                }
            }
        }
    }
}

@Composable private fun ShelfCover(app: CatalogueActivity, b: Band, r: JSONObject) {
    val current = app.isCurrent(b, r)
    Column(Modifier.width(128.dp).clickable { app.preview = Preview(b, r) { app.play(b, r, false, it) } }) {
        Box(Modifier.size(128.dp)) {
            Cover(r.optJSONObject("cover")?.label("url"), Modifier.fillMaxSize().border(1.dp, Ink.line), label = r.label("title"))
            if (current && (app.resolving || app.playback.playing)) Box(Modifier.matchParentSize().background(Color.Black.copy(.5f)), contentAlignment = Alignment.Center) {
                if (app.resolving) CircularProgressIndicator(Modifier.size(24.dp), Ink.ink, strokeWidth = 2.dp) else Icon(Icons.Filled.GraphicEq, "playing", tint = Ink.green)
            }
            IconButton({ app.star(b, r) }, Modifier.align(Alignment.TopEnd).size(36.dp)) {
                Icon(Icons.Filled.Bookmark, "unsave", Modifier.background(Color.Black.copy(.55f), androidx.compose.foundation.shape.CircleShape).padding(5.dp).size(16.dp), tint = Ink.ink)
            }
        }
        Spacer(Modifier.height(6.dp))
        T(r.label("title"), 13.sp, if (current) Ink.green else Ink.ink, bold = true)
        T(r.label("year"), 12.sp, Ink.muted)
        DownloadCaption(app, r)
    }
}

@Composable private fun SearchField(value: String, hint: String, modifier: Modifier, focus: androidx.compose.ui.focus.FocusManager, update: (String) -> Unit) {
    Row(modifier.fillMaxWidth().background(Ink.field).border(1.dp, Ink.line).padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = Ink.muted); Spacer(Modifier.width(10.dp))
        BasicTextField(value, update, Modifier.weight(1f), singleLine = true,
            textStyle = TextStyle(color = Ink.ink, fontFamily = Mono, fontSize = 15.sp), cursorBrush = SolidColor(Ink.ink),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focus.clearFocus() }),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            decorationBox = { field -> Box { if (value.isEmpty()) T(hint, 15.sp, Ink.muted); field() } })
        if (value.isNotEmpty()) Icon(Icons.Filled.Close, "clear", Modifier.size(20.dp).clickable { update("") }, tint = Ink.muted)
    }
}

// ---------- band ----------

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable private fun BandPage(app: CatalogueActivity, b: Band, bandOrder: List<Band>?, back: () -> Unit, open: (String) -> Unit) {
    var tab by rememberSaveable(b.slug) { mutableStateOf("records") }
    var more by rememberSaveable(b.slug) { mutableStateOf(false) }
    val list = rememberLazyListState()
    val current = app.release?.slug == b.slug
    val members = b.data.rows("memberDetails")
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Box(Modifier.fillMaxWidth().height(330.dp)) {
                    BandPhoto(b, Modifier.fillMaxSize(), px = 800, gray = false)
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.35f), .35f to Color.Transparent, 1f to Ink.bg)))
                    Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp)) {
                        Box(Modifier.background(Color.Black).padding(horizontal = 8.dp, vertical = 4.dp)) { T(b.name, 26.sp, Color.White, bold = true, lines = 3) }
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T(listOf(b.place, b.formed.takeIf { it.isNotEmpty() }?.let { "formed $it" }.orEmpty()).filter(String::isNotBlank).joinToString(" · "), 13.sp, Ink.muted, lines = 2)
                            Spacer(Modifier.height(4.dp)); StatusDot(b.status)
                        }
                        if (b.playable.isNotEmpty()) RoundPlay(current && app.playback.playing, current && (app.resolving || app.playback.buffering)) {
                            if (current) app.togglePlayback() else app.play(b, b.playable.first(), false, bandOrder = bandOrder)
                        }
                    }
                    val description = b.data.label("description")
                    if (description.isNotEmpty()) T(description, 13.sp, lines = if (more) 40 else 4, modifier = Modifier.clickable { more = !more }.animateContentSize())
                }
            }
            if (members.isNotEmpty()) item {
                val tabs = listOf("records" to b.records.size, "members" to members.size)
                val selected = tabs.indexOfFirst { it.first == tab }.coerceAtLeast(0)
                TabRow(selected, Modifier.padding(top = 12.dp), containerColor = Ink.bg, contentColor = Ink.ink, divider = { HorizontalDivider(color = Ink.line) },
                    indicator = { pos -> TabRowDefaults.SecondaryIndicator(with(TabRowDefaults) { Modifier.tabIndicatorOffset(pos[selected]) }, color = Ink.ink) }) {
                    tabs.forEachIndexed { i, (name, n) ->
                        Tab(i == selected, { tab = name }, text = { T("$name  $n", 13.sp, if (i == selected) Ink.ink else Ink.muted, bold = i == selected) })
                    }
                }
            } else item { SectionTitle("records", Modifier.padding(horizontal = 16.dp)) }
            when (tab) {
                "members" -> items(members) { m ->
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        T(m.label("name"), 15.sp, bold = true)
                        T(listOf(m.words("roles"), m.label("years"), m.label("status").takeIf { it == "former" }.orEmpty()).filter(String::isNotBlank).joinToString(" · "), 12.sp, Ink.muted, lines = 2)
                        m.optJSONArray("also")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { app.lookup.containsKey(it.label("slug")) } }
                            ?.takeIf { it.isNotEmpty() }?.let { also ->
                                FlowRow(Modifier.padding(top = 3.dp), verticalArrangement = Arrangement.Center) {
                                    T("also in ", 12.sp, Ink.dim)
                                    also.forEachIndexed { i, o ->
                                        Text(o.label("name"), Modifier.clickable { open(o.label("slug")) }.padding(vertical = 4.dp), color = Ink.ink, fontSize = 12.sp, fontFamily = Mono,
                                            textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)
                                        if (i < also.lastIndex) T(", ", 12.sp, Ink.dim)
                                    }
                                }
                            }
                    }
                }
                else -> if (b.records.isEmpty()) item { T("no records listed", 13.sp, Ink.muted, modifier = Modifier.padding(16.dp)) }
                    else items(b.records, key = { it.label("key").ifEmpty { it.label("title") } }) { r -> Box(Modifier.padding(horizontal = 16.dp)) { RecordRow(app, b, r, bandOrder = bandOrder) } }
            }
            val related = listOf("shares members" to b.shared, "split with" to b.splits.filter { it !in b.shared },
                "same scene" to b.neighbours)
            related.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.forEach { (title, list) ->
                item(key = "related:$title") {
                    Column {
                        SectionTitle(title, Modifier.padding(horizontal = 16.dp))
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(list, key = { it.slug }) { c -> BandCard(c, Modifier.width(140.dp)) { open(c.slug) } }
                        }
                    }
                }
            }
        }
        val solid by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 600 } }
        Row(Modifier.fillMaxWidth().background(if (solid) Ink.bg else Color.Transparent).statusBarsPadding().height(52.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            IconButton(back, Modifier.padding(4.dp).background(Color.Black.copy(.55f), androidx.compose.foundation.shape.CircleShape)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "back", tint = Color.White)
            }
            Box(Modifier.weight(1f)) { androidx.compose.animation.AnimatedVisibility(solid) { T(b.name, 16.sp, bold = true, modifier = Modifier.padding(start = 8.dp)) } }
            IconButton({ app.share(b) }, Modifier.padding(4.dp).background(Color.Black.copy(.55f), androidx.compose.foundation.shape.CircleShape)) {
                Icon(Icons.Filled.Share, "share band", tint = Color.White)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun RecordRow(app: CatalogueActivity, b: Band, r: JSONObject, live: Boolean = false, showBand: Boolean = false, showType: Boolean = true, compact: Boolean = false, bandOrder: List<Band>? = null, openBand: (() -> Unit)? = null) {
    val embed = (if (live) r else r.optJSONObject("listen"))?.optJSONObject("embed")
    val url = (if (live) r else r.optJSONObject("listen"))?.label("url").orEmpty()
    val current = app.isCurrent(b, r, live)
    val key = r.label("key")
    val offlineKey = (if (live) r else r.optJSONObject("listen"))?.label("_offline").orEmpty()
    val state = app.downloads[offlineKey]
    val saving = app.stars.containsKey(r.label("key")) && state == "Saving"
    val offline = embed != null && state == "Saved" && app.stars.containsKey(r.label("key"))
    val cover = r.optJSONObject("cover")?.label("url") ?: embed?.label("video")?.takeIf { it.isNotEmpty() }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
    Column {
        Row(Modifier.fillMaxWidth().combinedClickable(enabled = embed != null || url.isNotEmpty(), onLongClick = { if (!live) app.share(b, r) }) { when {
                embed == null -> app.link(url)
                live -> app.play(b, r, true)
                else -> app.preview = Preview(b, r) { app.play(b, r, false, it, bandOrder) }
            } }.padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box {
                Cover(cover, Modifier.size(if (compact) 44.dp else 58.dp).border(1.dp, Ink.line), label = r.label("title"))
                if (current && (app.resolving || app.playback.playing)) Box(Modifier.matchParentSize().background(Color.Black.copy(.55f)), contentAlignment = Alignment.Center) {
                    if (app.resolving) CircularProgressIndicator(Modifier.size(20.dp), Ink.ink, strokeWidth = 2.dp)
                    else Icon(Icons.Filled.GraphicEq, "playing", tint = Ink.green)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                T(r.label("title"), 14.sp, if (current) Ink.green else if (embed == null) Ink.muted else Ink.ink, bold = true, lines = 2)
                val with = r.words("with")
                T(listOfNotNull(b.name.takeIf { showBand }, r.label("type").takeIf { !live && showType }, r.label("year"), with.takeIf { it.isNotEmpty() }?.let { "w/ $it" })
                    .filter(String::isNotBlank).joinToString(" · "), 12.sp, Ink.muted, lines = 2, modifier = if (openBand != null) Modifier.clickable(onClick = openBand) else Modifier)
                if (app.stars.containsKey(key)) DownloadCaption(app, r)
                if (embed == null) T(if (url.isNotEmpty()) "open link ↗" else "no stream available", 11.sp, Ink.dim)
            }
            if (saving) CircularProgressIndicator(Modifier.size(14.dp), Ink.muted, strokeWidth = 1.5.dp)
            else if (offline) Icon(Icons.Filled.DownloadDone, "kept offline", Modifier.size(18.dp), tint = Ink.green)
            if (!live && key.isNotEmpty()) {
                val saved = app.stars.containsKey(key)
                IconButton({ app.star(b, r) }) { Icon(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "unsave" else "save", tint = if (saved) Ink.ink else Ink.muted) }
            }
        }
    }
}

data class Preview(val band: Band, val record: JSONObject, val play: (Int) -> Unit)

@Composable private fun AlbumScreen(app: CatalogueActivity, preview: Preview, open: (String) -> Unit) {
    val release = remember(preview) { app.releaseFor(preview.band, preview.record, false) } ?: return
    val downloaded = app.downloads[release.key] == "Saved"
    val titles by produceState<List<String>?>(null, preview, downloaded) {
        val listed = release.embed.rows("chapters").map { it.label("t") }
        value = when {
            Library.saved(app, release) -> runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Library.local(app, release).map { it.title } }
            }.getOrDefault(listed).let { if (it.size == 1 && listed.size > 1) listed else it }
            release.source == "bandcamp" || release.source == "archive" ->
                runCatching { retryStream { Library.online(app, release).map { it.title } } }.getOrDefault(listed)
            listed.isNotEmpty() -> listed
            else -> runCatching {
                retryStream { Library.youtubeParts(app, release)?.indices?.map { "Track ${it + 1}" } ?: listOf(release.title) }
            }.getOrDefault(emptyList())
        }
    }
    val current = app.isCurrent(preview.band, preview.record)
    val playing = current && app.playback.playing
    val loading = current && (app.resolving || app.playback.buffering)
    val index = if (current && !app.resolving) {
        app.player?.currentMediaItem?.playlistIndex ?: app.trackIndex(position(app))
    } else -1
    val tint = coverTint(release.cover)
    LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tint, .65f to Ink.bg))
        .statusBarsPadding(), contentPadding = PaddingValues(start = 22.dp, end = 22.dp, bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton({ app.preview = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "back to catalogue", tint = Ink.ink) }
                T(release.band, 14.sp, bold = true, modifier = Modifier.weight(1f).clickable { open(release.slug) })
                IconButton({ app.share(preview.band, preview.record) }) { Icon(Icons.Filled.Share, "share record", tint = Ink.ink) }
            }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Cover(release.cover, Modifier.fillMaxWidth(.78f).aspectRatio(1f).border(1.dp, Ink.line), px = 700, label = release.title)
            }
            Row(Modifier.fillMaxWidth().padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T(release.title, 22.sp, Color.White, bold = true, lines = 3)
                    T(listOf(release.band, release.year).filter(String::isNotBlank).joinToString(" · "), 13.sp, Ink.muted, lines = 2,
                        modifier = Modifier.clickable { open(release.slug) })
                }
                val key = preview.record.label("key")
                if (key.isNotEmpty()) {
                    val saved = app.stars.containsKey(key)
                    IconButton({ app.star(preview.band, preview.record) }) {
                        Icon(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "unsave" else "save", tint = Ink.ink)
                    }
                }
                RoundPlay(playing, loading, 70.dp, playLabel = "play album") {
                    if (!loading) {
                        if (current) app.togglePlayback() else preview.play(0)
                    }
                }
            }
            DownloadSummary(app, release, app.stars.containsKey(preview.record.label("key")))
            SectionTitle("tracks")
            if (titles == null) CircularProgressIndicator(Modifier.size(24.dp), color = Ink.ink)
            else if (titles.isNullOrEmpty()) T("Track list unavailable", color = Ink.muted)
        }
        itemsIndexed(titles.orEmpty()) { i, title ->
            TrackRow(i, title, i == index, playing, downloaded, DownloadService.progress[release.key], titles.orEmpty().size) { preview.play(i) }
        }
    }
}
