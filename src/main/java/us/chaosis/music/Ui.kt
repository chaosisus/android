package us.chaosis.music

import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest

val Mono = FontFamily(Font(R.font.sometype_mono))
val Display = FontFamily(Font(R.font.special_elite))

// Same palette as site/assets/site.css.
object Ink {
    val bg = Color(0xff121211)
    val card = Color(0xff1b1a17)
    val field = Color(0xff1f1e1b)
    val line = Color(0xff34322d)
    val strong = Color(0xff57534b)
    val ink = Color(0xffede9e0)
    val muted = Color(0xff9a958a)
    val dim = Color(0xff5c5850)
    val red = Color(0xffff7468)
    val green = Color(0xff5fd07e)
    val soot = Color(0xff0d0d0c)
}

@Composable fun ChaosTheme(content: @Composable () -> Unit) {
    val base = TextStyle(fontFamily = Mono, color = Ink.ink)
    MaterialTheme(
        colorScheme = darkColorScheme(primary = Ink.ink, onPrimary = Ink.bg, background = Ink.bg, surface = Ink.bg, onSurface = Ink.ink,
            surfaceVariant = Ink.field, onSurfaceVariant = Ink.muted, outline = Ink.line, secondary = Ink.green),
        typography = Typography(bodyLarge = base.copy(fontSize = 15.sp), bodyMedium = base.copy(fontSize = 13.sp), bodySmall = base.copy(fontSize = 11.sp),
            labelLarge = base.copy(fontSize = 13.sp), labelMedium = base.copy(fontSize = 12.sp), labelSmall = base.copy(fontSize = 11.sp),
            titleMedium = base.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold)),
        content = content)
}

@Composable fun T(text: String, size: TextUnit = 13.sp, color: Color = Ink.ink, bold: Boolean = false, lines: Int = 1, display: Boolean = false, modifier: Modifier = Modifier) {
    Text(text, modifier, color = color, fontSize = size, fontFamily = if (display) Display else Mono, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.3)
}

private val shimmerColors = listOf(Ink.card, Ink.line, Ink.card)
private val grayscale = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })

// The animated offset is read only while drawing, so a loading tile redraws each frame without recomposing.
fun Modifier.shimmer(): Modifier = composed {
    val x = rememberInfiniteTransition(label = "shimmer").animateFloat(-600f, 1200f,
        infiniteRepeatable(tween(1300, easing = LinearEasing)), label = "x")
    drawBehind { drawRect(Brush.linearGradient(shimmerColors, Offset(x.value, 0f), Offset(x.value + 500f, 300f))) }
}

@Composable fun Picture(urls: List<String>, modifier: Modifier, gray: Boolean = false, fallback: String = "") {
    val candidates = remember(urls) { urls.filter { it.isNotBlank() }.distinct() }
    var attempt by remember(candidates) { mutableIntStateOf(0) }
    var state by remember(candidates) { mutableStateOf(if (candidates.isEmpty()) "error" else "loading") }
    val context = LocalContext.current
    Box(modifier.background(Ink.card).then(if (state == "loading") Modifier.shimmer() else Modifier), contentAlignment = Alignment.Center) {
        if (state == "error" && fallback.isNotEmpty()) T(fallback.take(2).uppercase(), 18.sp, Ink.dim, bold = true)
        candidates.getOrNull(attempt)?.let { url ->
            AsyncImage(ImageRequest.Builder(context).data(url).build(), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                colorFilter = if (gray) grayscale else null,
                onState = { s ->
                    when (s) {
                        is AsyncImagePainter.State.Success -> state = "ok"
                        is AsyncImagePainter.State.Error -> if (attempt < candidates.lastIndex) attempt++ else state = "error"
                        else -> {}
                    }
                })
        }
    }
}

@Composable fun BandPhoto(b: Band, modifier: Modifier, px: Int = 300, gray: Boolean = true) {
    val urls = remember(b.thumbnail, b.photo, px) {
        val source = if (px <= 400) b.thumbnail else b.photo.orEmpty().ifEmpty { b.thumbnail }
        listOfNotNull(Images.sized(source, px), b.thumbnail, b.photo)
    }
    Picture(urls, modifier, gray, b.name)
}

@Composable fun Cover(url: String?, modifier: Modifier, px: Int = 300, label: String = "") =
    Picture(listOfNotNull(url?.let { Images.sized(it, px) }, url), modifier, fallback = label)

@Composable fun StatusDot(status: String, size: TextUnit = 12.sp) {
    val value = status.ifEmpty { "unknown" }
    val color = when (value) { "active" -> Ink.green; "inactive" -> Ink.red; else -> Ink.muted }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(color)); Spacer(Modifier.width(6.dp)); T(value, size, color)
    }
}

@Composable fun Pill(text: String, selected: Boolean = false, count: Int? = null, dashed: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 34.dp).background(if (selected) Ink.card else Color.Transparent)
        .border(1.dp, if (selected) Ink.ink else Ink.line).clickable(onClick = onClick)
        .underline(selected).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        T(text, 13.sp, if (selected || dashed) Ink.ink else Ink.muted, bold = selected)
        if (count != null) { Spacer(Modifier.width(7.dp)); T("$count", 11.sp, Color.White) }
    }
}
private fun Modifier.underline(selected: Boolean) = if (!selected) this else this.then(Modifier.drawWithUnderline())
private fun Modifier.drawWithUnderline() = this.drawBehind {
    drawRect(Ink.ink, Offset(0f, size.height - 2.dp.toPx()), androidx.compose.ui.geometry.Size(size.width, 2.dp.toPx()))
}

@Composable fun DiscoveryTabs(records: Boolean, select: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Ink.bg)) {
        HorizontalDivider(color = Ink.line)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(false to "bands", true to "records").forEach { (showRecords, label) ->
                val selected = records == showRecords
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp)
                        .background(if (selected) Ink.card else Ink.bg)
                        .border(1.dp, if (selected) Ink.ink else Ink.line)
                        .underline(selected)
                        .selectable(selected, role = Role.Tab) { select(showRecords) },
                    contentAlignment = Alignment.Center
                ) {
                    T(label, 15.sp, if (selected) Ink.ink else Ink.muted, bold = selected)
                }
            }
        }
    }
}

@Composable fun RoundPlay(playing: Boolean, loading: Boolean, size: Dp = 56.dp, playLabel: String = "play", onClick: () -> Unit) {
    Box(Modifier.size(size).clip(CircleShape).background(Ink.ink).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        if (loading) CircularProgressIndicator(Modifier.size(size * .45f), Ink.bg, strokeWidth = 2.5.dp)
        else Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            if (playing) "pause" else playLabel, Modifier.size(size * .55f), tint = Ink.bg)
    }
}

@Composable fun BandCard(b: Band, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.background(Ink.card).border(1.dp, Ink.line).clickable(onClick = onClick).padding(5.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            BandPhoto(b, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.BottomStart).padding(7.dp).background(Color.Black).padding(horizontal = 6.dp, vertical = 3.dp)) {
                T(b.name, 13.sp, bold = true, lines = 2)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 8.dp, bottom = 3.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            T(b.formed, 11.sp, Ink.muted); StatusDot(b.status, 11.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable fun AlbumCard(app: CatalogueActivity, b: Band, r: org.json.JSONObject, modifier: Modifier, play: () -> Unit, openBand: () -> Unit) {
    val current = app.isCurrent(b, r)
    Column(modifier.combinedClickable(onLongClick = { app.share(b, r) }, onClick = play)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            Cover(r.optJSONObject("cover")?.label("url"), Modifier.fillMaxSize().border(1.dp, Ink.line), label = r.label("title"))
            if (current && (app.resolving || app.playback.playing)) Box(Modifier.matchParentSize().background(Color.Black.copy(.5f)), contentAlignment = Alignment.Center) {
                if (app.resolving) CircularProgressIndicator(Modifier.size(24.dp), Ink.ink, strokeWidth = 2.dp)
                else Icon(Icons.Filled.GraphicEq, "playing", tint = Ink.green)
            }
        }
        Spacer(Modifier.height(6.dp))
        T(r.label("title"), 13.sp, if (current) Ink.green else Ink.ink, bold = true)
        if (app.stars.containsKey(r.label("key"))) DownloadCaption(app, r)
        T(listOf(b.name, r.label("year")).filter(String::isNotBlank).joinToString(" · "), 12.sp, Ink.muted, modifier = Modifier.clickable(onClick = openBand))
    }
}

@Composable fun BandRow(b: Band, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        BandPhoto(b, Modifier.size(56.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            T(b.name, 15.sp, bold = true)
            T(listOf(b.place, b.formed).filter(String::isNotBlank).joinToString(" · "), 12.sp, Ink.muted)
        }
        StatusDot(b.status, 11.sp)
    }
}

@Composable fun SectionTitle(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(top = 22.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        T(text, 17.sp, bold = true, modifier = Modifier.weight(1f)); action?.invoke()
    }
}

fun time(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
