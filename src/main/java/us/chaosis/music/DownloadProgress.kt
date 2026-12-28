package us.chaosis.music

// A track is one audio file. A single upload can contain several timestamped chapters.
data class DownloadProgress(val track: Int, val total: Int?, val percent: Int?) {
    val albumFraction: Float? get() = total?.let { ((track - 1 + (percent ?: 0) / 100f) / it).coerceIn(0f, 1f) }
    val label: String get() = buildString {
        append(if (total == 1) "Downloading" else "Track $track")
        if (total != null && total > 1) append(" of $total")
        if (percent != null) append(" · $percent%")
    }

    companion object {
        private val pattern = Regex("""offline:(?:.*/)?(\d+)\.[^:]+:([^:]+):\s*([\d.]+)%""")
        fun youtube(line: String, count: Int?): DownloadProgress? {
            val (number, size, percent) = pattern.find(line)?.destructured ?: return null
            val track = number.toIntOrNull()?.takeIf { it > 0 } ?: return null
            val total = (count ?: size.toIntOrNull())?.takeIf { it >= track }
            return DownloadProgress(track, total, percent.toDoubleOrNull()?.toInt()?.coerceIn(0, 100))
        }
    }
}

internal fun downloadLabel(app: CatalogueActivity, key: String): String? =
    when (app.downloads[key]) {
        null -> null
        "Saved" -> "Downloaded"
        "Saving" -> DownloadService.progress[key]?.label ?: "Queued"
        else -> "Download failed"
    }
