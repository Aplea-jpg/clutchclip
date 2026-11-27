package com.example

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.AudioCaptureMode
import com.example.service.OverlayService
import com.example.ui.DashboardScreen
import com.example.ui.MainViewModel
import com.example.ui.theme.ClutchClipTheme

class MainActivity : ComponentActivity() {

  private val viewModel: MainViewModel by viewModels()

  private var pendingStartAfterPermission = false

  private val overlayPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
      viewModel.refreshPermissions()
      if (Settings.canDrawOverlays(this) && pendingStartAfterPermission) {
        continueStartFlow()
      } else {
        pendingStartAfterPermission = false
      }
    }

  private val notificationPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      viewModel.refreshPermissions()
      if (granted && pendingStartAfterPermission) {
        continueStartFlow()
      } else {
        pendingStartAfterPermission = false
      }
    }

  private val audioPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) {
      viewModel.refreshPermissions()
      if (pendingStartAfterPermission) {
        pendingStartAfterPermission = false
        launchMediaProjectionPrompt()
      }
    }

  private val screenCaptureLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      if (result.resultCode == Activity.RESULT_OK && result.data != null) {
        startOverlayForegroundService(result.resultCode, result.data!!)
      } else {
        Toast.makeText(this, "Screen capture permission is required to buffer gameplay", Toast.LENGTH_SHORT)
          .show()
      }
    }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge(
      statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
      navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
    )

    setContent {
      ClutchClipTheme {
        val uiState by viewModel.uiState.collectAsStateWithLifecycle()
        val lifecycleOwner = LocalLifecycleOwner.current

        DisposableEffect(lifecycleOwner) {
          val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
              viewModel.refreshPermissions()
              viewModel.refreshClips()
            }
          }
          lifecycleOwner.lifecycle.addObserver(observer)
          onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        DashboardScreen(
          uiState = uiState,
          onStartOverlay = {
            pendingStartAfterPermission = true
            continueStartFlow()
          },
          onStopOverlay = { stopOverlayService() },
          onSaveClipNow = { triggerImmediateSave() },
          onRequestOverlayPermission = { openOverlaySettings() },
          onRequestAudioPermission = {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
          },
          onRequestNotificationPermission = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
          },
          onSelectDuration = viewModel::setClipDuration,
          onSelectPreset = viewModel::setVideoPreset,
          onSelectAudioMode = viewModel::setAudioMode,
          onRefreshClips = viewModel::refreshClips,
          onPlayClip = viewModel::openPlayer,
          onShareClip = { clip -> startActivity(viewModel.createShareIntent(clip)) },
          onRequestDeleteClip = viewModel::requestDelete,
          onConfirmDeleteClip = viewModel::confirmDelete,
          onCancelDeleteClip = viewModel::cancelDelete,
          onDismissPlayer = viewModel::closePlayer,
        )
      }
    }
  }

  private fun continueStartFlow() {
    val perms = viewModel.uiState.value.permissions
    val audioMode = viewModel.uiState.value.settings.audioMode

    if (!perms.canDrawOverlays) {
      openOverlaySettings()
      return
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !perms.hasPostNotifications) {
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      return
    }

    if (audioMode != AudioCaptureMode.MUTED && !perms.hasRecordAudio) {
      audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
      return
    }

    pendingStartAfterPermission = false
    launchMediaProjectionPrompt()
  }

  private fun openOverlaySettings() {
    val intent =
      Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:$packageName"),
      )
    overlayPermissionLauncher.launch(intent)
  }

  private fun launchMediaProjectionPrompt() {
    val projectionMgr = getSystemService(MediaProjectionManager::class.java)
    screenCaptureLauncher.launch(projectionMgr.createScreenCaptureIntent())
  }

  private fun startOverlayForegroundService(resultCode: Int, data: Intent) {
    val settings = viewModel.uiState.value.settings
    val serviceIntent =
      Intent(this, OverlayService::class.java).apply {
        action = OverlayService.ACTION_START
        putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
        putExtra(OverlayService.EXTRA_RESULT_DATA, data)
        putExtra(OverlayService.EXTRA_DURATION_SEC, settings.duration.seconds)
        putExtra(OverlayService.EXTRA_PRESET_NAME, settings.preset.name)
        putExtra(OverlayService.EXTRA_AUDIO_MODE, settings.audioMode.name)
      }
    ContextCompat.startForegroundService(this, serviceIntent)
  }

  private fun triggerImmediateSave() {
    val intent = Intent(this, OverlayService::class.java).apply { action = OverlayService.ACTION_SAVE_CLIP }
    startService(intent)
  }

  private fun stopOverlayService() {
    val intent = Intent(this, OverlayService::class.java).apply { action = OverlayService.ACTION_STOP }
    startService(intent)
  }
}
