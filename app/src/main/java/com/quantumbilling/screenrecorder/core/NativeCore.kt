package com.quantumbilling.screenrecorder.core

import android.view.Surface

/**
 * Bridge to the Rust core (libqrec_core.so, source in /core).
 * Recorder and GIF handles are opaque Longs; 0 means failure.
 */
object NativeCore {
    init {
        System.loadLibrary("qrec_core")
    }

    @JvmStatic external fun version(): String

    @JvmStatic external fun recorderCreate(
        fd: Int, width: Int, height: Int, fps: Int, bitrate: Int, hevc: Boolean,
        sampleRate: Int, outChannels: Int, audioBitrate: Int, sourceChannels: IntArray?,
    ): Long

    /** [width, height, fps, bitrate, hevc 0/1, hasAudio 0/1] */
    @JvmStatic external fun recorderConfig(handle: Long): IntArray?
    @JvmStatic external fun recorderSurface(handle: Long): Surface?
    @JvmStatic external fun recorderStart(handle: Long): Boolean
    @JvmStatic external fun recorderPushAudio(handle: Long, source: Int, pcm: ShortArray, length: Int)
    @JvmStatic external fun recorderSetGain(handle: Long, source: Int, gain: Float)
    @JvmStatic external fun recorderSetMuted(handle: Long, source: Int, muted: Boolean)
    @JvmStatic external fun recorderPause(handle: Long)
    @JvmStatic external fun recorderResume(handle: Long)
    @JvmStatic external fun recorderElapsedMs(handle: Long): Long

    /** [video frames, bytes written, audio peak 0..1000] */
    @JvmStatic external fun recorderStats(handle: Long): LongArray?

    /** Finishes the file and frees the handle. Length in ms, or negative on failure. */
    @JvmStatic external fun recorderStop(handle: Long): Long
    @JvmStatic external fun recorderRelease(handle: Long)

    /** Lossless trim. Returns the new length in microseconds, or -1. */
    @JvmStatic external fun trim(inFd: Int, outFd: Int, startUs: Long, endUs: Long, keepAudio: Boolean): Long

    @JvmStatic external fun gifBegin(fd: Int, width: Int, height: Int, delayCs: Int, loop: Boolean): Long
    @JvmStatic external fun gifAddFrame(handle: Long, rgba: ByteArray): Boolean
    @JvmStatic external fun gifEnd(handle: Long): Int

    /** [width, height, fps, bitrate] for the screen size and the user's settings. */
    @JvmStatic external fun computeConfig(screenW: Int, screenH: Int, shortSide: Int, fps: Int, kbps: Int, orientation: Int): IntArray
    @JvmStatic external fun mbPerMinute(videoBps: Int, audioBps: Int): Double
    @JvmStatic external fun fileStem(prefix: String, unixSecs: Long, utcOffsetSecs: Int): String
    @JvmStatic external fun sanitizeName(name: String): String
    @JvmStatic external fun formatDuration(ms: Long): String
}
