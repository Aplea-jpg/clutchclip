package com.example.ui

import android.graphics.Bitmap
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.AudioCaptureMode
import com.example.model.BufferStatus
import com.example.model.ClipDuration
import com.example.model.SavedClip
import com.example.model.VideoPreset
import com.example.ui.theme.MedalBg
import com.example.ui.theme.MedalBorder
import com.example.ui.theme.MedalGold
import com.example.ui.theme.MedalSurface
import com.example.ui.theme.MedalSurfaceElevated
import com.example.ui.theme.OnMedalGold
import com.example.ui.theme.ReadyGreen
import com.example.ui.theme.RecordRed
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.WarnAmber
import java.util.Locale

@Composable
fun DashboardScreen(
  uiState: DashboardUiState,
  onStartOverlay: () -> Unit,
  onStopOverlay: () -> Unit,
  onSaveClipNow: () -> Unit,
  onRequestOverlayPermission: () -> Unit,
  onRequestAudioPermission: () -> Unit,
  onRequestNotificationPermission: () -> Unit,
  onSelectDuration: (ClipDuration) -> Unit,
  onSelectPreset: (VideoPreset) -> Unit,
  onSelectAudioMode: (AudioCaptureMode) -> Unit,
  onRefreshClips: () -> Unit,
  onPlayClip: (SavedClip) -> Unit,
  onShareClip: (SavedClip) -> Unit,
  onRequestDeleteClip: (SavedClip) -> Unit,
  onConfirmDeleteClip: () -> Unit,
  onCancelDeleteClip: () -> Unit,
  onDismissPlayer: () -> Unit,
) {
  Scaffold(
    containerColor = MedalBg,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
  ) { innerPadding ->
    BoxWithConstraints(
      modifier =
        Modifier.fillMaxSize()
          .padding(innerPadding)
          .windowInsetsPadding(WindowInsets.statusBars),
      contentAlignment = Alignment.TopCenter,
    ) {
      val isWide = maxWidth >= 600.dp

      LazyColumn(
        modifier =
          Modifier.widthIn(max = 880.dp)
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.navigationBars),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
      ) {
        item {
          TopBarHeader(uiState = uiState)
        }

        item {
          RecorderControlPanel(
            uiState = uiState,
            onStartOverlay = onStartOverlay,
            onStopOverlay = onStopOverlay,
            onSaveClipNow = onSaveClipNow,
            onSelectDuration = onSelectDuration,
            onSelectPreset = onSelectPreset,
            onSelectAudioMode = onSelectAudioMode,
          )
        }

        if (!uiState.permissions.allEssentialGranted || !uiState.permissions.hasRecordAudio) {
          item {
            CompactPermissionsStrip(
              permissions = uiState.permissions,
              onRequestOverlay = onRequestOverlayPermission,
              onRequestAudio = onRequestAudioPermission,
              onRequestNotifications = onRequestNotificationPermission,
            )
          }
        }

        item {
          ClipsSectionHeader(
            clipCount = uiState.clips.size,
            onRefresh = onRefreshClips,
          )
        }

        if (uiState.clips.isEmpty()) {
          item {
            SimpleEmptyClipsState(durationSeconds = uiState.settings.duration.seconds)
          }
        } else if (isWide) {
          val rows = uiState.clips.chunked(2)
          items(rows.size) { rowIndex ->
            val pair = rows[rowIndex]
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              for (clip in pair) {
                Box(modifier = Modifier.weight(1f)) {
                  ClipItemCard(
                    clip = clip,
                    thumbnail = uiState.thumbnails[clip.id],
                    onPlay = { onPlayClip(clip) },
                    onShare = { onShareClip(clip) },
                    onDelete = { onRequestDeleteClip(clip) },
                  )
                }
              }
              if (pair.size == 1) {
                Spacer(modifier = Modifier.weight(1f))
              }
            }
          }
        } else {
          items(uiState.clips.size, key = { uiState.clips[it].id }) { index ->
            val clip = uiState.clips[index]
            ClipItemCard(
              clip = clip,
              thumbnail = uiState.thumbnails[clip.id],
              onPlay = { onPlayClip(clip) },
              onShare = { onShareClip(clip) },
              onDelete = { onRequestDeleteClip(clip) },
            )
          }
        }
      }
    }
  }

  uiState.activeClipForPlayback?.let { activeClip ->
    ClipPlayerDialog(
      clip = activeClip,
      onDismiss = onDismissPlayer,
      onShare = onShareClip,
      onDelete = onRequestDeleteClip,
    )
  }

  uiState.pendingDeleteClip?.let { clipToDelete ->
    AlertDialog(
      onDismissRequest = onCancelDeleteClip,
      containerColor = MedalSurface,
      title = { Text(text = stringResource(R.string.delete_dialog_title)) },
      text = { Text(text = stringResource(R.string.delete_dialog_body, clipToDelete.displayName)) },
      confirmButton = {
        TextButton(
          onClick = onConfirmDeleteClip,
          modifier = Modifier.testTag("confirm_delete_button"),
        ) {
          Text(text = stringResource(R.string.action_delete), color = RecordRed)
        }
      },
      dismissButton = {
        TextButton(onClick = onCancelDeleteClip) {
          Text(text = stringResource(R.string.action_cancel), color = TextSecondary)
        }
      },
    )
  }
}

@Composable
private fun TopBarHeader(uiState: DashboardUiState) {
  val isRunning = uiState.overlayState.isRunning
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Surface(
        shape = RoundedCornerShape(10.dp),
        color = MedalGold,
        modifier = Modifier.size(34.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.Videocam,
            contentDescription = null,
            tint = OnMedalGold,
            modifier = Modifier.size(20.dp),
          )
        }
      }
      Spacer(modifier = Modifier.width(10.dp))
      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.headlineMedium,
        color = TextPrimary,
      )
    }

    Surface(
      shape = RoundedCornerShape(999.dp),
      color = MedalSurface,
      border = BorderStroke(1.dp, MedalBorder),
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier =
            Modifier.size(7.dp)
              .clip(CircleShape)
              .background(
                when {
                  uiState.overlayState.status == BufferStatus.SAVING -> MedalGold
                  isRunning -> RecordRed
                  else -> TextSecondary
                }
              )
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text =
            when {
              uiState.overlayState.status == BufferStatus.SAVING -> "Saving…"
              isRunning -> "Live • ${uiState.overlayState.bufferedSeconds}s"
              else -> "Off"
            },
          style = MaterialTheme.typography.labelMedium,
          color = if (isRunning) TextPrimary else TextSecondary,
        )
      }
    }
  }
}

@Composable
private fun RecorderControlPanel(
  uiState: DashboardUiState,
  onStartOverlay: () -> Unit,
  onStopOverlay: () -> Unit,
  onSaveClipNow: () -> Unit,
  onSelectDuration: (ClipDuration) -> Unit,
  onSelectPreset: (VideoPreset) -> Unit,
  onSelectAudioMode: (AudioCaptureMode) -> Unit,
) {
  val isRunning = uiState.overlayState.isRunning

  Surface(
    shape = RoundedCornerShape(16.dp),
    color = MedalSurface,
    border = BorderStroke(1.dp, MedalBorder),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      // Primary Overlay Button(s)
      if (isRunning) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          OutlinedButton(
            onClick = onStopOverlay,
            modifier = Modifier.weight(1f).height(48.dp).testTag("toggle_overlay_button"),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MedalBorder),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
          ) {
            Icon(
              imageVector = Icons.Rounded.Stop,
              contentDescription = null,
              tint = RecordRed,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.action_stop_overlay))
          }
          Button(
            onClick = onSaveClipNow,
            modifier = Modifier.weight(1.2f).height(48.dp).testTag("save_clip_now_button"),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MedalGold, contentColor = OnMedalGold),
          ) {
            Icon(
              imageVector = Icons.Rounded.BookmarkAdd,
              contentDescription = null,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = stringResource(R.string.action_save_now))
          }
        }
      } else {
        Button(
          onClick = onStartOverlay,
          modifier = Modifier.fillMaxWidth().height(50.dp).testTag("toggle_overlay_button"),
          shape = RoundedCornerShape(10.dp),
          colors = ButtonDefaults.buttonColors(containerColor = MedalGold, contentColor = OnMedalGold),
        ) {
          Text(
            text = stringResource(R.string.action_start_overlay),
            style = MaterialTheme.typography.labelLarge,
          )
        }
      }

      HorizontalDivider(color = MedalBorder)

      // Clip Length Segmented Control
      SettingRow(label = "Clip Length") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (duration in ClipDuration.entries) {
            SegmentPill(
              text = duration.label,
              selected = uiState.settings.duration == duration,
              enabled = !isRunning,
              modifier = Modifier.weight(1f).testTag("duration_${duration.seconds}"),
              onClick = { onSelectDuration(duration) },
            )
          }
        }
      }

      // Resolution & FPS Segmented Control
      SettingRow(label = "Quality") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          for (preset in VideoPreset.entries) {
            SegmentPill(
              text = preset.label,
              selected = uiState.settings.preset == preset,
              enabled = !isRunning,
              modifier = Modifier.weight(1f).testTag("preset_${preset.name}"),
              onClick = { onSelectPreset(preset) },
            )
          }
        }
      }

      // Audio Mode Segmented Control
      SettingRow(label = "Audio") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
          val shortAudioLabels =
            mapOf(
              AudioCaptureMode.GAME_AND_MIC to "Game+Mic",
              AudioCaptureMode.GAME_ONLY to "Game",
              AudioCaptureMode.MIC_ONLY to "Mic",
              AudioCaptureMode.MUTED to "Mute",
            )
          for (mode in AudioCaptureMode.entries) {
            SegmentPill(
              text = shortAudioLabels[mode] ?: mode.label,
              selected = uiState.settings.audioMode == mode,
              enabled = !isRunning,
              modifier = Modifier.weight(1f).testTag("audio_mode_${mode.name}"),
              onClick = { onSelectAudioMode(mode) },
            )
          }
        }
      }

      if (isRunning) {
        Text(
          text = "Stop overlay to adjust recording settings",
          style = MaterialTheme.typography.bodyMedium,
          color = TextSecondary,
        )
      }
    }
  }
}

@Composable
private fun SettingRow(
  label: String,
  content: @Composable () -> Unit,
) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelMedium,
      color = TextSecondary,
    )
    content()
  }
}

@Composable
private fun SegmentPill(
  text: String,
  selected: Boolean,
  enabled: Boolean,
  modifier: Modifier = Modifier,
  onClick: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(8.dp),
    color = if (selected) MedalSurfaceElevated else MedalBg,
    border = BorderStroke(1.dp, if (selected) MedalGold else MedalBorder),
    modifier =
      modifier
        .height(48.dp)
        .clip(RoundedCornerShape(8.dp))
        .clickable(enabled = enabled, onClick = onClick),
  ) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 6.dp)) {
      Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = if (selected) MedalGold else TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun CompactPermissionsStrip(
  permissions: PermissionStatus,
  onRequestOverlay: () -> Unit,
  onRequestAudio: () -> Unit,
  onRequestNotifications: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MedalSurface,
    border = BorderStroke(1.dp, MedalBorder),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Text(
        text = "Permissions Needed",
        style = MaterialTheme.typography.titleMedium,
        color = TextPrimary,
      )

      if (!permissions.canDrawOverlays) {
        CompactPermissionItem(
          title = stringResource(R.string.perm_overlay_title),
          testTag = "grant_overlay_button",
          onGrant = onRequestOverlay,
        )
      }
      if (!permissions.hasPostNotifications) {
        CompactPermissionItem(
          title = stringResource(R.string.perm_notif_title),
          testTag = "grant_notification_button",
          onGrant = onRequestNotifications,
        )
      }
      if (!permissions.hasRecordAudio) {
        CompactPermissionItem(
          title = stringResource(R.string.perm_audio_title),
          testTag = "grant_audio_button",
          onGrant = onRequestAudio,
        )
      }
    }
  }
}

@Composable
private fun CompactPermissionItem(
  title: String,
  testTag: String,
  onGrant: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
      Box(
        modifier = Modifier.size(6.dp).clip(CircleShape).background(WarnAmber)
      )
      Spacer(modifier = Modifier.width(8.dp))
      Text(
        text = title,
        style = MaterialTheme.typography.bodyMedium,
        color = TextPrimary,
      )
    }
    TextButton(
      onClick = onGrant,
      modifier = Modifier.height(48.dp).testTag(testTag),
    ) {
      Text(text = stringResource(R.string.action_grant), color = MedalGold)
    }
  }
}

@Composable
private fun ClipsSectionHeader(
  clipCount: Int,
  onRefresh: () -> Unit,
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween,
  ) {
    Column {
      Text(
        text = "Your Clips ($clipCount)",
        style = MaterialTheme.typography.titleLarge,
        color = TextPrimary,
      )
      Text(
        text = stringResource(R.string.clips_folder_badge),
        style = MaterialTheme.typography.labelSmall,
        color = TextSecondary,
      )
    }

    IconButton(
      onClick = onRefresh,
      modifier = Modifier.testTag("refresh_clips_button"),
    ) {
      Icon(
        imageVector = Icons.Rounded.Refresh,
        contentDescription = "Refresh clips",
        tint = TextSecondary,
      )
    }
  }
}

@Composable
private fun SimpleEmptyClipsState(durationSeconds: Int) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MedalSurface,
    border = BorderStroke(1.dp, MedalBorder),
    modifier = Modifier.fillMaxWidth(),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Surface(
        shape = CircleShape,
        color = MedalSurfaceElevated,
        modifier = Modifier.size(48.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          Icon(
            imageVector = Icons.Rounded.Videocam,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(22.dp),
          )
        }
      }
      Text(
        text = stringResource(R.string.clips_empty_title),
        style = MaterialTheme.typography.titleMedium,
        color = TextPrimary,
      )
      Text(
        text = stringResource(R.string.clips_empty_body, durationSeconds),
        style = MaterialTheme.typography.bodyMedium,
        color = TextSecondary,
      )
    }
  }
}

@Composable
private fun ClipItemCard(
  clip: SavedClip,
  thumbnail: Bitmap?,
  onPlay: () -> Unit,
  onShare: () -> Unit,
  onDelete: () -> Unit,
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = MedalSurface,
    border = BorderStroke(1.dp, MedalBorder),
    modifier = Modifier.fillMaxWidth().testTag("clip_card_${clip.id}"),
  ) {
    Column {
      Box(
        modifier =
          Modifier.fillMaxWidth()
            .aspectRatio(16f / 9f)
            .background(Color.Black)
            .clickable(onClick = onPlay),
        contentAlignment = Alignment.Center,
      ) {
        if (thumbnail != null) {
          Image(
            bitmap = thumbnail.asImageBitmap(),
            contentDescription = clip.displayName,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
          )
        } else {
          Icon(
            imageVector = Icons.Rounded.Videocam,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(34.dp),
          )
        }

        Surface(
          shape = CircleShape,
          color = Color.Black.copy(alpha = 0.60f),
          modifier = Modifier.size(48.dp),
        ) {
          Box(contentAlignment = Alignment.Center) {
            Icon(
              imageVector = Icons.Rounded.PlayArrow,
              contentDescription = stringResource(R.string.cd_play_clip),
              tint = Color.White,
              modifier = Modifier.size(26.dp),
            )
          }
        }

        Surface(
          shape = RoundedCornerShape(6.dp),
          color = Color.Black.copy(alpha = 0.78f),
          modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        ) {
          Text(
            text = formatDuration(clip.durationMs),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
          )
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = clip.displayName,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
          val relTime =
            DateUtils.getRelativeTimeSpanString(
              clip.dateAddedSec * 1000L,
              System.currentTimeMillis(),
              DateUtils.MINUTE_IN_MILLIS,
            )
          Text(
            text = "${clip.resolution} • ${formatBytes(clip.sizeBytes)} • $relTime",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }

        IconButton(
          onClick = onShare,
          modifier = Modifier.testTag("share_clip_${clip.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.Share,
            contentDescription = stringResource(R.string.cd_share_clip),
            tint = TextSecondary,
          )
        }

        IconButton(
          onClick = onDelete,
          modifier = Modifier.testTag("delete_clip_${clip.id}"),
        ) {
          Icon(
            imageVector = Icons.Rounded.DeleteOutline,
            contentDescription = stringResource(R.string.cd_delete_clip),
            tint = TextSecondary,
          )
        }
      }
    }
  }
}

fun formatDuration(durationMs: Long): String {
  val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
  val mins = totalSec / 60L
  val secs = totalSec % 60L
  return String.format(Locale.US, "%d:%02d", mins, secs)
}

fun formatBytes(bytes: Long): String {
  if (bytes < 1024L) return "${bytes}B"
  val mb = bytes / (1024.0 * 1024.0)
  return String.format(Locale.US, "%.1f MB", mb)
}
