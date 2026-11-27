package com.example.recorder

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RollingChunkIndexTest {

  @Test
  fun `pruneExpired retains keyframe-aligned chunks covering buffer window`() {
    val index = RollingChunkIndex()
    // Simulate 2-second chunks from t=0s to t=36s (18 chunks)
    for (i in 0 until 18) {
      val startUs = i * 2_000_000L
      val endUs = startUs + 1_999_000L
      index.addSealedChunk(
        GopChunkMeta(
          id = i.toLong(),
          file = File("chunk_$i.bin"),
          startPtsUs = startUs,
          endPtsUs = endUs,
          packetCount = 60,
        )
      )
    }

    val latestUs = 36_000_000L
    val windowUs = 30_000_000L // 30s
    val evicted = index.pruneExpired(latestUs, windowUs)

    // Chunks starting at 0s, 2s, 4s are before the 6s cutoff (next chunk starts at 6s <= 6s)
    assertEquals(3, evicted.size)

    val pinned = index.snapshotAndPin(latestUs, windowUs)
    assertEquals(6_000_000L, pinned.first().startPtsUs)
    assertTrue(pinned.last().endPtsUs >= latestUs - 2_000_000L)
  }

  @Test
  fun `rebasePresentationTimeUs guarantees monotonic non-negative timestamps`() {
    val base = 10_000_000L
    val first = RollingChunkIndex.rebasePresentationTimeUs(10_000_000L, base, -1L)
    val second = RollingChunkIndex.rebasePresentationTimeUs(10_016_667L, base, first)
    val duplicate = RollingChunkIndex.rebasePresentationTimeUs(10_016_667L, base, second)

    assertEquals(0L, first)
    assertEquals(16_667L, second)
    assertEquals(16_668L, duplicate)
  }
}
