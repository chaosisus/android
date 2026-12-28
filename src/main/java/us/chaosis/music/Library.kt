package us.chaosis.music

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URL
import java.net.HttpURLConnection
import java.io.File
import java.security.MessageDigest

data class Release(val band: String, val title: String, val year: String, val source: String, val url: String, val embed: JSONObject = JSONObject(), val cover: String = "", val slug: String = "") {
    @OptIn(ExperimentalStdlibApi::class)
    val key = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).toHexString()
    fun json() = JSONArray(listOf(band, title, year, source, url, embed, cover, slug))
    companion object {
        fun read(row: JSONArray) = Release(row.getString(0), row.getString(1), if (row.isNull(2)) "" else row.getString(2), row.getString(3), row.getString(4), row.optJSONObject(5) ?: JSONObject(), row.optString(6), row.optString(7))
    }
}

data class Track(val title: String, val uri: Uri, val headers: Map<String,String> = emptyMap()) {
    fun item(release: Release, playlistIndex: Int? = null) = MediaItem.Builder().setMediaId(release.key).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setArtist(release.band).setTitle(title).setAlbumTitle(release.title)
            .apply {
                setExtras(android.os.Bundle().apply {
                    putBoolean("offline", uri.scheme == "file")
                    playlistIndex?.let { putInt("playlistIndex", it) }
                })
                if (release.cover.isNotEmpty()) setArtworkUri(Uri.parse(Images.sized(release.cover, 700))) }.build()).build()
}

object Library {
    // Bookmarked records are kept in files/music; removed bookmarks move to an evictable cache.
    private const val cacheLimit = 1024L * 1024 * 1024
    fun kept(context: Context, key: String) = File(context.filesDir, "music/$key")
    fun cached(context: Context, key: String) = File(context.cacheDir, "music/$key")
    fun isKept(context: Context, key: String) = File(kept(context, key), "tracks.json").isFile
    fun isCached(context: Context, key: String) = File(cached(context, key), "tracks.json").isFile
    fun folder(context: Context, release: Release) = if (isKept(context, release.key)) kept(context, release.key) else cached(context, release.key)
    fun saved(context: Context, release: Release) = isKept(context, release.key) || isCached(context, release.key)

    private fun move(from: File, to: File): Boolean {
        if (!from.isDirectory) return false
        to.parentFile?.mkdirs(); to.deleteRecursively()
        if (from.renameTo(to)) return true
        val ok = from.copyRecursively(to, overwrite = true)
        from.deleteRecursively()
        return ok
    }
    /** Moves a cached copy into permanent storage; false when it still has to be downloaded. */
    fun keep(context: Context, key: String) = isKept(context, key) || (isCached(context, key) && move(cached(context, key), kept(context, key)))
    fun release(context: Context, key: String) { if (isKept(context, key)) move(kept(context, key), cached(context, key)); trim(context, key) }

    /** Drops the least recently used cached records above the limit and returns the keys removed. */
    fun trim(context: Context, keep: String? = null): List<String> {
        val dirs = File(context.cacheDir, "music").listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith(".partial") }
            .sortedByDescending { it.lastModified() }
        var total = 0L
        val removed = mutableListOf<String>()
        for (dir in dirs) {
            total += dir.walk().filter { it.isFile }.sumOf { it.length() }
            if (total > cacheLimit && dir.name != keep) { dir.deleteRecursively(); removed += dir.name }
        }
        return removed
    }

    fun local(context: Context, release: Release): List<Track> {
        val dir = folder(context, release)
        dir.setLastModified(System.currentTimeMillis())
        val rows = JSONArray(File(dir, "tracks.json").readText())
        return (0 until rows.length()).map {
            val row = rows.getJSONArray(it)
            Track(row.getString(0), Uri.fromFile(File(dir, row.getString(1))))
        }.withCatalogueTitle(release)
    }

    // One video can contain an entire record. The media session sees a single item even with chapters.
    private fun List<Track>.withCatalogueTitle(release: Release): List<Track> =
        if (release.source == "youtube" && size == 1 && release.title.isNotBlank())
            listOf(single().copy(title = release.title))
        else this

    private fun request(context: Context, release: Release, streaming: Boolean = false): YoutubeDLRequest {
        YoutubeDL.init(context.applicationContext)
        val videos = release.embed.optJSONArray("videos")
        val urls = if (videos == null) listOf(release.url) else (0 until videos.length()).map {
            "https://www.youtube.com/watch?v=" + videos.getString(it)
        }
        return YoutubeDLRequest(urls).apply {
            addOption("-f", if (streaming) "bestaudio[protocol=https]/best[protocol=https][acodec!=none]" else "bestaudio[protocol=https]/bestaudio")
            addOption("--abort-on-error")
            addOption("--socket-timeout", "25")
            addOption("--no-warnings")
            // A watch URL may include a radio mix. Explicit playlist URLs and albums keep all tracks.
            if (Uri.parse(release.url).path == "/watch") addOption("--no-playlist")
        }
    }

    /** Watch URLs of a multi-video YouTube release, so playback can start before every video is resolved. */
    fun youtubeParts(context: Context, release: Release): List<String>? {
        if (release.source != "youtube") return null
        release.embed.optJSONArray("videos")?.let { v ->
            return (0 until v.length()).map { "https://www.youtube.com/watch?v=" + v.getString(it) }.takeIf { it.size > 1 }
        }
        if (Uri.parse(release.url).path != "/playlist") return null
        runCatching { Tube.playlist(release.url) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        YoutubeDL.init(context.applicationContext)
        val out = YoutubeDL.execute(YoutubeDLRequest(release.url).apply { addOption("--flat-playlist"); addOption("-j"); addOption("--no-warnings") }).out
        return out.lineSequence().filter { it.isNotBlank() }.map { "https://www.youtube.com/watch?v=" + JSONObject(it).getString("id") }.toList().takeIf { it.isNotEmpty() }
    }

    fun youtubeTrack(context: Context, release: Release, watch: String): Track =
        resolve(context, release.copy(url = watch, embed = JSONObject().put("type", "youtube"))).first()

    fun online(context: Context, release: Release, download: Boolean = false): List<Track> =
        resolve(context, release, download).withCatalogueTitle(release)

    private fun resolve(context: Context, release: Release, download: Boolean = false): List<Track> {
        if (release.source == "bandcamp") return bandcamp(release, download)
        if (release.source == "archive") {
            val files = release.embed.getJSONArray("files")
            val base = Uri.parse("https://archive.org/download/").buildUpon().appendPath(release.embed.getString("item"))
            return (0 until files.length()).map {
                val name = files.getString(it)
                val uri = base.build().buildUpon().also { b -> name.split('/').forEach { part -> b.appendPath(part) } }.build()
                Track(name.substringAfterLast('/').substringBeforeLast('.'), uri)
            }
        }
        val single = release.embed.optString("video").takeIf { it.isNotEmpty() }?.let { "https://www.youtube.com/watch?v=$it" }
            ?: release.url.takeIf { Uri.parse(it).path == "/watch" && release.embed.optJSONArray("videos") == null }
        if (single != null) runCatching { Tube.track(single) }.onSuccess { return listOf(it) }
            .onFailure { android.util.Log.w("Tube", "falling back to yt-dlp", it) }
        return YoutubeDL.execute(request(context, release, streaming = true).apply { addOption("-j"); addOption("--skip-download") }).out.lineSequence().filter { it.isNotBlank() }.map { line ->
            val track = JSONObject(line)
            val headers = track.optJSONObject("http_headers") ?: JSONObject()
            Track(track.getString("title"), Uri.parse(track.getString("url")), headers.keys().asSequence().associateWith { headers.getString(it) })
        }.toList().also { require(it.isNotEmpty()) { "No playable tracks found" } }
    }

    private fun bandcamp(release: Release, download: Boolean): List<Track> {
        val page = Jsoup.connect(release.url).timeout(30000).get()
        val album = page.selectFirst("[data-tralbum]") ?: error("Bandcamp did not return a release player")
        val tracks = JSONObject(album.attr("data-tralbum")).getJSONArray("trackinfo")
        // Bandcamp can expose only part of a release for streaming.
        return (0 until tracks.length()).mapNotNull { i ->
            val track = tracks.getJSONObject(i)
            val audio = track.optJSONObject("file")?.optString("mp3-128").orEmpty()
            if (audio.isBlank()) {
                check(!download) { "Bandcamp only offers part of this release" }
                return@mapNotNull null
            }
            Track(track.getString("title"), Uri.parse(URL(URL(release.url), audio).toString()))
        }.also { check(it.isNotEmpty()) { "Bandcamp returned an empty release" } }
    }

    class Cancelled : Exception("Cancelled")

    private fun saveDirect(context: Context, release: Release, stage: File, progress: (DownloadProgress) -> Unit, cancelled: () -> Boolean): JSONArray {
        val manifest = JSONArray()
        val tracks = online(context, release, download = true)
        tracks.forEachIndexed { i, track ->
            if (cancelled()) throw Cancelled()
            progress(DownloadProgress(i + 1, tracks.size, null))
            val extension = if (release.source == "archive") track.uri.lastPathSegment!!.substringAfterLast('.') else "mp3"
            val audio = File(stage, "track-$i.$extension")
            val connection = URL(track.uri.toString()).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 25000
                connection.readTimeout = 30000
                check(connection.responseCode in 200..299) { "Bandcamp returned HTTP ${connection.responseCode}" }
                check(connection.contentType?.startsWith("text/") != true) { "Bandcamp returned a page instead of audio" }
                val expected = connection.contentLengthLong
                connection.inputStream.use { input -> audio.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var bytes = 0L
                    var last = -1
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        bytes += n
                        if (expected > 0) {
                            val percent = (bytes * 100 / expected).toInt().coerceAtMost(99)
                            if (percent != last) progress(DownloadProgress(i + 1, tracks.size, percent))
                            last = percent
                        }
                    }
                } }
                check(audio.length() > 0 && (expected < 0 || expected == audio.length())) { "Incomplete audio download" }
                manifest.put(JSONArray(listOf(track.title, audio.name)))
                progress(DownloadProgress(i + 1, tracks.size, 100))
            } finally {
                connection.disconnect()
            }
        }
        return manifest
    }

    private fun saveYouTube(context: Context, release: Release, stage: File, progress: (DownloadProgress) -> Unit, cancelled: () -> Boolean): JSONArray {
        val req = request(context, release).apply {
            addOption("-o", File(stage, "%(autonumber)05d.%(ext)s").absolutePath)
            addOption("--write-info-json")
            addOption("--newline")
            addOption("--progress-template", "download:offline:%(progress.filename)s:%(info.playlist_count)s:%(progress._percent_str)s")
        }
        val count = release.embed.optJSONArray("videos")?.length()
            ?: if (Uri.parse(release.url).path == "/playlist") null else 1
        runCatching {
            YoutubeDL.execute(req, release.key) { _, _, line ->
                DownloadProgress.youtube(line, count)?.let(progress)
            }
        }.onFailure { if (cancelled()) throw Cancelled() else throw it }
        val files = stage.listFiles().orEmpty()
        val manifest = JSONArray()
        for (info in files.filter { it.name.endsWith(".info.json") }.sortedBy { it.name }) {
            val meta = JSONObject(info.readText())
            val audio = File(stage, info.name.removeSuffix(".info.json") + "." + meta.getString("ext"))
            check(audio.isFile && audio.length() > 0) { "Incomplete track" }
            manifest.put(JSONArray(listOf(meta.getString("title"), audio.name)))
            info.delete()
        }
        return manifest
    }

    fun cancel(release: Release) { runCatching { YoutubeDL.destroyProcessById(release.key) } }

    fun download(context: Context, release: Release, progress: (DownloadProgress) -> Unit = {}, cancelled: () -> Boolean) {
        if (cancelled()) throw Cancelled()
        if (keep(context, release.key)) return
        val dest = kept(context, release.key)
        dest.parentFile?.mkdirs()
        val stage = File(dest.parentFile, release.key + ".partial")
        stage.deleteRecursively()
        check(stage.mkdirs()) { "Could not create download folder" }
        try {
            val manifest = if (release.source != "youtube") saveDirect(context, release, stage, progress, cancelled)
                else saveYouTube(context, release, stage, progress, cancelled)
            if (cancelled()) throw Cancelled()
            check(manifest.length() > 0) { "No tracks downloaded" }
            File(stage, "tracks.json").writeText(manifest.toString())
            check(stage.renameTo(dest)) { "Could not save release" }
        } finally {
            stage.deleteRecursively()
        }
    }
}
