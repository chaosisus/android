package us.chaosis.music

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

object Catalogue {
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private fun copy(context: Context) = File(context.filesDir, "app.json")
    private fun etag(context: Context) = File(context.filesDir, "app.json.etag")

    private fun parse(text: String): List<Band> {
        val rows = org.json.JSONArray(text)
        require(rows.length() > 0)
        return (0 until rows.length()).map { Band(rows.getJSONObject(it)) }
    }

    fun initial(context: Context): List<Band> {
        val file = copy(context)
        if (file.isFile) {
            runCatching { parse(file.readText()) }.onSuccess { return it }
            file.delete()
            etag(context).delete()
        }
        return context.assets.open("app.json").bufferedReader().use { parse(it.readText()) }
    }

    fun refresh(context: Context, url: String = context.getString(R.string.catalogue_url)): List<Band>? = runCatching {
        if (url.isBlank()) return null
        val request = Request.Builder().url(url).apply {
            if (copy(context).isFile) etag(context).takeIf { it.isFile }?.readText()?.let { header("If-None-Match", it) }
        }.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 304 || !response.isSuccessful) return null
            val body = response.body ?: return null
            require(!body.source().request(16L * 1024 * 1024 + 1))
            val text = body.string()
            val bands = parse(text)
            File(context.filesDir, "app.json.tmp").apply { writeText(text); check(renameTo(copy(context))) }
            response.header("ETag")?.let { etag(context).writeText(it) } ?: etag(context).delete()
            bands
        }
    }.getOrNull()
}
