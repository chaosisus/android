package us.chaosis.music

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

object Catalogue {
    private fun feed(context: Context) = JsonFeed(context.filesDir, "app.json") { readFeed(context, it) }

    private fun parse(text: String): List<Band> {
        val rows = org.json.JSONArray(text)
        require(rows.length() > 0)
        return (0 until rows.length()).map { Band(rows.getJSONObject(it)) }
    }

    // A previous app version may have cached a feed from before release dates were included.
    private fun readFeed(context: Context, text: String): List<Band> {
        val bands = parse(text)
        if (bands.any { b -> b.records.any { it.has("release_date") } }) return bands
        val records = bands.flatMap { it.records }.filter { it.label("key").isNotBlank() }
        if (records.isEmpty()) return bands
        val dates = bundled(context).flatMap { it.records }.filter { it.has("release_date") }
            .associate { it.label("key") to it.label("release_date") }
        records.forEach { record ->
            dates[record.label("key")]?.let { record.put("release_date", it) }
        }
        return bands
    }

    private fun bundled(context: Context) =
        context.assets.open("app.json").bufferedReader().use { parse(it.readText()) }

    fun initial(context: Context): List<Band> = feed(context).cached() ?: bundled(context)

    fun refresh(context: Context, url: String = context.getString(R.string.catalogue_url)): List<Band>? {
        if (url.isBlank()) return null
        return runCatching { feed(context).refresh(url) }.getOrNull()
    }
}

internal class JsonFeed<T : Any>(dir: File, name: String, private val parse: (String) -> T) {
    private val copy = File(dir, name)
    private val tag = File(dir, "$name.etag")

    fun cached(): T? {
        if (!copy.isFile) return null
        return runCatching { parse(copy.readText()) }.getOrElse {
            copy.delete()
            tag.delete()
            null
        }
    }

    // A null result means the cached copy is current. Errors leave it available offline.
    fun refresh(url: String): T? {
        val request = Request.Builder().url(url).apply {
            if (copy.isFile && tag.isFile) header("If-None-Match", tag.readText())
        }.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 304 && copy.isFile) return null
            check(response.code == 200)
            val body = checkNotNull(response.body)
            require(!body.source().request(16L * 1024 * 1024 + 1))
            val text = body.string()
            val value = parse(text)
            val temp = File(copy.parentFile, "${copy.name}.tmp")
            temp.writeText(text)
            tag.delete()
            check(temp.renameTo(copy))
            response.header("ETag")?.let { tag.writeText(it) }
            return value
        }
    }

    companion object {
        private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS).build()
    }
}
