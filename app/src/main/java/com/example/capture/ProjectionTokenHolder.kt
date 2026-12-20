package com.example.capture

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LiveServiceStatus(
    val isRunning: Boolean = false,
    val tableDetected: Boolean = false,
    val detectedBallCount: Int = 0,
    val motionInProgress: Boolean = false,
    val statusMessage: String = "Stopped"
)

/**
 * In-memory handoff for MediaProjection consent token between MainActivity and AssistantForegroundService.
 * Never persists projection tokens to disk.
 */
object ProjectionTokenHolder {
    @Volatile
    private var resultCode: Int? = null

    @Volatile
    private var resultData: Intent? = null

    private val _serviceStatus = MutableStateFlow(LiveServiceStatus())
    val serviceStatus: StateFlow<LiveServiceStatus> = _serviceStatus.asStateFlow()

    fun setProjectionResult(code: Int, data: Intent) {
        resultCode = code
        resultData = Intent(data)
    }

    fun consumeProjectionResult(): Pair<Int, Intent>? {
        val c = resultCode ?: return null
        val d = resultData ?: return null
        resultCode = null
        resultData = null
        return c to d
    }

    fun updateStatus(status: LiveServiceStatus) {
        _serviceStatus.value = status
    }

    fun clear() {
        resultCode = null
        resultData = null
        _serviceStatus.value = LiveServiceStatus()
    }
}
