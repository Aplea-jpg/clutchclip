package com.example.recorder

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.FileProvider
import com.example.model.AudioCaptureMode
import com.example.model.RecorderSettings
import com.example.model.VideoPreset
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Continuous rolling screen + audio buffer powered by MediaProjection, VirtualDisplay,
 * MediaCodec (H.264/AVC + AAC-LC), and MediaMuxer.
 *
 * How zero-frame-drop circular buffering works:
 * 1. A single persistent H.264 encoder (with KEY_I_FRAME_INTERVAL = 1s) receives frames from
 *    VirtualDisplay without ever stopping or resetting between segments.
 * 2. Every ~2 seconds, on arrival of an IDR keyframe (BUFFER_FLAG_KEY_FRAME), the active
 *    in-memory GOP packet list is sealed to a temporary chunk file in `cacheDir/clip_buffer/`
 *    and a new chunk begins cleanly on that keyframe.
 * 3. Chunks older than `settings.duration` seconds are pruned immediately, keeping heap usage
 *    under ~4 MB regardless of whether the buffer is 15s, 30s, or 60s.
 * 4. Tapping "Save Clip" snapshots the sealed chunk files + current active GOP packets under a
 *    microsecond lock and muxes them with MediaMuxer on Dispatchers.IO while the live encoders
 *    keep recording uninterrupted.
 */
class ScreenBufferManager(
  private val context: Context,
  private val mediaProjection: MediaProjection,
  private val settings: RecorderSettings,
  private val hasRecordAudioPermission: Boolean,
  private val onBufferSecondsChanged: (Int) -> Unit,
  private val onProjectionStopped: () -> Unit,
) {
  companion object {
    private const val TAG = "ScreenBufferManager"
    private const val VIDEO_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val AUDIO_MIME = MediaFormat.MIMETYPE_AUDIO_AAC
    private const val SAMPLE_RATE = 48_000
    private const val CHANNEL_COUNT = 2
    private const val AUDIO_BITRATE = 128_000
    private const val KEYFRAME_INTERVAL_SEC = 1
    private const val CHUNK_TARGET_DURATION_US = 2_000_000L
    private const val TRACK_VIDEO: Byte = 0
    private const val TRACK_AUDIO: Byte = 1
  }

  data class EncodedPacket(
    val track: Byte,
    val data: ByteArray,
    val ptsUs: Long,
    val flags: Int,
  )

  data class SavedClipResult(
    val uri: Uri,
    val displayName: String,
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val isRunning = AtomicBoolean(false)
  private val chunkIdSeq = AtomicLong(0L)
  private val chunkIndex = RollingChunkIndex()

  private val cacheBufferDir = File(context.cacheDir, "clip_buffer").apply { mkdirs() }

  // Active GOP packet accumulator (only holds up to ~2s of encoded packets before sealing to disk)
  private val activeLock = Any()
  private var activePackets = mutableListOf<EncodedPacket>()
  private var activeStartPtsUs = -1L
  private var latestVideoPtsUs = -1L
  private var latestAnyPtsUs = -1L

  @Volatile private var videoFormat: MediaFormat? = null
  @Volatile private var audioFormat: MediaFormat? = null

  private var videoEncoder: MediaCodec? = null
  private var inputSurface: Surface? = null
  private var virtualDisplay: VirtualDisplay? = null

  private var audioEncoder: MediaCodec? = null
  private var gameAudioRecord: AudioRecord? = null
  private var micAudioRecord: AudioRecord? = null

  private val projectionCallback =
    object : MediaProjection.Callback() {
      override fun onStop() {
        Log.i(TAG, "MediaProjection stopped externally")
        stop()
        onProjectionStopped()
      }
    }

  fun start() {
    if (!isRunning.compareAndSet(false, true)) return

    // Clean any leftover temp buffer chunks from a prior crash
    cacheBufferDir.listFiles()?.forEach { runCatching { it.delete() } }

    // Android 14+ requires registering MediaProjection.Callback before createVirtualDisplay()
    mediaProjection.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

    val (encWidth, encHeight, densityDpi) = resolveCaptureGeometry(settings.preset)
    setupVideoEncoder(encWidth, encHeight, settings.preset)

    virtualDisplay =
      mediaProjection.createVirtualDisplay(
        "ClutchClipDisplay",
        encWidth,
        encHeight,
        densityDpi,
        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
        inputSurface,
        null,
        null,
      )

    setupAudioPipeline()

    scope.launch(Dispatchers.Default) { drainVideoLoop() }
    if (audioEncoder != null) {
      scope.launch(Dispatchers.IO) { pumpPcmToAudioEncoderLoop() }
      scope.launch(Dispatchers.Default) { drainAudioLoop() }
    }
  }

  private fun resolveCaptureGeometry(preset: VideoPreset): Triple<Int, Int, Int> {
    val wm = context.getSystemService(WindowManager::class.java)
    val bounds =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        wm.currentWindowMetrics.bounds
      } else {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(metrics)
        android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
      }

    val rawW = bounds.width().coerceAtLeast(720)
    val rawH = bounds.height().coerceAtLeast(720)
    val isLandscape = rawW >= rawH
    val aspect = rawW.toFloat() / rawH.toFloat()

    val targetW: Int
    val targetH: Int
    if (isLandscape) {
      targetH = preset.shortSidePx
      targetW = (targetH * aspect).toInt()
    } else {
      targetW = preset.shortSidePx
      targetH = (targetW / aspect).toInt()
    }

    // Align to 16px boundaries for broad hardware AVC encoder compatibility
    val alignedW = ((targetW + 8) / 16 * 16).coerceAtLeast(320)
    val alignedH = ((targetH + 8) / 16 * 16).coerceAtLeast(320)
    val densityDpi = context.resources.displayMetrics.densityDpi.coerceAtLeast(160)
    return Triple(alignedW, alignedH, densityDpi)
  }

  private fun setupVideoEncoder(width: Int, height: Int, preset: VideoPreset) {
    val format =
      MediaFormat.createVideoFormat(VIDEO_MIME, width, height).apply {
        setInteger(
          MediaFormat.KEY_COLOR_FORMAT,
          MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
        )
        setInteger(MediaFormat.KEY_BIT_RATE, preset.bitrateBps)
        setInteger(MediaFormat.KEY_FRAME_RATE, preset.fps)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_INTERVAL_SEC)
        setInteger(
          MediaFormat.KEY_BITRATE_MODE,
          MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR,
        )
      }

    val codec = MediaCodec.createEncoderByType(VIDEO_MIME)
    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    inputSurface = codec.createInputSurface()
    codec.start()
    videoEncoder = codec
  }

  @SuppressLint("MissingPermission")
  private fun setupAudioPipeline() {
    if (settings.audioMode == AudioCaptureMode.MUTED || !hasRecordAudioPermission) {
      return
    }

    val wantGame =
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        (settings.audioMode == AudioCaptureMode.GAME_AND_MIC ||
          settings.audioMode == AudioCaptureMode.GAME_ONLY)
    val wantMic =
      settings.audioMode == AudioCaptureMode.GAME_AND_MIC ||
        settings.audioMode == AudioCaptureMode.MIC_ONLY

    val minBufBytes =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_STEREO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
        .coerceAtLeast(4096) * 2

    if (wantGame && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      runCatching {
        val playbackConfig =
          AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        val record =
          AudioRecord.Builder()
            .setAudioFormat(
              AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            )
            .setBufferSizeInBytes(minBufBytes)
            .setAudioPlaybackCaptureConfig(playbackConfig)
            .build()

        if (record.state == AudioRecord.STATE_INITIALIZED) {
          record.startRecording()
          gameAudioRecord = record
        } else {
          record.release()
        }
      }
        .onFailure { Log.w(TAG, "AudioPlaybackCapture unavailable: ${it.message}") }
    }

    if (wantMic) {
      runCatching {
        val record =
          AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(
              AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            )
            .setBufferSizeInBytes(minBufBytes)
            .build()

        if (record.state == AudioRecord.STATE_INITIALIZED) {
          record.startRecording()
          micAudioRecord = record
        } else {
          record.release()
        }
      }
        .onFailure { Log.w(TAG, "Mic AudioRecord unavailable: ${it.message}") }
    }

    if (gameAudioRecord == null && micAudioRecord == null) return

    val aacFormat =
      MediaFormat.createAudioFormat(AUDIO_MIME, SAMPLE_RATE, CHANNEL_COUNT).apply {
        setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
        setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
      }

    runCatching {
      val codec = MediaCodec.createEncoderByType(AUDIO_MIME)
      codec.configure(aacFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      codec.start()
      audioEncoder = codec
    }
      .onFailure {
        Log.w(TAG, "AAC encoder init failed: ${it.message}")
        releaseAudioRecords()
      }
  }

  private fun pumpPcmToAudioEncoderLoop() {
    val codec = audioEncoder ?: return
    val gameRec = gameAudioRecord
    val micRec = micAudioRecord
    val frameBytes = 4096
    val gameBuf = ShortArray(frameBytes / 2)
    val micBuf = ShortArray(frameBytes / 2)
    val mixBytes = ByteArray(frameBytes)
    val startNano = System.nanoTime()

    while (isRunning.get()) {
      val gameRead = gameRec?.read(gameBuf, 0, gameBuf.size) ?: 0
      val micRead = micRec?.read(micBuf, 0, micBuf.size) ?: 0
      val sampleCount = maxOf(gameRead, micRead)
      if (sampleCount <= 0) continue

      for (i in 0 until sampleCount) {
        val g = if (i < gameRead) gameBuf[i].toInt() else 0
        val m = if (i < micRead) micBuf[i].toInt() else 0
        val mixed = (g + m).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        mixBytes[i * 2] = (mixed and 0xFF).toByte()
        mixBytes[i * 2 + 1] = ((mixed ushr 8) and 0xFF).toByte()
      }

      val inputIndex =
        runCatching { codec.dequeueInputBuffer(10_000L) }.getOrDefault(-1)
      if (inputIndex >= 0) {
        val inputBuffer = codec.getInputBuffer(inputIndex) ?: continue
        inputBuffer.clear()
        val byteLen = minOf(sampleCount * 2, inputBuffer.remaining())
        inputBuffer.put(mixBytes, 0, byteLen)
        val ptsUs = (System.nanoTime() - startNano) / 1_000L
        codec.queueInputBuffer(inputIndex, 0, byteLen, ptsUs, 0)
      }
    }
  }

  private fun drainVideoLoop() {
    val codec = videoEncoder ?: return
    val info = MediaCodec.BufferInfo()
    var lastReportedSec = -1

    while (isRunning.get()) {
      val index =
        try {
          codec.dequeueOutputBuffer(info, 15_000L)
        } catch (_: IllegalStateException) {
          break
        }

      when {
        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
          videoFormat = codec.outputFormat
        }
        index >= 0 -> {
          val outBuf = codec.getOutputBuffer(index)
          if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            val bytes = ByteArray(info.size)
            outBuf.get(bytes)

            val packet =
              EncodedPacket(
                track = TRACK_VIDEO,
                data = bytes,
                ptsUs = info.presentationTimeUs,
                flags = info.flags,
              )
            appendEncodedPacket(packet)

            val bufferedSec =
              chunkIndex.currentBufferedDurationSeconds(info.presentationTimeUs)
                .coerceAtMost(settings.duration.seconds)
            if (bufferedSec != lastReportedSec) {
              lastReportedSec = bufferedSec
              onBufferSecondsChanged(bufferedSec)
            }
          }
          runCatching { codec.releaseOutputBuffer(index, false) }
        }
      }
    }
  }

  private fun drainAudioLoop() {
    val codec = audioEncoder ?: return
    val info = MediaCodec.BufferInfo()

    while (isRunning.get()) {
      val index =
        try {
          codec.dequeueOutputBuffer(info, 15_000L)
        } catch (_: IllegalStateException) {
          break
        }

      when {
        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
          audioFormat = codec.outputFormat
        }
        index >= 0 -> {
          val outBuf = codec.getOutputBuffer(index)
          if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            outBuf.position(info.offset)
            outBuf.limit(info.offset + info.size)
            val bytes = ByteArray(info.size)
            outBuf.get(bytes)

            appendEncodedPacket(
              EncodedPacket(
                track = TRACK_AUDIO,
                data = bytes,
                ptsUs = info.presentationTimeUs,
                flags = info.flags,
              )
            )
          }
          runCatching { codec.releaseOutputBuffer(index, false) }
        }
      }
    }
  }

  private fun appendEncodedPacket(packet: EncodedPacket) {
    if (videoFormat == null) return

    var sealedPacketsToWrite: List<EncodedPacket>? = null
    var sealedStartUs = 0L
    var sealedEndUs = 0L

    synchronized(activeLock) {
      val isVideoKeyframe =
        packet.track == TRACK_VIDEO && (packet.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

      // Rotate chunk strictly on an IDR keyframe once the current GOP span >= 2s
      if (
        isVideoKeyframe &&
          activeStartPtsUs >= 0L &&
          packet.ptsUs - activeStartPtsUs >= CHUNK_TARGET_DURATION_US &&
          activePackets.isNotEmpty()
      ) {
        sealedPacketsToWrite = activePackets
        sealedStartUs = activeStartPtsUs
        sealedEndUs = latestAnyPtsUs.coerceAtLeast(activeStartPtsUs)
        activePackets = mutableListOf()
        activeStartPtsUs = packet.ptsUs
      }

      if (activeStartPtsUs < 0L) {
        // Wait for the very first video keyframe so chunk #1 starts cleanly
        if (!isVideoKeyframe) return
        activeStartPtsUs = packet.ptsUs
      }

      activePackets.add(packet)
      if (packet.track == TRACK_VIDEO) {
        latestVideoPtsUs = maxOf(latestVideoPtsUs, packet.ptsUs)
      }
      latestAnyPtsUs = maxOf(latestAnyPtsUs, packet.ptsUs)
    }

    sealedPacketsToWrite?.let { packets ->
      flushChunkToDisk(packets, sealedStartUs, sealedEndUs)
    }
  }

  private fun flushChunkToDisk(
    packets: List<EncodedPacket>,
    startPtsUs: Long,
    endPtsUs: Long,
  ) {
    val id = chunkIdSeq.incrementAndGet()
    val chunkFile = File(cacheBufferDir, "gop_${id.toString().padStart(6, '0')}.bin")
    runCatching {
      DataOutputStream(BufferedOutputStream(FileOutputStream(chunkFile), 32_768)).use { out ->
        out.writeInt(packets.size)
        for (pkt in packets) {
          out.writeByte(pkt.track.toInt())
          out.writeLong(pkt.ptsUs)
          out.writeInt(pkt.flags)
          out.writeInt(pkt.data.size)
          out.write(pkt.data)
        }
      }
      chunkIndex.addSealedChunk(
        GopChunkMeta(
          id = id,
          file = chunkFile,
          startPtsUs = startPtsUs,
          endPtsUs = endPtsUs,
          packetCount = packets.size,
        )
      )
      val evicted =
        chunkIndex.pruneExpired(
          latestPtsUs = endPtsUs,
          bufferDurationUs = settings.duration.seconds * 1_000_000L,
        )
      evicted.forEach { runCatching { it.delete() } }
    }
  }

  /**
   * Snapshots the rolling buffer without pausing the live encoders and writes a valid MP4
   * into `Movies/GameClips/`.
   */
  suspend fun saveLastClip(): Result<SavedClipResult> =
    withContext(Dispatchers.IO) {
      val vFormat = videoFormat
        ?: return@withContext Result.failure(IllegalStateException("Video buffer warming up"))
      val aFormat = audioFormat

      val tailSnapshot: List<EncodedPacket>
      val endPtsUs: Long
      synchronized(activeLock) {
        tailSnapshot = activePackets.toList()
        endPtsUs = latestAnyPtsUs
      }

      val bufferUs = settings.duration.seconds * 1_000_000L
      val sealedSnapshot =
        if (endPtsUs >= 0L) chunkIndex.snapshotAndPin(endPtsUs, bufferUs) else emptyList()

      val hasKeyframe =
        sealedSnapshot.isNotEmpty() ||
          tailSnapshot.any {
            it.track == TRACK_VIDEO && (it.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
          }
      if (!hasKeyframe) {
        return@withContext Result.failure(IllegalStateException("Buffer warming up — try again in a second"))
      }

      val pinnedFiles = sealedSnapshot.map { it.file }
      val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
      val displayName = "ClutchClip_${timestamp}.mp4"

      try {
        val resultUri =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            writeClipToMediaStoreQ(displayName, vFormat, aFormat, sealedSnapshot, tailSnapshot)
          } else {
            writeClipToLegacyFile(displayName, vFormat, aFormat, sealedSnapshot, tailSnapshot)
          }
        Result.success(SavedClipResult(uri = resultUri, displayName = displayName))
      } catch (t: Throwable) {
        Log.e(TAG, "Failed saving clip", t)
        Result.failure(t)
      } finally {
        chunkIndex.unpin(pinnedFiles, deleteIfEvicted = true)
      }
    }

  private fun writeClipToMediaStoreQ(
    displayName: String,
    vFormat: MediaFormat,
    aFormat: MediaFormat?,
    sealedChunks: List<GopChunkMeta>,
    tailPackets: List<EncodedPacket>,
  ): Uri {
    val resolver = context.contentResolver
    val values =
      ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/GameClips")
        put(MediaStore.Video.Media.IS_PENDING, 1)
      }

    val itemUri =
      resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IllegalStateException("Failed to create MediaStore video entry")

    try {
      // MediaMuxer needs a seekable FileDescriptor on API 26+
      resolver.openFileDescriptor(itemUri, "rw")?.use { pfd ->
        val muxer = MediaMuxer(pfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxPackets(muxer, vFormat, aFormat, sealedChunks, tailPackets)
      } ?: throw IllegalStateException("Unable to open file descriptor for $itemUri")

      val readyValues = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
      resolver.update(itemUri, readyValues, null, null)
      return itemUri
    } catch (t: Throwable) {
      runCatching { resolver.delete(itemUri, null, null) }
      throw t
    }
  }

  private fun writeClipToLegacyFile(
    displayName: String,
    vFormat: MediaFormat,
    aFormat: MediaFormat?,
    sealedChunks: List<GopChunkMeta>,
    tailPackets: List<EncodedPacket>,
  ): Uri {
    val moviesRoot =
      context.getExternalFilesDir(Environment.DIRECTORY_MOVIES)
        ?: throw IllegalStateException("External movies directory unavailable")
    val clipsDir = File(moviesRoot, "GameClips").apply { mkdirs() }
    val outFile = File(clipsDir, displayName)
    val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    muxPackets(muxer, vFormat, aFormat, sealedChunks, tailPackets)
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
  }

  private fun muxPackets(
    muxer: MediaMuxer,
    vFormat: MediaFormat,
    aFormat: MediaFormat?,
    sealedChunks: List<GopChunkMeta>,
    tailPackets: List<EncodedPacket>,
  ) {
    val videoTrackIdx = muxer.addTrack(vFormat)
    val audioTrackIdx = aFormat?.let { muxer.addTrack(it) } ?: -1
    muxer.start()

    var basePtsUs = -1L
    var lastVideoPtsUs = -1L
    var lastAudioPtsUs = -1L
    val info = MediaCodec.BufferInfo()

    fun writePacket(pkt: EncodedPacket) {
      if (basePtsUs < 0L) {
        // Ensure the very first frame written to the MP4 is a video IDR keyframe
        if (pkt.track != TRACK_VIDEO || (pkt.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) == 0) {
          return
        }
        basePtsUs = pkt.ptsUs
      }

      if (pkt.track == TRACK_AUDIO) {
        if (audioTrackIdx < 0 || pkt.ptsUs < basePtsUs) return
        val pts = RollingChunkIndex.rebasePresentationTimeUs(pkt.ptsUs, basePtsUs, lastAudioPtsUs)
        lastAudioPtsUs = pts
        info.set(0, pkt.data.size, pts, pkt.flags)
        muxer.writeSampleData(audioTrackIdx, ByteBuffer.wrap(pkt.data), info)
      } else {
        val pts = RollingChunkIndex.rebasePresentationTimeUs(pkt.ptsUs, basePtsUs, lastVideoPtsUs)
        lastVideoPtsUs = pts
        info.set(0, pkt.data.size, pts, pkt.flags)
        muxer.writeSampleData(videoTrackIdx, ByteBuffer.wrap(pkt.data), info)
      }
    }

    try {
      for (chunk in sealedChunks) {
        if (!chunk.file.exists()) continue
        DataInputStream(BufferedInputStream(FileInputStream(chunk.file), 32_768)).use { input ->
          val count = input.readInt()
          repeat(count) {
            val track = input.readByte()
            val ptsUs = input.readLong()
            val flags = input.readInt()
            val len = input.readInt()
            val data = ByteArray(len)
            input.readFully(data)
            writePacket(EncodedPacket(track, data, ptsUs, flags))
          }
        }
      }
      for (pkt in tailPackets) {
        writePacket(pkt)
      }
    } finally {
      runCatching { muxer.stop() }
      runCatching { muxer.release() }
    }
  }

  private fun releaseAudioRecords() {
    runCatching {
      gameAudioRecord?.stop()
      gameAudioRecord?.release()
    }
    gameAudioRecord = null
    runCatching {
      micAudioRecord?.stop()
      micAudioRecord?.release()
    }
    micAudioRecord = null
  }

  fun stop() {
    if (!isRunning.compareAndSet(true, false)) return

    runCatching { mediaProjection.unregisterCallback(projectionCallback) }
    runCatching { virtualDisplay?.release() }
    virtualDisplay = null

    runCatching {
      videoEncoder?.stop()
      videoEncoder?.release()
    }
    videoEncoder = null

    runCatching { inputSurface?.release() }
    inputSurface = null

    runCatching {
      audioEncoder?.stop()
      audioEncoder?.release()
    }
    audioEncoder = null

    releaseAudioRecords()
    scope.cancel()

    chunkIndex.clearAll().forEach { runCatching { it.delete() } }
    cacheBufferDir.listFiles()?.forEach { runCatching { it.delete() } }
  }
}
