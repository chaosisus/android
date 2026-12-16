package us.chaosis.music

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import java.util.concurrent.ConcurrentHashMap

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerService : MediaSessionService() {
    companion object { val headers = ConcurrentHashMap<String, Map<String,String>>() }
    private lateinit var session: MediaSession
    override fun onCreate() {
        super.onCreate()
        val data = ResolvingDataSource.Factory(DefaultDataSource.Factory(this)) { spec ->
            headers[spec.uri.toString()]?.let { spec.withAdditionalHeaders(it) } ?: spec
        }
        val player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(data)).build()
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        player.setWakeMode(C.WAKE_MODE_LOCAL)
        val open = PendingIntent.getActivity(this, 0, Intent(this, CatalogueActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        session.player.release()
        session.release()
        headers.clear()
        super.onDestroy()
    }
}
