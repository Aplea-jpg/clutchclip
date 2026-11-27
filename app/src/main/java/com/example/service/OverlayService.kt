package com.example.service

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.example.MainActivity
import com.example.R
import com.example.model.AudioCaptureMode
import com.example.model.BufferStatus
import com.example.model.ClipDuration
import com.example.model.OverlayStateHolder
import com.example.model.RecorderSettings
import com.example.model.VideoPreset
import com.example.recorder.ScreenBufferManager
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground Service managing:
 * 1. Continuous MediaProjection + rolling ScreenBufferManager.
 * 2. Draggable semi-transparent circular floating capture button via WindowManager.
 * 3. Bottom "X" drop zone to stop the overlay cleanly without interrupting gameplay.
 */
class OverlayService : Service() {

  companion object {
    const val ACTION_START = "com.example.action.START_OVERLAY"
    const val ACTION_SAVE_CLIP = "com.example.action.SAVE_CLIP"
    const val ACTION_STOP = "com.example.action.STOP_OVERLAY"

    const val EXTRA_RESULT_CODE = "extra_result_code"
    const val EXTRA_RESULT_DATA = "extra_result_data"
    const val EXTRA_DURATION_SEC = "extra_duration_sec"
    const val EXTRA_PRESET_NAME = "extra_preset_name"
    const val EXTRA_AUDIO_MODE = "extra_audio_mode"

    private const val CHANNEL_ID = "clutch_clip_overlay_channel"
    private const val NOTIFICATION_ID = 4101
  }

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

  private lateinit var windowManager: WindowManager
  private var floatingView: View? = null
  private var floatingParams: WindowManager.LayoutParams? = null
  private var dismissView: View? = null
  private var dismissParams: WindowManager.LayoutParams? = null

  private var mediaProjection: MediaProjection? = null
  private var bufferManager: ScreenBufferManager? = null
  private var currentSettings = RecorderSettings()
  private var isSaving = false

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    windowManager = getSystemService(WindowManager::class.java)
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    when (intent?.action) {
      ACTION_START -> handleStart(intent)
      ACTION_SAVE_CLIP -> triggerSaveClip()
      ACTION_STOP -> stopOverlayCleanly(showToast = true)
    }
    return START_NOT_STICKY
  }

  private fun handleStart(intent: Intent) {
    val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
    val resultData = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
    if (resultCode != Activity.RESULT_OK || resultData == null) {
      stopSelf()
      return
    }

    val duration = ClipDuration.fromSeconds(intent.getIntExtra(EXTRA_DURATION_SEC, 30))
    val preset = VideoPreset.fromName(intent.getStringExtra(EXTRA_PRESET_NAME))
    val audioMode = AudioCaptureMode.fromName(intent.getStringExtra(EXTRA_AUDIO_MODE))
    currentSettings = RecorderSettings(duration = duration, preset = preset, audioMode = audioMode)

    val hasAudioPerm =
      ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    val usesMic =
      audioMode == AudioCaptureMode.GAME_AND_MIC || audioMode == AudioCaptureMode.MIC_ONLY

    var fgsTypes =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
      } else {
        0
      }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && usesMic && hasAudioPerm) {
      fgsTypes = fgsTypes or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    }

    // Must enter foreground with MEDIA_PROJECTION type BEFORE calling getMediaProjection()
    ServiceCompat.startForeground(
      this,
      NOTIFICATION_ID,
      buildNotification(currentSettings.duration.seconds),
      fgsTypes,
    )

    // Tear down any existing session before starting a fresh one
    bufferManager?.stop()
    bufferManager = null
    runCatching { mediaProjection?.stop() }

    val projectionMgr = getSystemService(MediaProjectionManager::class.java)
    val projection = projectionMgr.getMediaProjection(resultCode, resultData)
    if (projection == null) {
      stopOverlayCleanly(showToast = false)
      return
    }
    mediaProjection = projection

    OverlayStateHolder.update {
      it.copy(
        isRunning = true,
        status = BufferStatus.BUFFERING,
        bufferedSeconds = 0,
        targetDurationSeconds = currentSettings.duration.seconds,
        lastError = null,
      )
    }

    if (Settings.canDrawOverlays(this)) {
      attachOverlayViews()
    }

    bufferManager =
      ScreenBufferManager(
        context = applicationContext,
        mediaProjection = projection,
        settings = currentSettings,
        hasRecordAudioPermission = hasAudioPerm,
        onBufferSecondsChanged = { sec ->
          OverlayStateHolder.update { it.copy(bufferedSeconds = sec) }
        },
        onProjectionStopped = {
          serviceScope.launch { stopOverlayCleanly(showToast = false) }
        },
      )
        .also { it.start() }
  }

  @SuppressLint("InflateParams", "ClickableViewAccessibility")
  private fun attachOverlayViews() {
    detachOverlayViews()

    val overlayType =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
      }

    val screenWidth = resources.displayMetrics.widthPixels
    val screenHeight = resources.displayMetrics.heightPixels
    val density = resources.displayMetrics.density
    val buttonSizePx = (72 * density).toInt()
    val dismissSizePx = (96 * density).toInt()
    val edgeMarginPx = (8 * density).toInt()

    // 1. Bottom "X" dismiss zone (hidden until user drags the floating button)
    val dView = LayoutInflater.from(this).inflate(R.layout.overlay_dismiss_zone, null)
    dView.visibility = View.GONE
    val dParams =
      WindowManager.LayoutParams(
        dismissSizePx,
        dismissSizePx,
        overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      )
        .apply {
          gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
          y = (32 * density).toInt()
        }
    windowManager.addView(dView, dParams)
    dismissView = dView
    dismissParams = dParams

    // 2. Draggable semi-transparent circular floating capture button
    val fView = LayoutInflater.from(this).inflate(R.layout.overlay_floating_button, null)
    val fParams =
      WindowManager.LayoutParams(
        buttonSizePx,
        buttonSizePx,
        overlayType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
      )
        .apply {
          gravity = Gravity.TOP or Gravity.START
          x = screenWidth - buttonSizePx - edgeMarginPx
          y = screenHeight / 3
        }

    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
    val buttonContainer = fView.findViewById<View>(R.id.overlay_button_container)
    val dismissCircle = dView.findViewById<View>(R.id.dismiss_zone_circle)

    var initialX = 0
    var initialY = 0
    var initialTouchX = 0f
    var initialTouchY = 0f
    var isDragging = false
    var isOverDismiss = false

    fView.setOnTouchListener { v, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          initialX = fParams.x
          initialY = fParams.y
          initialTouchX = event.rawX
          initialTouchY = event.rawY
          isDragging = false
          isOverDismiss = false
          buttonContainer.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = (event.rawX - initialTouchX).toInt()
          val dy = (event.rawY - initialTouchY).toInt()
          if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
            isDragging = true
            dView.visibility = View.VISIBLE
            dView.alpha = 0f
            dView.animate().alpha(1f).setDuration(140).start()
          }
          if (isDragging) {
            fParams.x = (initialX + dx).coerceIn(-buttonSizePx / 4, screenWidth - buttonSizePx * 3 / 4)
            fParams.y = (initialY + dy).coerceIn(0, screenHeight - buttonSizePx)
            runCatching { windowManager.updateViewLayout(fView, fParams) }

            val hoveringDismiss = isPointInDismissZone(fParams, buttonSizePx, screenWidth, screenHeight, density)
            if (hoveringDismiss != isOverDismiss) {
              isOverDismiss = hoveringDismiss
              if (hoveringDismiss) {
                v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                dismissCircle.setBackgroundResource(R.drawable.bg_dismiss_zone_active)
                dismissCircle.animate().scaleX(1.18f).scaleY(1.18f).setDuration(120).start()
              } else {
                dismissCircle.setBackgroundResource(R.drawable.bg_dismiss_zone)
                dismissCircle.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
              }
            }
          }
          true
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          buttonContainer.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
          dView.visibility = View.GONE
          dismissCircle.setBackgroundResource(R.drawable.bg_dismiss_zone)
          dismissCircle.scaleX = 1f
          dismissCircle.scaleY = 1f

          if (isDragging && isOverDismiss) {
            stopOverlayCleanly(showToast = true)
          } else if (!isDragging && event.actionMasked == MotionEvent.ACTION_UP) {
            triggerSaveClip()
          } else if (isDragging) {
            snapToNearestEdge(fView, fParams, screenWidth, buttonSizePx, edgeMarginPx)
          }
          true
        }
        else -> false
      }
    }

    windowManager.addView(fView, fParams)
    floatingView = fView
    floatingParams = fParams
  }

  private fun isPointInDismissZone(
    fParams: WindowManager.LayoutParams,
    buttonSizePx: Int,
    screenWidth: Int,
    screenHeight: Int,
    density: Float,
  ): Boolean {
    val btnCenterX = fParams.x + buttonSizePx / 2f
    val btnCenterY = fParams.y + buttonSizePx / 2f
    val dismissCenterX = screenWidth / 2f
    val dismissCenterY = screenHeight - (32f + 48f) * density
    val threshold = 68f * density
    return hypot((btnCenterX - dismissCenterX).toDouble(), (btnCenterY - dismissCenterY).toDouble()) <=
      threshold
  }

  private fun snapToNearestEdge(
    view: View,
    params: WindowManager.LayoutParams,
    screenWidth: Int,
    buttonSizePx: Int,
    marginPx: Int,
  ) {
    val startX = params.x
    val targetX =
      if (startX + buttonSizePx / 2 < screenWidth / 2) {
        marginPx
      } else {
        screenWidth - buttonSizePx - marginPx
      }
    ValueAnimator.ofInt(startX, targetX).apply {
      duration = 200L
      interpolator = DecelerateInterpolator()
      addUpdateListener { anim ->
        params.x = anim.animatedValue as Int
        runCatching { windowManager.updateViewLayout(view, params) }
      }
      start()
    }
  }

  private fun triggerSaveClip() {
    val manager = bufferManager ?: return
    if (isSaving) return
    isSaving = true

    playCapturePulseAnimation(showCheckmark = false)
    OverlayStateHolder.update { it.copy(status = BufferStatus.SAVING, lastError = null) }

    serviceScope.launch {
      val result = manager.saveLastClip()
      isSaving = false
      result.fold(
        onSuccess = { saved ->
          playCapturePulseAnimation(showCheckmark = true)
          OverlayStateHolder.update {
            it.copy(
              status = BufferStatus.BUFFERING,
              lastSavedName = saved.displayName,
              clipSaveCount = it.clipSaveCount + 1,
            )
          }
          withContext(Dispatchers.Main) {
            Toast.makeText(
              applicationContext,
              getString(R.string.toast_clip_saved, currentSettings.duration.seconds),
              Toast.LENGTH_SHORT,
            )
              .show()
          }
        },
        onFailure = { err ->
          OverlayStateHolder.update {
            it.copy(status = BufferStatus.BUFFERING, lastError = err.message)
          }
          withContext(Dispatchers.Main) {
            Toast.makeText(
              applicationContext,
              err.message ?: getString(R.string.toast_clip_error),
              Toast.LENGTH_SHORT,
            )
              .show()
          }
        },
      )
    }
  }

  private fun playCapturePulseAnimation(showCheckmark: Boolean) {
    val root = floatingView ?: return
    val pulseRing = root.findViewById<View>(R.id.overlay_pulse_ring)
    val buttonContainer = root.findViewById<View>(R.id.overlay_button_container)
    val iconView = root.findViewById<ImageView>(R.id.overlay_icon)

    pulseRing.scaleX = 0.85f
    pulseRing.scaleY = 0.85f
    pulseRing.alpha = 0.95f
    pulseRing
      .animate()
      .scaleX(1.38f)
      .scaleY(1.38f)
      .alpha(0f)
      .setDuration(420L)
      .start()

    buttonContainer
      .animate()
      .scaleX(1.12f)
      .scaleY(1.12f)
      .setDuration(120L)
      .withEndAction { buttonContainer.animate().scaleX(1f).scaleY(1f).setDuration(150L).start() }
      .start()

    if (showCheckmark) {
      iconView.setImageResource(R.drawable.ic_clip_check)
      serviceScope.launch {
        delay(1200L)
        if (floatingView != null) {
          iconView.setImageResource(R.drawable.ic_clip_capture)
        }
      }
    }
  }

  private fun detachOverlayViews() {
    floatingView?.let { runCatching { windowManager.removeView(it) } }
    floatingView = null
    floatingParams = null
    dismissView?.let { runCatching { windowManager.removeView(it) } }
    dismissView = null
    dismissParams = null
  }

  private fun stopOverlayCleanly(showToast: Boolean) {
    bufferManager?.stop()
    bufferManager = null
    runCatching { mediaProjection?.stop() }
    mediaProjection = null
    detachOverlayViews()
    OverlayStateHolder.reset()
    if (showToast) {
      Toast.makeText(applicationContext, R.string.toast_overlay_stopped, Toast.LENGTH_SHORT).show()
    }
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(NotificationManager::class.java)
      val channel =
        NotificationChannel(
          CHANNEL_ID,
          getString(R.string.notification_channel_name),
          NotificationManager.IMPORTANCE_LOW,
        )
          .apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(durationSec: Int): Notification {
    val openIntent =
      PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
          flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val saveIntent =
      PendingIntent.getService(
        this,
        1,
        Intent(this, OverlayService::class.java).apply { action = ACTION_SAVE_CLIP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val stopIntent =
      PendingIntent.getService(
        this,
        2,
        Intent(this, OverlayService::class.java).apply { action = ACTION_STOP },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_clip_capture)
      .setContentTitle(getString(R.string.notification_title_buffering))
      .setContentText(getString(R.string.notification_text_buffering, durationSec))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setContentIntent(openIntent)
      .addAction(R.drawable.ic_clip_capture, getString(R.string.notification_action_save), saveIntent)
      .addAction(R.drawable.ic_close_zone, getString(R.string.notification_action_stop), stopIntent)
      .build()
  }

  override fun onDestroy() {
    bufferManager?.stop()
    runCatching { mediaProjection?.stop() }
    detachOverlayViews()
    OverlayStateHolder.reset()
    serviceScope.cancel()
    super.onDestroy()
  }
}
