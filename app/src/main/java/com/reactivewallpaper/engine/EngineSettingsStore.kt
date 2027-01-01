package com.reactivewallpaper.engine

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

class EngineSettingsStore(context: Context) {

    companion object {
        private const val PREFS_NAME = "reactive_engine_settings"
        private const val KEY_MEDIA_METADATA_ENABLED = "media_metadata_enabled"
        private const val KEY_MIC_REACTIVITY_ENABLED = "mic_reactivity_enabled"

        fun isNotificationListenerEnabled(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val expected = ComponentName(context, NowPlayingNotificationListener::class.java)
            return flat.split(":").any { token ->
                ComponentName.unflattenFromString(token) == expected
            }
        }
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isMediaMetadataEnabled(): Boolean = prefs.getBoolean(KEY_MEDIA_METADATA_ENABLED, false)

    fun setMediaMetadataEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MEDIA_METADATA_ENABLED, enabled).apply()
    }

    fun isMicReactivityEnabled(): Boolean = prefs.getBoolean(KEY_MIC_REACTIVITY_ENABLED, false)

    fun setMicReactivityEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MIC_REACTIVITY_ENABLED, enabled).apply()
    }
}
