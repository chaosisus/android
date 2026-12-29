package us.chaosis.music

import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.*
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject

fun JSONObject.label(key: String) = if (isNull(key)) "" else optString(key)
fun JSONObject.rows(key: String): List<JSONObject> = optJSONArray(key)?.let { a ->
    (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}.orEmpty()
fun JSONObject.words(key: String): String = optJSONArray(key)?.let { a ->
    (0 until a.length()).joinToString(", ") { a.optString(it) }
}.orEmpty()

// Populate relationships before publishing the immutable list to Compose.
@androidx.compose.runtime.Immutable
class Band(val data: JSONObject) {
    val name = data.getString("name")
    val slug = data.getString("slug")
    val place = listOf(data.label("city"), data.label("country")).filter { it.isNotBlank() }.joinToString(", ")
    val records = data.rows("releases")
    val live = data.rows("live")
    val photo = data.optJSONObject("photo")?.label("url")
    val thumbnail = data.label("thumbnail").ifEmpty { photo.orEmpty() }
    val formed = data.label("formed")
    val sceneYear = formed.toIntOrNull() ?: records.mapNotNull { it.label("year").toIntOrNull() }.minOrNull()
    val status = data.label("status")
    val country = data.label("country")
    val playable = records.filter { it.optJSONObject("listen")?.optJSONObject("embed") != null }
    val city = data.label("city")
    val aka = data.optJSONArray("aka")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
    val rank = data.optInt("rank", Int.MAX_VALUE)
    var splits: List<Band> = emptyList(); internal set
    var shared: List<Band> = emptyList(); internal set
    var neighbours: List<Band> = emptyList(); internal set
    val searchable = listOf(name, place, data.label("region"), data.label("description"), data.words("aka"),
        data.words("members"), records.joinToString(" ") { it.label("title") + " " + it.words("with") }).joinToString(" ").lowercase()
}

class Playback {
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var index by mutableIntStateOf(0)
    var titles by mutableStateOf<List<String>>(emptyList())
    var duration by mutableLongStateOf(0L)
    var hasNext by mutableStateOf(false)
    var shuffle by mutableStateOf(false)
    var repeat by mutableIntStateOf(Player.REPEAT_MODE_OFF)
    var error by mutableStateOf<String?>(null)
    var video by mutableStateOf(false)
    var tick by mutableIntStateOf(0)
    fun read(p: Player) {
        playing = p.isPlaying
        buffering = p.playbackState == Player.STATE_BUFFERING
        index = p.currentMediaItemIndex
        titles = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaMetadata.title?.toString().orEmpty() }
        duration = p.duration.coerceAtLeast(0)
        hasNext = p.hasNextMediaItem()
        shuffle = p.shuffleModeEnabled
        repeat = p.repeatMode
        error = p.playerError?.let { "Playback failed" }
        video = p.videoSize.width > 0
        tick++
    }
}

class CatalogueActivity : ComponentActivity() {
    var bands by mutableStateOf<List<Band>>(emptyList())
    val lookup get() = bandIndex
    private var bandIndex: Map<String, Band> = emptyMap()
    val stars = mutableStateMapOf<String, JSONObject>()
    val history = mutableStateListOf<String>()
    val downloads = mutableStateMapOf<String, String>()
    var player by mutableStateOf<MediaController?>(null)
    var release by mutableStateOf<Release?>(null)
    var resolving by mutableStateOf(false)
    var notice by mutableStateOf("")
    var preview by mutableStateOf<Preview?>(null)
    val playback = Playback()
    private var job: Job? = null
    private val prefs by lazy { getSharedPreferences("native-catalogue", MODE_PRIVATE) }
    private val downloadPrefs by lazy { getSharedPreferences("downloads", MODE_PRIVATE) }
    private val downloadListener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key != null) p.getString(key, null)?.let { downloads[key] = it } ?: downloads.remove(key)
    }
    private val connection by lazy {
        MediaController.Builder(this, SessionToken(this, ComponentName(this, PlayerService::class.java))).buildAsync()
    }
    private val listener = object : Player.Listener {
        override fun onEvents(p: Player, events: Player.Events) = playback.read(p)
        override fun onPlayerError(error: PlaybackException) { notice = "Playback failed. Tap play to retry." }
        override fun onPlaybackStateChanged(state: Int) {
            val p = player ?: return
            val current = release ?: return
            if (state == Player.STATE_BUFFERING && !resolving && p.playWhenReady &&
                switchToDownload(p.currentMediaItem?.playlistIndex ?: p.currentMediaItemIndex, p.currentPosition)) return
            // Clearing a queue can synchronously report ENDED. Only advance a loaded record.
            if (state == Player.STATE_ENDED && p.playbackState == state && !resolving &&
                p.currentMediaItem?.mediaId == current.key && p.playerError == null &&
                p.repeatMode == Player.REPEAT_MODE_OFF && job?.isActive != true) {
                playNext()
            }
        }
    }

    private fun merge(a: JSONArray) {
        for (i in 0 until a.length()) a.optJSONObject(i)?.let {
            if (it.label("key").isNotEmpty() && it.label("slug").isNotEmpty()) stars[it.getString("key")] = it
        }
    }
    private fun persist() = prefs.edit().putString("stars", JSONArray(stars.values.toList()).toString()).apply()
    fun star(b: Band, r: JSONObject) {
        val key = r.getString("key")
        val release = releaseFor(b, r, false)
        if (stars.remove(key) == null) {
            stars[key] = JSONObject().put("key", key).put("slug", b.slug).put("title", r.label("title")).put("at", System.currentTimeMillis())
            release?.let { pin(it) }
        } else release?.let { rel ->
            if (bookmarkedReleases().any { it.second.key == rel.key }) return@let
            DownloadService.cancel(rel)
            lifecycleScope.launch(Dispatchers.IO) {
                Library.release(this@CatalogueActivity, rel.key)
                if (!Library.saved(this@CatalogueActivity, rel)) downloadPrefs.edit().remove(rel.key).apply()
            }
        }
        persist()
    }
    fun pin(r: Release) = startService(Intent(this, DownloadService::class.java).putExtra("release", r.json().toString()))
    fun isKept(b: Band, r: JSONObject) = releaseFor(b, r, false)?.let { Library.isKept(this, it.key) } == true

    fun releaseFor(b: Band, row: JSONObject, live: Boolean): Release? {
        val listen = (if (live) row else row.optJSONObject("listen")) ?: return null
        val embed = listen.optJSONObject("embed") ?: return null
        val cover = row.optJSONObject("cover")?.label("url").orEmpty().ifEmpty { embed.label("video").takeIf { it.isNotEmpty() }?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }.orEmpty() }
        // Single-video records carry a timestamped tracklist; keep it with the release for chapter navigation.
        val withChapters = listen.optJSONArray("tracks")?.let { JSONObject(embed.toString()).put("chapters", it) } ?: embed
        return Release(b.name, row.label("title"), row.label("year"), embed.label("type"), listen.label("url"), withChapters, cover, b.slug)
    }

    /** Earlier versions kept every played record; keep only bookmarked ones and move the rest to the cache. */
    private fun migrate() {
        val releases = bookmarkedReleases()
        val keep = releases.map { it.second.key }.toSet()
        java.io.File(filesDir, "music").listFiles().orEmpty().filter { it.isDirectory && it.name !in keep && !it.name.endsWith(".partial") }.forEach { Library.release(this, it.name) }
        queueMissing(releases)
    }

    private fun bookmarkedReleases() = stars.values.mapNotNull { star ->
        val band = bandIndex[star.label("slug")] ?: return@mapNotNull null
        val key = star.label("key")
        val record = band.records.firstOrNull { it.label("key") == key } ?: return@mapNotNull null
        releaseFor(band, record, false)?.let { key to it }
    }

    private fun queueMissing(releases: List<Pair<String, Release>>) {
        releases.distinctBy { it.second.key }.forEach { (key, r) ->
            if (Library.isKept(this, r.key)) {
                runOnUiThread { downloads[r.key] = "Saved" }
            } else if (!DownloadService.saving(r.key)) runOnUiThread {
                if (isDestroyed || !stars.containsKey(key)) return@runOnUiThread
                // A catalogue refresh can finish after Android has stopped the activity.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) pin(r)
                else pendingDownloads[key] = r
            }
        }
    }

    internal fun importBookmarks(rows: JSONArray) {
        merge(rows)
        persist()
        val releases = bookmarkedReleases()
        lifecycleScope.launch(Dispatchers.IO) { queueMissing(releases) }
    }

    val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            try {
                val rows = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)!!.source().buffer().use {
                        require(!it.request(2L * 1024 * 1024 + 1))
                        JSONArray(it.readUtf8())
                    }
                }
                importBookmarks(rows)
                message("Bookmarks imported")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message("Couldn’t import bookmarks") }
        }
    }
    val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runCatching { contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(JSONArray(stars.values.toList()).toString(2)) } }
            .onFailure { message("Couldn’t export bookmarks") }
    }
    fun share(b: Band, r: JSONObject? = null) {
        val page = "https://chaosis.us/bands/${b.slug}/"
        val url = r?.optJSONObject("listen")?.label("url").orEmpty()
        val text = if (r == null) "${b.name}\n$page"
            else listOf("${b.name} – ${r.label("title")}" + r.label("year").takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty(), url, "via $page").filter(String::isNotBlank).joinToString("\n")
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            .putExtra(Intent.EXTRA_SUBJECT, if (r == null) b.name else "${b.name} – ${r.label("title")}")
        runCatching { startActivity(Intent.createChooser(send, "share")) }.onFailure { message("Couldn’t open the share menu") }
    }

    fun related(b: Band) = (b.splits + b.shared + b.neighbours).distinctBy { it.slug }.filter { it.slug != b.slug }

    // null selects related bands automatically. An empty queue ends the discovery row.
    var upcoming by mutableStateOf<List<Pair<Band, JSONObject>>?>(null)
        private set

    fun upNext(): Pair<Band, JSONObject>? {
        upcoming?.let { return it.firstOrNull() }
        val r = release ?: return null
        val b = bandIndex[r.slug] ?: return null
        val i = b.playable.indexOfFirst { it.optJSONObject("listen")?.label("url") == r.url }
        b.playable.getOrNull(i + 1)?.takeIf { i >= 0 }?.let { return b to it }
        val heard = history.toSet()
        val pool = related(b).filter { it.playable.isNotEmpty() }
        val next = pool.firstOrNull { it.slug !in heard } ?: run {
            val k = bands.indexOf(b)
            (bands.drop(k + 1) + bands.take(k.coerceAtLeast(0))).firstOrNull { it.playable.isNotEmpty() && it.slug !in heard }
        } ?: return null
        return next to next.playable.first()
    }
    fun playNext() {
        val (band, record) = upNext() ?: return
        val queue = upcoming
        play(band, record, false, remaining = queue?.subList(1, queue.size))
    }

    fun playRecord(records: List<Pair<Band, JSONObject>>, index: Int) {
        val (band, record) = records[index]
        play(band, record, false, remaining = records.subList(index + 1, records.size))
    }

    fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    fun link(url: String) {
        val uri = Uri.parse(url)
        if (uri.scheme in setOf("http", "https", "mailto")) runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }.onFailure { message("Couldn’t open the link") }
    }

    private val refreshes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private val pendingDownloads = mutableMapOf<String, Release>()

    override fun onStart() {
        super.onStart()
        if (pendingDownloads.isNotEmpty()) {
            val pending = pendingDownloads.toList()
            pendingDownloads.clear()
            lifecycleScope.launch(Dispatchers.IO) { queueMissing(pending) }
        }
        refreshes.trySend(Unit)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        merge(JSONArray(prefs.getString("stars", "[]")!!))
        prefs.getString("history", null)?.let { h -> JSONArray(h).let { a -> (0 until a.length()).forEach { history.add(a.getString(it)) } } }
        // A download interrupted by the process dying stays "Saving" forever unless cleared here.
        downloadPrefs.all.filter { (k, v) -> v == "Saving" && !DownloadService.saving(k) }.keys.forEach { downloadPrefs.edit().remove(it).apply() }
        downloadPrefs.all.forEach { (k, v) -> if (v is String) downloads[k] = v }
        downloadPrefs.registerOnSharedPreferenceChangeListener(downloadListener)
        connection.addListener({
            if (!isDestroyed) {
                val p = connection.get()
                player = p
                p.addListener(listener)
                playback.read(p)
                if (!resolving) prefs.getString("release", null)?.let {
                    val saved = Release.read(JSONArray(it))
                    if (p.mediaItemCount > 0) release = saved
                    else startRelease(saved, prefs.getInt("index", 0), prefs.getLong("position", 0), false)
                }
            }
        }, { runOnUiThread(it) })
        lifecycleScope.launch {
            load(withContext(Dispatchers.IO) { Catalogue.initial(this@CatalogueActivity) })
            // Serialize foreground checks behind the initial load and any in-flight refresh.
            for (request in refreshes) {
                withContext(Dispatchers.IO) { Catalogue.refresh(this@CatalogueActivity) }?.let { load(it) }
            }
        }
        setContent { ChaosUi(this) }
    }

    private suspend fun load(entries: List<Band>) {
            bands = withContext(Dispatchers.Default) {
                entries
                    .sortedWith(compareBy({ it.photo.isNullOrEmpty() }, { it.data.optInt("rank", Int.MAX_VALUE) }, { it.name }))
                    .also { list ->
                        bandIndex = list.associateBy { it.slug }
                        // Offline audio is stored by a hash of the stream URL; compute it once instead of per row.
                        list.forEach { b -> (b.records.mapNotNull { it.optJSONObject("listen") } + b.live).forEach { l ->
                            l.label("url").takeIf { it.isNotEmpty() }?.let { u -> l.put("_offline", Release("", "", "", "", u).key) }
                        } }
                        migrate()
                        relate(list)
                    }
            }
    }

    private fun relate(list: List<Band>) {
        val byName = HashMap<String, Band>()
        list.forEach { b -> (listOf(b.name) + b.aka).forEach { byName.putIfAbsent(it.lowercase().trim(), b) } }
        val byCity = list.filter { it.city.isNotBlank() }.groupBy { it.city.lowercase() + "|" + it.country }
        val byCountry = list.filter { it.country.isNotBlank() }.groupBy { it.country }.mapValues { (_, bands) ->
            bands.sortedBy { it.rank }.groupBy { it.sceneYear }
        }
        list.forEach { b ->
            b.splits = b.records.flatMap { r -> r.optJSONArray("with")?.let { a -> (0 until a.length()).mapNotNull { byName[a.optString(it).lowercase().trim()] } }.orEmpty() }
                .groupingBy { it }.eachCount().entries.sortedWith(compareBy({ -it.value }, { it.key.rank })).map { it.key }.filter { it.slug != b.slug }
            b.shared = b.data.rows("connected").mapNotNull { bandIndex[it.label("slug")] }
            val excluded = (b.shared + b.splits + b).toSet()
            fun distance(year: Int?) = if (year == null || b.sceneYear == null) Int.MAX_VALUE
                else kotlin.math.abs(year - b.sceneYear)
            val local = byCity[b.city.lowercase() + "|" + b.country].orEmpty().filterNot { it in excluded }
                .sortedWith(compareBy({ distance(it.sceneYear) }, { it.rank })).take(20)
            // Walk year groups only until a small city has enough suggestions.
            b.neighbours = if (local.size >= 8) local else {
                val years = byCountry[b.country].orEmpty()
                local + years.keys.sortedBy { distance(it) }.asSequence()
                    .flatMap { years.getValue(it) }.filterNot { it in excluded || it in local }.take(8 - local.size)
            }
        }
    }

    private fun clearQueue() {
        release = null
        job?.cancel()
        player?.stop()
        player?.clearMediaItems()
        PlayerService.headers.clear()
    }

    fun closePlayer() {
        clearQueue()
        upcoming = null
        resolving = false
        notice = ""
        prefs.edit().remove("release").apply()
    }

    /** Chapter start (ms) and title for a single-file release with a tracklist. */
    val chapters: List<Pair<Long, String>> get() {
        val a = release?.embed?.optJSONArray("chapters") ?: return emptyList()
        if (playback.titles.size > 1) return emptyList()
        // Chapters use start times ("s"). Playlist entries carry durations ("n").
        val rows = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
        if (rows.size < 2 || rows.any { !it.has("s") }) return emptyList()
        return rows.map { it.optLong("s") * 1000 to it.optString("t") }
    }
    fun trackTitles() = chapters.map { it.second }.ifEmpty { playback.titles }
    fun trackIndex(pos: Long) = chapters.takeIf { it.isNotEmpty() }?.let { c -> c.indexOfLast { it.first <= pos }.coerceAtLeast(0) } ?: playback.index
    // A stream may still be queued when its offline download finishes.
    private fun switchToDownload(track: Int, position: Long? = null): Boolean {
        val r = release ?: return false
        val p = player ?: return false
        if (p.currentMediaItem?.mediaMetadata?.extras?.getBoolean("offline") == true) return false
        if (downloads[r.key] != "Saved" || !Library.saved(this, r)) return false
        startRelease(r, track, position)
        return true
    }

    fun jump(i: Int) {
        val p = player ?: return
        val index = if (i in 0 until p.mediaItemCount) p.getMediaItemAt(i).playlistIndex ?: i else i
        if (switchToDownload(index)) return
        val c = chapters
        if (c.isNotEmpty()) c.getOrNull(i)?.let { p.seekTo(it.first) } else p.seekTo(i, 0)
        p.play()
    }
    fun skip(step: Int) {
        val p = player ?: return
        val c = chapters
        if (c.isEmpty()) {
            // Media3 resolves repeat and shuffle before we map the queue to the saved album.
            val target = when {
                step > 0 -> p.nextMediaItemIndex
                p.currentPosition > p.maxSeekToPreviousPosition -> p.currentMediaItemIndex
                else -> p.previousMediaItemIndex
            }
            if (target != C.INDEX_UNSET && switchToDownload(p.getMediaItemAt(target).playlistIndex ?: target)) return
            when {
                step <= 0 -> p.seekToPrevious()
                // More tracks may still be loading from a YouTube playlist.
                p.hasNextMediaItem() || job?.isActive == true -> p.seekToNextMediaItem()
                else -> playNext()
            }
            return
        }
        val i = trackIndex(p.currentPosition)
        val target = if (step < 0 && p.currentPosition - c[i].first > 3000) i else i + step
        when {
            target in c.indices -> if (!switchToDownload(target)) p.seekTo(c[target].first)
            step < 0 -> p.seekTo(0)
            else -> playNext()
        }
    }

    // Several records share titles such as "Split", so match the stream URL.
    fun isCurrent(b: Band, r: JSONObject, live: Boolean = false) = release?.let { it.slug == b.slug && it.url == (if (live) r else r.optJSONObject("listen"))?.label("url") } == true

    private fun addHistory(slug: String) {
        history.remove(slug); history.add(0, slug)
        while (history.size > 20) history.removeAt(history.lastIndex)
        prefs.edit().putString("history", JSONArray(history.toList()).toString()).apply()
    }

    fun discover(from: List<Band> = bands, followRow: Boolean = false): Band? {
        val b = from.filter { it.playable.isNotEmpty() }.randomOrNull() ?: return null
        play(b, b.playable.random(), false, bandOrder = from.takeIf { followRow })
        return b
    }

    fun play(b: Band, row: JSONObject, live: Boolean, track: Int = -1,
             bandOrder: List<Band>? = null, remaining: List<Pair<Band, JSONObject>>? = null) {
        upcoming = remaining ?: bandOrder?.let { order ->
            val start = order.indexOfFirst { it.slug == b.slug }
            val index = b.playable.indexOf(row)
            if (start < 0 || index < 0) return@let null
            buildList {
                b.playable.drop(index + 1).forEach { add(b to it) }
                for (i in start + 1 until order.size) {
                    val next = order[i]
                    next.playable.forEach { add(next to it) }
                }
            }
        }
        val p = player
        if (isCurrent(b, row, live) && !resolving && p != null && p.mediaItemCount > 0 &&
            p.playbackState != Player.STATE_ENDED && p.playerError == null) {
            if (track < 0) return togglePlayback()
            if (p.currentMediaItem?.playlistIndex == null) return jump(track)
            val index = (0 until p.mediaItemCount).firstOrNull { p.getMediaItemAt(it).playlistIndex == track }
            if (index != null) return jump(index)
        }
        val listen = if (live) row else row.optJSONObject("listen") ?: return
        val r = releaseFor(b, row, live) ?: return link(listen.label("url"))
        startRelease(r, track)
    }

    fun togglePlayback() {
        val p = player ?: return
        val current = release ?: return
        if (resolving) return
        when {
            p.playerError != null -> startRelease(current, p.currentMediaItem?.playlistIndex ?: p.currentMediaItemIndex, p.currentPosition)
            p.mediaItemCount == 0 -> startRelease(current, prefs.getInt("index", 0), prefs.getLong("position", 0))
            p.isPlaying -> p.pause()
            else -> if (!switchToDownload(p.currentMediaItem?.playlistIndex ?: p.currentMediaItemIndex, p.currentPosition)) p.play()
        }
    }

    private fun startRelease(r: Release, track: Int, position: Long? = null, autoplay: Boolean = true) {
        clearQueue()
        release = r
        notice = ""
        resolving = true
        if (autoplay) addHistory(r.slug)
        job = lifecycleScope.launch {
            try {
                val local = Library.saved(this@CatalogueActivity, r)
                val parts = if (local) null else retryStream { Library.youtubeParts(this@CatalogueActivity, r) }
                val selected = if (parts == null) 0 else track.coerceIn(0, parts.lastIndex)
                val tracks = if (local) withContext(Dispatchers.IO) {
                    Library.local(this@CatalogueActivity, r)
                } else retryStream {
                    if (parts != null) listOf(Library.youtubeTrack(this@CatalogueActivity, r, parts[selected]))
                    else Library.online(this@CatalogueActivity, r)
                }
                check(tracks.isNotEmpty())
                val p = withContext(Dispatchers.IO) { connection.get() }
                tracks.forEach { if (it.headers.isNotEmpty()) PlayerService.headers[it.uri.toString()] = it.headers }
                prefs.edit().putString("release", r.json().toString())
                    .putInt("index", if (parts != null) selected else track.coerceIn(0, tracks.lastIndex))
                    .putLong("position", position ?: 0).apply()
                p.setMediaItems(tracks.map<Track, MediaItem> { it.item(r, parts?.let { selected }) }, track.coerceIn(0, tracks.lastIndex), position ?: 0)
                if (position == null && parts == null && track > 0 && tracks.size == 1) chapters.getOrNull(track)?.let { p.seekTo(it.first) }
                p.prepare()
                p.playWhenReady = autoplay
                resolving = false
                // Resolve the rest of a playlist while the first video plays.
                parts?.let {
                    val order = (selected + 1..parts.lastIndex) + (selected - 1 downTo 0)
                    for (i in order) {
                        val watch = parts[i]
                        val t = try {
                            retryStream { Library.youtubeTrack(this@CatalogueActivity, r, watch) }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { null }
                        if (t != null) {
                            if (t.headers.isNotEmpty()) PlayerService.headers[t.uri.toString()] = t.headers
                            p.addMediaItem(if (i < selected) 0 else p.mediaItemCount, t.item(r, i))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                resolving = false
                notice = "Couldn’t load ${r.title}. Tap play to retry."
                message(notice)
            }
        }
    }

    override fun onDestroy() {
        downloadPrefs.unregisterOnSharedPreferenceChangeListener(downloadListener)
        player?.removeListener(listener)
        MediaController.releaseFuture(connection)
        super.onDestroy()
    }
}

internal suspend fun <T> retryStream(load: () -> T): T {
    for (attempt in 0..3) {
        try {
            return withContext(Dispatchers.IO) { load() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt == 3) throw e
            delay(500L shl attempt)
        }
    }
    error("Unreachable")
}
