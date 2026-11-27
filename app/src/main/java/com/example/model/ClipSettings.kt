package com.example.model

enum class ClipDuration(
  val seconds: Int,
  val label: String,
) {
  SHORT_15(15, "15s"),
  MEDIUM_30(30, "30s"),
  LONG_60(60, "60s");

  companion object {
    fun fromSeconds(seconds: Int): ClipDuration =
      entries.firstOrNull { it.seconds == seconds } ?: MEDIUM_30
  }
}

enum class VideoPreset(
  val longSidePx: Int,
  val shortSidePx: Int,
  val fps: Int,
  val bitrateBps: Int,
  val label: String,
  val shortLabel: String,
  val detailLabel: String,
) {
  HD_720P_30(
    longSidePx = 1280,
    shortSidePx = 720,
    fps = 30,
    bitrateBps = 5_000_000,
    label = "720p • 30 FPS",
    shortLabel = "720p 30",
    detailLabel = "Balanced • 5 Mbps",
  ),
  FHD_1080P_60(
    longSidePx = 1920,
    shortSidePx = 1080,
    fps = 60,
    bitrateBps = 12_000_000,
    label = "1080p • 60 FPS",
    shortLabel = "1080p 60",
    detailLabel = "Esports • 12 Mbps",
  );

  companion object {
    fun fromName(name: String?): VideoPreset =
      entries.firstOrNull { it.name == name } ?: HD_720P_30
  }
}

enum class AudioCaptureMode(
  val label: String,
  val subtitle: String,
) {
  GAME_AND_MIC("Game + Mic", "Internal game audio + mic"),
  GAME_ONLY("Game Only", "Internal playback audio"),
  MIC_ONLY("Mic Only", "Voice commentary only"),
  MUTED("Video Only", "Silent screen capture");

  companion object {
    fun fromName(name: String?): AudioCaptureMode =
      entries.firstOrNull { it.name == name } ?: GAME_AND_MIC
  }
}

data class RecorderSettings(
  val duration: ClipDuration = ClipDuration.MEDIUM_30,
  val preset: VideoPreset = VideoPreset.HD_720P_30,
  val audioMode: AudioCaptureMode = AudioCaptureMode.GAME_AND_MIC,
) {
  /** Rough compressed rolling buffer footprint in megabytes for UI estimation. */
  val estimatedBufferMb: Int
    get() {
      val audioBps = if (audioMode == AudioCaptureMode.MUTED) 0 else 128_000
      val totalBytesPerSec = (preset.bitrateBps + audioBps) / 8.0
      return ((totalBytesPerSec * duration.seconds) / (1024.0 * 1024.0)).toInt().coerceAtLeast(1)
    }
}
