package us.chaosis.music

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import org.json.JSONArray
import java.util.concurrent.Executors

class DownloadService : Service() {
    companion object {
        // Each request has its own token so re-bookmarking cannot revive a cancelled download.
        private val requests = java.util.concurrent.ConcurrentHashMap<String, Any>()
        fun saving(key: String) = requests.containsKey(key)
        fun cancel(release: Release) {
            if (requests.remove(release.key) != null) Library.cancel(release)
        }
    }
    private val pins = Executors.newSingleThreadExecutor()
    private var running = 0
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("downloads", MODE_PRIVATE) }
    override fun onBind(intent: Intent): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
    }
    private fun notification(text: String) = Notification.Builder(this, "downloads")
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle("Saving offline").setContentText(text).build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val raw = intent?.getStringExtra("release") ?: return START_NOT_STICKY
        val release = Release.read(JSONArray(raw))
        val key = release.key
        val token = Any()
        if (requests.putIfAbsent(key, token) != null) return START_NOT_STICKY
        startForeground(2, notification(release.title))
        prefs.edit().putString(key, "Saving").apply()
        running++
        pins.execute {
            val error = runCatching { Library.download(this, release) { requests[key] !== token } }.exceptionOrNull()
            main.post {
                if (requests.remove(key, token)) {
                    val status = error?.let { "Download failed: " + it.localizedMessage?.takeLast(350) } ?: "Saved"
                    prefs.edit().putString(key, status).apply()
                }
                if (--running == 0) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() { pins.shutdown(); super.onDestroy() }
}
