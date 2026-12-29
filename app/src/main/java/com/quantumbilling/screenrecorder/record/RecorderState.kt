package com.quantumbilling.screenrecorder.record

import android.net.Uri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface RecState {
    data object Idle : RecState
    data object Starting : RecState
    data class Countdown(val secondsLeft: Int) : RecState
    data class Recording(val elapsedMs: Long, val paused: Boolean, val micMuted: Boolean, val sizeBytes: Long) : RecState
    data object Saving : RecState
}

/** Shared recording state, watched by the UI, the tile and the overlays. */
object RecorderState {
    val state = MutableStateFlow<RecState>(RecState.Idle)
    val lastSaved = MutableStateFlow<Uri?>(null)
    val messages = MutableSharedFlow<Int>(extraBufferCapacity = 8)

    val isBusy: Boolean get() = state.value !is RecState.Idle
    val isRecording: Boolean get() = state.value is RecState.Recording
}

object Actions {
    private const val P = "com.quantumbilling.screenrecorder.action."
    const val RECORD = P + "RECORD"
    const val RECORD_NOW = P + "RECORD_NOW"
    const val SCREENSHOT = P + "SCREENSHOT"
    const val STOP = P + "STOP"
    const val PAUSE = P + "PAUSE"
    const val RESUME = P + "RESUME"
    const val OPEN_RECORDINGS = P + "OPEN_RECORDINGS"

    // Service-only actions
    const val START_WITH_CONSENT = P + "START_WITH_CONSENT"
    const val SHOT_WITH_CONSENT = P + "SHOT_WITH_CONSENT"
    const val TOGGLE_PAUSE = P + "TOGGLE_PAUSE"
    const val TOGGLE_DRAW = P + "TOGGLE_DRAW"
    const val TOGGLE_FACECAM = P + "TOGGLE_FACECAM"
    const val TOGGLE_MIC = P + "TOGGLE_MIC"
    const val TAKE_SHOT = P + "TAKE_SHOT"
    const val SKIP_COUNTDOWN = P + "SKIP_COUNTDOWN"
    const val CANCEL = P + "CANCEL"

    const val EXTRA_RESULT_CODE = "result_code"
    const val EXTRA_RESULT_DATA = "result_data"
    const val EXTRA_NO_COUNTDOWN = "no_countdown"
    const val EXTRA_FROM_APP = "from_app"
}
