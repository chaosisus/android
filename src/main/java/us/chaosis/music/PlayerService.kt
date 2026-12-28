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
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("native-catalogue", MODE_PRIVATE) }

    private fun checkpoint() {
        val player = session.player
        val item = player.currentMediaItem ?: return
        prefs.edit().putInt("index", item.playlistIndex ?: player.currentMediaItemIndex)
            .putLong("position", player.currentPosition).apply()
    }

    private val saveProgress = object : Runnable {
        override fun run() {
            checkpoint()
            handler.postDelayed(this, 3000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val data = ResolvingDataSource.Factory(DefaultDataSource.Factory(this)) { spec ->
            headers[spec.uri.toString()]?.let { spec.withAdditionalHeaders(it) } ?: spec
        }
        val player = ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(data)
            .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(7))).build()
        player.setAudioAttributes(AudioAttributes.DEFAULT, true)
        player.setHandleAudioBecomingNoisy(true)
        player.setWakeMode(C.WAKE_MODE_LOCAL)
        val open = PendingIntent.getActivity(this, 0, Intent(this, CatalogueActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onEvents(player: androidx.media3.common.Player, events: androidx.media3.common.Player.Events) {
                handler.removeCallbacks(saveProgress)
                checkpoint()
                if (player.isPlaying) handler.postDelayed(saveProgress, 3000)
            }
        })
    }
    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session
    override fun onDestroy() {
        handler.removeCallbacks(saveProgress)
        checkpoint()
        session.player.release()
        session.release()
        headers.clear()
        super.onDestroy()
    }
}

// A playlist can be partially resolved, so its queue indices can change.
val androidx.media3.common.MediaItem.playlistIndex: Int?
    get() = mediaMetadata.extras?.getInt("playlistIndex", -1)?.takeIf { it >= 0 }
