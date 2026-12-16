package us.chaosis.music

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.TimeUnit

object Tube {
    private const val agent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()

    init {
        NewPipe.init(object : Downloader() {
            override fun execute(request: Request): Response {
                val body = request.dataToSend()?.toRequestBody()
                val builder = okhttp3.Request.Builder().url(request.url()).method(request.httpMethod(), body).header("User-Agent", agent)
                request.headers().forEach { (name, values) -> builder.removeHeader(name); values.forEach { builder.addHeader(name, it) } }
                client.newCall(builder.build()).execute().use { r ->
                    if (r.code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
                    return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
                }
            }
        })
    }

    fun track(watch: String): Track {
        val info = StreamInfo.getInfo(ServiceList.YouTube, watch)
        val audio = info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.content.isNotEmpty() }
            .maxByOrNull { it.averageBitrate } ?: error("No progressive audio stream")
        return Track(info.name, Uri.parse(audio.content), mapOf("User-Agent" to agent))
    }

    fun playlist(url: String): List<String> {
        val service = ServiceList.YouTube
        val info = PlaylistInfo.getInfo(service, url)
        val urls = info.relatedItems.map { it.url }.toMutableList()
        var page = info.nextPage
        while (page != null && urls.size < 200) {
            val more = PlaylistInfo.getMoreItems(service, url, page)
            urls += more.items.map { it.url }; page = more.nextPage
        }
        return urls
    }
}
