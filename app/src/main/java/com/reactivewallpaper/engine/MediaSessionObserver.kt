package com.reactivewallpaper.engine

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Observes active MediaSession updates via MediaSessionManager when the user has opted in
 * and granted NotificationListenerService access. Pushes metadata, artwork, app icon, and
 * 1Hz playback progress ticks only while the wallpaper is visible.
 */
class MediaSessionObserver(
    private val context: Context,
    private val onMediaChanged: (MediaState) -> Unit
) {
    companion object {
        private const val TAG = "MediaSessionObserver"
        private const val PROGRESS_TICK_MS = 1000L
        private const val MAX_ARTWORK_PX = 96
        private const val MAX_ICON_PX = 48
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sessionManager =
        context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    private val listenerComponent = ComponentName(context, NowPlayingNotificationListener::class.java)

    private var isStarted = false
    private var activeController: MediaController? = null
    private var currentState = MediaState()
    private var lastArtworkKey: String? = null
    private var cachedArtworkDataUrl: String? = null
    private var lastPackageName: String? = null
    private var cachedAppIconDataUrl: String? = null

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            bindBestController(controllers.orEmpty())
        }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            refreshFromController(activeController)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            refreshFromController(activeController)
        }

        override fun onSessionDestroyed() {
            refreshSessions()
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            if (!isStarted) return
            val controller = activeController
            if (controller != null && currentState.isPlaying) {
                val pos = computePositionMs(controller.playbackState)
                if (pos != currentState.positionMs) {
                    currentState = currentState.copy(positionMs = pos)
                    onMediaChanged(currentState)
                }
                mainHandler.postDelayed(this, PROGRESS_TICK_MS)
            }
        }
    }

    fun start() {
        if (isStarted) return
        if (!EngineSettingsStore.isNotificationListenerEnabled(context)) {
            emitEmptyIfNeeded()
            return
        }
        val manager = sessionManager ?: return
        isStarted = true
        try {
            manager.addOnActiveSessionsChangedListener(sessionsChangedListener, listenerComponent, mainHandler)
            refreshSessions()
        } catch (se: SecurityException) {
            Log.w(TAG, "Notification listener permission missing for MediaSessionManager", se)
            isStarted = false
            emitEmptyIfNeeded()
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        mainHandler.removeCallbacks(progressTicker)
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsChangedListener)
        } catch (_: Throwable) {}
        unbindController()
    }

    fun sendTransportControl(command: String) {
        val controller = activeController
        if (controller != null) {
            val controls = controller.transportControls
            when (command) {
                "prev" -> controls.skipToPrevious()
                "next" -> controls.skipToNext()
                "play_pause" -> {
                    if (isPlayingState(controller.playbackState)) {
                        controls.pause()
                    } else {
                        controls.play()
                    }
                }
            }
            return
        }
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return
        val keyCode = when (command) {
            "prev" -> android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "next" -> android.view.KeyEvent.KEYCODE_MEDIA_NEXT
            "play_pause" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun refreshSessions() {
        if (!isStarted) return
        try {
            val controllers = sessionManager?.getActiveSessions(listenerComponent).orEmpty()
            bindBestController(controllers)
        } catch (_: SecurityException) {
            stop()
        }
    }

    private fun bindBestController(controllers: List<MediaController>) {
        val best = controllers.firstOrNull { isPlayingState(it.playbackState) }
            ?: controllers.firstOrNull()

        if (best?.sessionToken == activeController?.sessionToken) {
            refreshFromController(best)
            return
        }

        unbindController()
        activeController = best
        best?.registerCallback(controllerCallback, mainHandler)
        refreshFromController(best)
    }

    private fun unbindController() {
        activeController?.let {
            try {
                it.unregisterCallback(controllerCallback)
            } catch (_: Throwable) {}
        }
        activeController = null
    }

    private fun refreshFromController(controller: MediaController?) {
        mainHandler.removeCallbacks(progressTicker)
        if (controller == null) {
            emitEmptyIfNeeded()
            return
        }

        val meta = controller.metadata
        val playback = controller.playbackState
        val pkg = controller.packageName ?: ""
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        val durationMs = max(0L, meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
        val positionMs = computePositionMs(playback)
        val isPlaying = isPlayingState(playback)

        val artworkKey = "$pkg|$title|$artist"
        if (artworkKey != lastArtworkKey) {
            lastArtworkKey = artworkKey
            val artBitmap = meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            cachedArtworkDataUrl = artBitmap?.let { encodeBitmapDataUrl(it, MAX_ARTWORK_PX, Bitmap.CompressFormat.JPEG, 78) }
        }

        if (pkg != lastPackageName) {
            lastPackageName = pkg
            cachedAppIconDataUrl = if (pkg.isNotEmpty()) loadAppIconDataUrl(pkg) else null
        }

        val lyrics = if (title.isNotEmpty()) {
            LyricsCache.loadForTrack(context, title, artist)
        } else {
            emptyList()
        }

        currentState = MediaState(
            isPlaying = isPlaying,
            title = title,
            artist = artist,
            packageName = pkg,
            positionMs = positionMs,
            durationMs = durationMs,
            artworkDataUrl = cachedArtworkDataUrl,
            appIconDataUrl = cachedAppIconDataUrl,
            lyrics = lyrics
        )
        onMediaChanged(currentState)

        if (isStarted && isPlaying) {
            mainHandler.postDelayed(progressTicker, PROGRESS_TICK_MS)
        }
    }

    private fun emitEmptyIfNeeded() {
        if (currentState != MediaState()) {
            currentState = MediaState()
            onMediaChanged(currentState)
        }
    }

    private fun isPlayingState(state: PlaybackState?): Boolean {
        return state?.state == PlaybackState.STATE_PLAYING
    }

    private fun computePositionMs(state: PlaybackState?): Long {
        if (state == null) return 0L
        val base = max(0L, state.position)
        if (state.state != PlaybackState.STATE_PLAYING) return base
        val elapsed = max(0L, SystemClock.elapsedRealtime() - state.lastPositionUpdateTime)
        return base + (elapsed * state.playbackSpeed).toLong()
    }

    private fun loadAppIconDataUrl(packageName: String): String? {
        return try {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val bitmap = drawableToBitmap(drawable, MAX_ICON_PX)
            encodeBitmapDataUrl(bitmap, MAX_ICON_PX, Bitmap.CompressFormat.PNG, 100)
        } catch (_: Throwable) {
            null
        }
    }

    private fun drawableToBitmap(drawable: Drawable, sizePx: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    private fun encodeBitmapDataUrl(
        source: Bitmap,
        maxDim: Int,
        format: Bitmap.CompressFormat,
        quality: Int
    ): String? {
        return try {
            val scale = minOf(maxDim.toFloat() / source.width, maxDim.toFloat() / source.height, 1f)
            val w = max(1, (source.width * scale).toInt())
            val h = max(1, (source.height * scale).toInt())
            val scaled = if (w != source.width || h != source.height) {
                Bitmap.createScaledBitmap(source, w, h, true)
            } else {
                source
            }
            val out = ByteArrayOutputStream()
            scaled.compress(format, quality, out)
            if (scaled !== source) {
                scaled.recycle()
            }
            val mime = if (format == Bitmap.CompressFormat.PNG) "image/png" else "image/jpeg"
            "data:$mime;base64,${Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)}"
        } catch (_: Throwable) {
            null
        }
    }
}
