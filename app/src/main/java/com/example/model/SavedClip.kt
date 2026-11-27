package com.example.model

import android.net.Uri

data class SavedClip(
  val id: Long,
  val uri: Uri,
  val filePath: String?,
  val displayName: String,
  val durationMs: Long,
  val sizeBytes: Long,
  val dateAddedSec: Long,
  val resolution: String,
)
