package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioCaptureMode
import com.example.model.ClipDuration
import com.example.model.RecorderSettings
import com.example.model.VideoPreset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.recorderDataStore: DataStore<Preferences> by
  preferencesDataStore(name = "clutch_clip_settings")

class SettingsRepository(private val context: Context) {

  private object Keys {
    val DURATION_SECONDS = intPreferencesKey("duration_seconds")
    val VIDEO_PRESET = stringPreferencesKey("video_preset")
    val AUDIO_MODE = stringPreferencesKey("audio_mode")
  }

  val settingsFlow: Flow<RecorderSettings> =
    context.recorderDataStore.data.map { prefs ->
      RecorderSettings(
        duration = ClipDuration.fromSeconds(prefs[Keys.DURATION_SECONDS] ?: 30),
        preset = VideoPreset.fromName(prefs[Keys.VIDEO_PRESET]),
        audioMode = AudioCaptureMode.fromName(prefs[Keys.AUDIO_MODE]),
      )
    }

  suspend fun setDuration(duration: ClipDuration) {
    context.recorderDataStore.edit { prefs -> prefs[Keys.DURATION_SECONDS] = duration.seconds }
  }

  suspend fun setVideoPreset(preset: VideoPreset) {
    context.recorderDataStore.edit { prefs -> prefs[Keys.VIDEO_PRESET] = preset.name }
  }

  suspend fun setAudioMode(mode: AudioCaptureMode) {
    context.recorderDataStore.edit { prefs -> prefs[Keys.AUDIO_MODE] = mode.name }
  }
}
