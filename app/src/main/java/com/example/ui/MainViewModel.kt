package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.ClipRepository
import com.example.data.SettingsRepository
import com.example.model.AudioCaptureMode
import com.example.model.ClipDuration
import com.example.model.OverlayStateHolder
import com.example.model.OverlayUiState
import com.example.model.RecorderSettings
import com.example.model.SavedClip
import com.example.model.VideoPreset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class PermissionStatus(
  val canDrawOverlays: Boolean = false,
  val hasRecordAudio: Boolean = false,
  val hasPostNotifications: Boolean = true,
) {
  val allEssentialGranted: Boolean
    get() = canDrawOverlays && hasPostNotifications
}

data class DashboardUiState(
  val settings: RecorderSettings = RecorderSettings(),
  val overlayState: OverlayUiState = OverlayUiState(),
  val permissions: PermissionStatus = PermissionStatus(),
  val clips: List<SavedClip> = emptyList(),
  val thumbnails: Map<Long, Bitmap?> = emptyMap(),
  val isLoadingClips: Boolean = false,
  val activeClipForPlayback: SavedClip? = null,
  val pendingDeleteClip: SavedClip? = null,
)

class MainViewModel(application: Application) : AndroidViewModel(application) {

  private val settingsRepo = SettingsRepository(application)
  private val clipRepo = ClipRepository(application)

  private val permissionsFlow = MutableStateFlow(readPermissions())
  private val clipsFlow = MutableStateFlow<List<SavedClip>>(emptyList())
  private val thumbnailsFlow = MutableStateFlow<Map<Long, Bitmap?>>(emptyMap())
  private val loadingFlow = MutableStateFlow(false)
  private val playbackClipFlow = MutableStateFlow<SavedClip?>(null)
  private val deleteDialogClipFlow = MutableStateFlow<SavedClip?>(null)

  private val internalStateFlow =
    combine(
      permissionsFlow,
      clipsFlow,
      thumbnailsFlow,
      loadingFlow,
      playbackClipFlow,
    ) { perms, clips, thumbs, loading, playback ->
      Triple(perms, clips to thumbs, loading to playback)
    }

  val uiState: StateFlow<DashboardUiState> =
    combine(
      settingsRepo.settingsFlow,
      OverlayStateHolder.state,
      internalStateFlow,
      deleteDialogClipFlow,
    ) { settings, overlay, internal, deleteDialogClip ->
      DashboardUiState(
        settings = settings,
        overlayState = overlay,
        permissions = internal.first,
        clips = internal.second.first,
        thumbnails = internal.second.second,
        isLoadingClips = internal.third.first,
        activeClipForPlayback = internal.third.second,
        pendingDeleteClip = deleteDialogClip,
      )
    }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(permissions = readPermissions()),
      )

  init {
    refreshClips()
    // Automatically refresh clip library whenever OverlayService saves a new highlight
    viewModelScope.launch {
      OverlayStateHolder.state
        .map { it.clipSaveCount }
        .distinctUntilChanged()
        .collect { count ->
          if (count > 0) refreshClips()
        }
    }
  }

  fun refreshPermissions() {
    permissionsFlow.value = readPermissions()
  }

  private fun readPermissions(): PermissionStatus {
    val ctx = getApplication<Application>()
    val canOverlay = Settings.canDrawOverlays(ctx)
    val hasAudio =
      ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    val hasNotif =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      } else {
        true
      }
    return PermissionStatus(
      canDrawOverlays = canOverlay,
      hasRecordAudio = hasAudio,
      hasPostNotifications = hasNotif,
    )
  }

  fun setClipDuration(duration: ClipDuration) {
    viewModelScope.launch { settingsRepo.setDuration(duration) }
  }

  fun setVideoPreset(preset: VideoPreset) {
    viewModelScope.launch { settingsRepo.setVideoPreset(preset) }
  }

  fun setAudioMode(mode: AudioCaptureMode) {
    viewModelScope.launch { settingsRepo.setAudioMode(mode) }
  }

  fun refreshClips() {
    viewModelScope.launch {
      loadingFlow.value = true
      val loaded = clipRepo.loadClips()
      clipsFlow.value = loaded
      loadingFlow.value = false

      // Populate missing thumbnails lazily in background
      val currentThumbs = thumbnailsFlow.value
      for (clip in loaded) {
        if (!currentThumbs.containsKey(clip.id)) {
          launch {
            val bmp = clipRepo.loadThumbnail(clip)
            thumbnailsFlow.update { it + (clip.id to bmp) }
          }
        }
      }
    }
  }

  fun openPlayer(clip: SavedClip) {
    playbackClipFlow.value = clip
  }

  fun closePlayer() {
    playbackClipFlow.value = null
  }

  fun requestDelete(clip: SavedClip) {
    deleteDialogClipFlow.value = clip
  }

  fun cancelDelete() {
    deleteDialogClipFlow.value = null
  }

  fun confirmDelete() {
    val target = deleteDialogClipFlow.value ?: return
    deleteDialogClipFlow.value = null
    viewModelScope.launch {
      if (clipRepo.deleteClip(target)) {
        if (playbackClipFlow.value?.id == target.id) {
          playbackClipFlow.value = null
        }
        refreshClips()
      }
    }
  }

  fun createShareIntent(clip: SavedClip): Intent = clipRepo.createShareIntent(clip)
}
