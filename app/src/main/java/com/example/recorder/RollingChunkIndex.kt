package com.example.recorder

import java.io.File

/**
 * Metadata for a sealed GOP-aligned buffer chunk on disk.
 * Every chunk starts with an H.264 IDR keyframe (`BUFFER_FLAG_KEY_FRAME`),
 * ensuring seamless concatenation without mid-GOP corruption or dropped frames.
 */
data class GopChunkMeta(
  val id: Long,
  val file: File,
  val startPtsUs: Long,
  val endPtsUs: Long,
  val packetCount: Int,
)

/**
 * Pure circular-buffer index and timestamp rebaser for GOP-aligned media chunks.
 */
class RollingChunkIndex {

  private val chunks = ArrayDeque<GopChunkMeta>()
  private val pinnedFiles = mutableSetOf<File>()

  @Synchronized
  fun addSealedChunk(chunk: GopChunkMeta) {
    chunks.addLast(chunk)
  }

  /**
   * Prunes chunks whose entire span falls strictly before [latestPtsUs] - [bufferDurationUs].
   * Always retains the chunk straddling the window start so the saved clip begins on an IDR keyframe.
   * Returns files that were evicted and are not currently pinned by an active muxer job.
   */
  @Synchronized
  fun pruneExpired(latestPtsUs: Long, bufferDurationUs: Long): List<File> {
    if (chunks.size <= 1) return emptyList()
    val cutoffUs = latestPtsUs - bufferDurationUs
    val evicted = mutableListOf<File>()

    while (chunks.size > 1) {
      val oldest = chunks.first()
      val next = chunks.elementAt(1)
      // Only drop `oldest` if `next` already starts at or before cutoffUs,
      // guaranteeing the retained window still covers at least `bufferDurationUs`.
      if (next.startPtsUs <= cutoffUs) {
        chunks.removeFirst()
        if (!pinnedFiles.contains(oldest.file)) {
          evicted += oldest.file
        }
      } else {
        break
      }
    }
    return evicted
  }

  /**
   * Snapshots sealed chunks that overlap the requested [bufferDurationUs] window
   * and pins their backing files so pruning cannot delete them mid-mux.
   */
  @Synchronized
  fun snapshotAndPin(latestPtsUs: Long, bufferDurationUs: Long): List<GopChunkMeta> {
    val cutoffUs = latestPtsUs - bufferDurationUs
    val all = chunks.toList()
    if (all.isEmpty()) return emptyList()

    val startIdx =
      all.indexOfLast { it.startPtsUs <= cutoffUs }.let { idx -> if (idx >= 0) idx else 0 }
    val selected = all.subList(startIdx, all.size)
    selected.forEach { pinnedFiles += it.file }
    return selected
  }

  @Synchronized
  fun unpin(files: List<File>, deleteIfEvicted: Boolean) {
    val activeFiles = chunks.mapTo(mutableSetOf()) { it.file }
    for (file in files) {
      pinnedFiles.remove(file)
      if (deleteIfEvicted && !activeFiles.contains(file)) {
        runCatching { file.delete() }
      }
    }
  }

  @Synchronized
  fun clearAll(): List<File> {
    val allFiles = chunks.map { it.file }
    chunks.clear()
    pinnedFiles.clear()
    return allFiles
  }

  @Synchronized
  fun currentBufferedDurationSeconds(activeEndPtsUs: Long): Int {
    val firstStart = chunks.firstOrNull()?.startPtsUs ?: return 0
    val spanUs = (activeEndPtsUs - firstStart).coerceAtLeast(0L)
    return (spanUs / 1_000_000L).toInt()
  }

  companion object {
    /**
     * Rebases raw encoder presentation timestamps relative to [basePtsUs] (the first video
     * keyframe in the exported clip) while guaranteeing strict monotonicity required by MediaMuxer.
     */
    fun rebasePresentationTimeUs(
      rawPtsUs: Long,
      basePtsUs: Long,
      lastTrackPtsUs: Long,
    ): Long {
      val relative = (rawPtsUs - basePtsUs).coerceAtLeast(0L)
      return if (lastTrackPtsUs >= 0L && relative <= lastTrackPtsUs) {
        lastTrackPtsUs + 1L
      } else {
        relative
      }
    }
  }
}
