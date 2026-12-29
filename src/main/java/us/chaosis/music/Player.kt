package us.chaosis.music

import android.graphics.drawable.BitmapDrawable
import android.view.TextureView
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.palette.graphics.Palette
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.delay

/** Current playback position, refreshed only while something is visible and playing. */
@Composable fun position(app: CatalogueActivity): Long {
    var pos by remember { mutableLongStateOf(app.player?.currentPosition ?: 0) }
    LaunchedEffect(app.player, app.playback.playing, app.playback.tick) {
        while (true) { pos = app.player?.currentPosition ?: 0; if (!app.playback.playing) break; delay(250) }
    }
    return pos
}

private fun status(app: CatalogueActivity, r: Release) = when {
    app.notice.isNotEmpty() -> app.notice
    app.resolving -> "loading record…"
    app.playback.error != null -> app.playback.error!!
    app.downloads.containsKey(r.key) -> ""
    else -> "streaming"
}

/** Start and end (ms) of the current track: a chapter of a single video, or the whole media item. */
private fun span(app: CatalogueActivity, pos: Long): Pair<Long, Long> {
    val c = app.chapters
    if (c.isEmpty()) return 0L to app.playback.duration
    val i = app.trackIndex(pos)
    return c[i].first to (c.getOrNull(i + 1)?.first ?: app.playback.duration).coerceAtLeast(c[i].first)
}

@Composable fun MiniPlayer(app: CatalogueActivity, expand: () -> Unit) {
    val r = app.release ?: return
    val pb = app.playback
    val pos = position(app)
    val loading = app.resolving || pb.buffering
    val titles = app.trackTitles()
    val index = app.trackIndex(pos)
    val more = index < titles.lastIndex || (app.chapters.isEmpty() && pb.hasNext) || remember(r, app.upcoming, app.bands, app.history.firstOrNull()) { app.upNext() } != null
    Column(Modifier.fillMaxWidth().background(Ink.card)) {
        HorizontalDivider(color = Ink.line)
        Row(Modifier.fillMaxWidth().clickable(onClick = expand).pointerInput(Unit) { detectVerticalDragGestures { _, dy -> if (dy < -12) expand() } }
            .padding(start = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(r.cover, Modifier.size(46.dp), label = r.title)
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                T(titles.getOrNull(index)?.takeIf { it.isNotEmpty() && !app.resolving } ?: r.title, 13.sp, bold = true)
                T(if (app.notice.isNotEmpty()) app.notice else r.band + " · " + r.title, 11.sp, if (app.notice.isNotEmpty()) Ink.red else Ink.muted)
            }
            IconButton({ app.togglePlayback() }, enabled = !app.resolving) {
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), Ink.ink, strokeWidth = 2.dp)
                else Icon(if (pb.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (pb.playing) "pause" else "play", Modifier.size(30.dp), tint = Ink.ink)
            }
            IconButton({ app.skip(1) }, enabled = more) {
                Icon(Icons.Filled.SkipNext, "next track", tint = if (more) Ink.ink else Ink.dim)
            }
        }
        if (app.resolving) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Ink.ink, trackColor = Ink.line)
        else LinearProgressIndicator({ span(app, pos).let { (a, b) -> if (b > a) ((pos - a).toFloat() / (b - a)).coerceIn(0f, 1f) else 0f } }, Modifier.fillMaxWidth().height(2.dp),
            color = Ink.ink, trackColor = Ink.line, drawStopIndicator = {})
    }
}

@Composable internal fun coverTint(url: String): Color {
    val context = LocalContext.current
    var tint by remember(url) { mutableStateOf(Ink.card) }
    LaunchedEffect(url) {
        if (url.isEmpty()) return@LaunchedEffect
        val result = context.imageLoader.execute(ImageRequest.Builder(context).data(Images.sized(url, 300)).allowHardware(false).build())
        val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@LaunchedEffect
        Palette.from(bitmap).generate().let { p -> (p.darkMutedSwatch ?: p.mutedSwatch ?: p.dominantSwatch)?.rgb?.let { tint = Color(it) } }
    }
    return tint
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable fun FullPlayer(app: CatalogueActivity, close: () -> Unit, open: (String) -> Unit) {
    val r = app.release ?: return
    val p = app.player
    val pb = app.playback
    val pos = position(app)
    val tint = coverTint(r.cover)
    val band = app.lookup[r.slug]
    val record = band?.records?.let { rows -> rows.firstOrNull { it.optJSONObject("listen")?.label("url") == r.url } ?: rows.firstOrNull { it.label("title") == r.title } }
    val next = remember(r, app.upcoming, app.bands, app.history.firstOrNull()) { app.upNext() }
    var seeking by remember { mutableStateOf<Float?>(null) }
    var drag by remember { mutableFloatStateOf(0f) }
    val titles = app.trackTitles()
    val index = app.trackIndex(pos)
    val dismiss = Modifier.pointerInput(Unit) { detectVerticalDragGestures(onDragEnd = { if (drag > 150) close(); drag = 0f }) { c, dy -> c.consume(); drag += dy } }
    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tint, .65f to Ink.bg)).clickable(enabled = false) {}
        .statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp)) {
        Row(Modifier.fillMaxWidth().then(dismiss).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close) { Icon(Icons.Filled.KeyboardArrowDown, "minimize player", Modifier.size(32.dp), tint = Ink.ink) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                T("now playing", 10.sp, Ink.muted); T(r.band, 13.sp, bold = true, modifier = Modifier.clickable { open(r.slug) })
            }
            IconButton({ app.closePlayer(); close() }) { Icon(Icons.Filled.Close, "stop and close", tint = Ink.ink) }
        }
        Spacer(Modifier.height(18.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(if (pb.video) 16 / 9f else 1f).border(1.dp, Ink.line).then(dismiss)) {
            if (pb.video && p != null) {
                val context = LocalContext.current
                val view = remember { TextureView(context) }
                AndroidView({ view }, Modifier.fillMaxSize().background(Color.Black))
                DisposableEffect(p, view) { p.setVideoTextureView(view); onDispose { p.clearVideoTextureView(view) } }
            } else Cover(r.cover, Modifier.fillMaxSize(), px = 700, label = r.title)
        }
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                T(titles.getOrNull(index)?.takeIf { it.isNotEmpty() && !app.resolving } ?: r.title, 20.sp, Color.White, bold = true, lines = 2,
                    modifier = Modifier.basicMarquee())
                T(listOf(r.band, r.title, r.year).filter(String::isNotBlank).joinToString(" · "), 13.sp, Ink.muted, lines = 2, modifier = Modifier.clickable { open(r.slug) })
            }
            if (band != null && record != null && record.label("key").isNotEmpty()) {
                val saved = app.stars.containsKey(record.label("key"))
                IconButton({ app.star(band, record) }) { Icon(if (saved) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder, if (saved) "unsave" else "save", tint = Ink.ink) }
            }
            if (band != null) IconButton({ app.share(band, record) }) { Icon(Icons.Filled.Share, if (record != null) "share record" else "share band", tint = Ink.ink) }
        }
        Spacer(Modifier.height(10.dp))
        // Within a chapter the bar covers that track only; positions are relative to the track start.
        val (start, end) = span(app, pos)
        val dur = (end - start).toFloat()
        Slider(seeking ?: (pos - start).toFloat().coerceIn(0f, dur.coerceAtLeast(1f)), { seeking = it }, enabled = dur > 0,
            valueRange = 0f..dur.coerceAtLeast(1f), onValueChangeFinished = { seeking?.let { p?.seekTo(start + it.toLong()) }; seeking = null },
            colors = SliderDefaults.colors(thumbColor = Ink.ink, activeTrackColor = Ink.ink, inactiveTrackColor = Ink.line),
            thumb = { Box(Modifier.size(14.dp).background(Ink.ink, androidx.compose.foundation.shape.CircleShape)) },
            track = { state -> SliderDefaults.Track(state, Modifier.height(4.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null,
                colors = SliderDefaults.colors(activeTrackColor = Ink.ink, inactiveTrackColor = Ink.line)) })
        Row(Modifier.fillMaxWidth()) {
            T(time((seeking ?: (pos - start).toFloat()).toLong()), 11.sp, Ink.muted, modifier = Modifier.weight(1f)); T(if (dur > 0) time(end - start) else "--:--", 11.sp, Ink.muted)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            IconButton({ p?.shuffleModeEnabled = !pb.shuffle }) { Icon(Icons.Filled.Shuffle, "shuffle", tint = if (pb.shuffle) Ink.green else Ink.muted) }
            IconButton({ app.skip(-1) }, Modifier.size(56.dp)) { Icon(Icons.Filled.SkipPrevious, "previous", Modifier.size(38.dp), tint = Ink.ink) }
            RoundPlay(pb.playing, app.resolving || pb.buffering, 70.dp) { app.togglePlayback() }
            IconButton({ app.skip(1) }, Modifier.size(56.dp), enabled = index < titles.lastIndex || (app.chapters.isEmpty() && pb.hasNext) || next != null) {
                Icon(Icons.Filled.SkipNext, "next", Modifier.size(38.dp), tint = Ink.ink)
            }
            IconButton({ p?.repeatMode = when (pb.repeat) { Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL; Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF } }) {
                Icon(if (pb.repeat == Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat, "repeat", tint = if (pb.repeat != Player.REPEAT_MODE_OFF) Ink.green else Ink.muted)
            }
        }
        DownloadSummary(app, r, record != null && app.stars.containsKey(record.label("key")))
        val s = status(app, r)
        if (s.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CloudDownload, null, Modifier.size(15.dp), tint = Ink.muted)
            Spacer(Modifier.width(6.dp)); T(s, 11.sp, if (s.startsWith("Download failed") || s.startsWith("Could not") || s.startsWith("Playback")) Ink.red else Ink.muted, lines = 2)
        }
        if (pb.repeat == Player.REPEAT_MODE_OFF) next?.let { (nb, nr) ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { app.playNext() }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                T("up next  ", 11.sp, Ink.dim); T("${nb.name} · ${nr.label("title")}", 12.sp, Ink.muted, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.SkipNext, null, Modifier.size(16.dp), tint = Ink.muted)
            }
        }
        if (titles.size > 1) {
            SectionTitle("tracks")
            titles.forEachIndexed { i, title ->
                TrackRow(i, title, i == index, pb.playing, app.downloads[r.key] == "Saved", DownloadService.progress[r.key], titles.size) { app.jump(i) }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable fun TrackRow(index: Int, title: String, selected: Boolean, playing: Boolean,
                         downloaded: Boolean, progress: DownloadProgress?, count: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(28.dp)) {
            if (selected && playing) Icon(Icons.Filled.GraphicEq, "playing", Modifier.size(16.dp), tint = Ink.green)
            else T("${index + 1}", 12.sp, if (selected) Ink.green else Ink.dim)
        }
        T(title, 14.sp, if (selected) Ink.green else Ink.ink, bold = selected, lines = 3, modifier = Modifier.weight(1f))
        val current = progress?.takeIf { it.total == count }
        when {
            downloaded -> Icon(Icons.Filled.DownloadDone, "downloaded", Modifier.size(16.dp), tint = Ink.green)
            current != null && index + 1 < current.track ->
                Icon(Icons.Filled.Check, "track complete", Modifier.size(16.dp), tint = Ink.green)
            current != null && index + 1 == current.track -> {
                if (current.percent == null) CircularProgressIndicator(Modifier.size(16.dp), color = Ink.green, strokeWidth = 2.dp)
                else T("${current.percent}%", 12.sp, Ink.green)
            }
        }
    }
}

@Composable fun DownloadCaption(app: CatalogueActivity, record: org.json.JSONObject) {
    val key = record.optJSONObject("listen")?.label("_offline") ?: return
    val label = downloadLabel(app, key) ?: return
    T(label, 11.sp, if (label == "Download failed") Ink.red else Ink.green, lines = 2)
}

@Composable fun DownloadSummary(app: CatalogueActivity, release: Release, saved: Boolean) {
    if (!saved) return
    val key = release.key
    val label = downloadLabel(app, key) ?: return
    val progress = DownloadService.progress[key]
    val failed = label == "Download failed"
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(if (label == "Downloaded") Icons.Filled.DownloadDone else Icons.Filled.CloudDownload,
            null, Modifier.size(16.dp), tint = if (failed) Ink.red else Ink.green)
        Spacer(Modifier.width(6.dp))
        T(label, 12.sp, if (failed) Ink.red else Ink.green, modifier = Modifier.weight(1f))
        if (failed) TextButton({ app.pin(release) }) { T("Retry", 12.sp) }
        else if (progress?.total != 1) progress?.albumFraction?.let {
            T("${(it * 100).toInt()}% overall", 11.sp, Ink.muted)
        }
    }
    if (app.downloads[key] == "Saving") {
        val fraction = progress?.albumFraction
        val bar = Modifier.fillMaxWidth().height(3.dp)
        if (fraction == null) LinearProgressIndicator(bar, color = Ink.green, trackColor = Ink.line)
        else LinearProgressIndicator({ fraction }, bar, color = Ink.green, trackColor = Ink.line, drawStopIndicator = {})
    }
}
