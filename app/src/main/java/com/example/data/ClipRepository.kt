package com.example.data

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.FileProvider
import com.example.model.SavedClip
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ClipRepository(private val context: Context) {

  suspend fun loadClips(): List<SavedClip> =
    withContext(Dispatchers.IO) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        loadFromMediaStore()
      } else {
        loadFromLegacyDirectory()
      }
    }

  private fun loadFromMediaStore(): List<SavedClip> {
    val clips = mutableListOf<SavedClip>()
    val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val projection =
      arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.Video.Media.DISPLAY_NAME,
        MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.SIZE,
        MediaStore.Video.Media.DATE_ADDED,
        MediaStore.Video.Media.WIDTH,
        MediaStore.Video.Media.HEIGHT,
        MediaStore.Video.Media.RELATIVE_PATH,
      )

    val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
    val selectionArgs = arrayOf("%GameClips%")
    val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

    runCatching {
      context.contentResolver
        .query(collection, projection, selection, selectionArgs, sortOrder)
        ?.use { cursor ->
          val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
          val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
          val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
          val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
          val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
          val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
          val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)

          while (cursor.moveToNext()) {
            val id = cursor.getLong(idCol)
            val name = cursor.getString(nameCol) ?: "clip_$id.mp4"
            val durationMs = cursor.getLong(durCol)
            val sizeBytes = cursor.getLong(sizeCol)
            if (sizeBytes <= 0L) continue
            val dateAdded = cursor.getLong(dateCol)
            val width = cursor.getInt(widthCol)
            val height = cursor.getInt(heightCol)
            val resolution = if (width > 0 && height > 0) "${width}x${height}" else "MP4"
            val uri = ContentUris.withAppendedId(collection, id)
            clips +=
              SavedClip(
                id = id,
                uri = uri,
                filePath = null,
                displayName = name,
                durationMs = durationMs,
                sizeBytes = sizeBytes,
                dateAddedSec = dateAdded,
                resolution = resolution,
              )
          }
        }
    }
    return clips
  }

  private fun loadFromLegacyDirectory(): List<SavedClip> {
    val moviesDir = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: return emptyList()
    val clipsDir = File(moviesDir, "GameClips")
    if (!clipsDir.exists()) return emptyList()

    val files =
      clipsDir
        .listFiles { file -> file.isFile && file.extension.equals("mp4", ignoreCase = true) }
        ?.sortedByDescending { it.lastModified() } ?: return emptyList()

    return files.mapIndexed { idx, file ->
      val uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val (durationMs, resolution) = extractLegacyMetadata(file)
      SavedClip(
        id = file.lastModified() + idx,
        uri = uri,
        filePath = file.absolutePath,
        displayName = file.name,
        durationMs = durationMs,
        sizeBytes = file.length(),
        dateAddedSec = file.lastModified() / 1000L,
        resolution = resolution,
      )
    }
  }

  private fun extractLegacyMetadata(file: File): Pair<Long, String> {
    val retriever = MediaMetadataRetriever()
    return try {
      retriever.setDataSource(file.absolutePath)
      val dur =
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
          ?: 0L
      val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
      val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
      val res = if (!w.isNullOrBlank() && !h.isNullOrBlank()) "${w}x${h}" else "MP4"
      dur to res
    } catch (_: Throwable) {
      0L to "MP4"
    } finally {
      runCatching { retriever.release() }
    }
  }

  suspend fun loadThumbnail(clip: SavedClip): Bitmap? =
    withContext(Dispatchers.IO) {
      try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          context.contentResolver.loadThumbnail(clip.uri, Size(480, 270), null)
        } else {
          val retriever = MediaMetadataRetriever()
          try {
            if (clip.filePath != null) {
              retriever.setDataSource(clip.filePath)
            } else {
              retriever.setDataSource(context, clip.uri)
            }
            retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
          } finally {
            runCatching { retriever.release() }
          }
        }
      } catch (_: Throwable) {
        null
      }
    }

  suspend fun deleteClip(clip: SavedClip): Boolean =
    withContext(Dispatchers.IO) {
      try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          context.contentResolver.delete(clip.uri, null, null) > 0
        } else {
          clip.filePath?.let { File(it).delete() } ?: false
        }
      } catch (_: Throwable) {
        false
      }
    }

  fun createShareIntent(clip: SavedClip): Intent {
    val sendIntent =
      Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, clip.uri)
        putExtra(Intent.EXTRA_SUBJECT, clip.displayName)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      }
    return Intent.createChooser(sendIntent, "Share gaming clip")
  }
}
