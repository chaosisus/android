package us.chaosis.music

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Local Bandcamp-style pages and PCM audio exercise the real parser, services and decoder. */
class Fixture : Dispatcher() {
    val server = MockWebServer().apply {
        dispatcher = this@Fixture
        start()
    }
    @Volatile var fail = false
    @Volatile var holdLastTrack: java.util.concurrent.CountDownLatch? = null
    val catalogue = JSONArray()

    init {
        fun band(name: String, city: String, year: Int, vararg titles: String) {
            val releases = titles.map { title ->
                val listen = JSONObject().put("url", server.url("/$title").toString())
                    .put("embed", JSONObject().put("type", "bandcamp"))
                JSONObject().put("title", title).put("key", title).put("type", "lp")
                    .put("listen", listen).put("year", year)
            }
            catalogue.put(JSONObject().put("slug", name).put("name", name).put("city", city)
                .put("country", "Japan").put("formed", year).put("releases", JSONArray(releases)))
        }
        band("Alpha", "Tokyo", 2001, "First", "Second")
        band("Beta", "Osaka", 2002, "Third")
        band("Empty", "Tokyo", 2003)
        band("Gamma", "Tokyo", 2008, "Fourth")
        band("Delta", "Kyoto", 1990, "Fifth")
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl!!.encodedPath.removePrefix("/")
        if (fail) return MockResponse().setResponseCode(503)
        if (path == "Last.wav") holdLastTrack?.await(15, TimeUnit.SECONDS)
        if (path.endsWith(".wav")) {
            val size = 8000 * 2 * 15
            val wav = Buffer().writeUtf8("RIFF").writeIntLe(size + 36).writeUtf8("WAVEfmt ")
                .writeIntLe(16).writeShortLe(1).writeShortLe(1).writeIntLe(8000).writeIntLe(16000)
                .writeShortLe(2).writeShortLe(16).writeUtf8("data").writeIntLe(size).write(ByteArray(size))
            return MockResponse().setHeader("Content-Type", "audio/wav").setBody(wav)
        }
        val tracks = JSONArray()
        fun track(title: String) {
            tracks.put(JSONObject().put("title", title).put("file", JSONObject().put("mp3-128", "/$title.wav")))
        }
        track(path)
        if (path == "Partial") tracks.put(JSONObject().put("title", "Unavailable"))
        if (path == "Multi") track("Last")
        if (path == "Shuffle") repeat(5) { track("Song$it") }
        val data = JSONObject().put("trackinfo", tracks)
        return MockResponse().setHeader("Content-Type", "text/html")
            .setBody("<div data-tralbum='$data'></div>")
            .apply { if (path == "Slow") setBodyDelay(1, TimeUnit.SECONDS) }
    }
}
