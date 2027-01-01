package com.reactivewallpaper.engine

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Opt-in NotificationListenerService required by Android's MediaSessionManager
 * to observe active now-playing media sessions across apps (e.g., Spotify).
 * This service does not read or store notification text.
 */
class NowPlayingNotificationListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Intentionally no-op: only used as a MediaSessionManager listener token.
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Intentionally no-op.
    }
}
