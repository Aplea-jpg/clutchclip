package com.example.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class BufferStatus {
  IDLE,
  BUFFERING,
  SAVING,
  ERROR,
}

data class OverlayUiState(
  val isRunning: Boolean = false,
  val status: BufferStatus = BufferStatus.IDLE,
  val bufferedSeconds: Int = 0,
  val targetDurationSeconds: Int = 30,
  val lastSavedName: String? = null,
  val lastError: String? = null,
  val clipSaveCount: Int = 0,
)

/**
 * Process-wide reactive bridge between [com.example.service.OverlayService]
 * and the Compose dashboard UI.
 */
object OverlayStateHolder {
  private val _state = MutableStateFlow(OverlayUiState())
  val state: StateFlow<OverlayUiState> = _state.asStateFlow()

  fun update(transform: (OverlayUiState) -> OverlayUiState) {
    _state.update(transform)
  }

  fun reset() {
    _state.value = OverlayUiState()
  }
}
