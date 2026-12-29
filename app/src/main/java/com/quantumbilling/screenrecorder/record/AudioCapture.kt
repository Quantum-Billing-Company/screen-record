package com.quantumbilling.screenrecorder.record

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import com.quantumbilling.screenrecorder.core.NativeCore

/** Reads PCM from AudioRecord sources and hands it to the native mixer. */
class AudioCapture private constructor(private val sources: List<Source>) {

    class Source(val kind: Kind, val record: AudioRecord, val channels: Int)
    enum class Kind { INTERNAL, MIC }

    @Volatile private var running = false
    private val threads = mutableListOf<Thread>()

    val channelCounts: IntArray get() = sources.map { it.channels }.toIntArray()
    fun indexOf(kind: Kind): Int = sources.indexOfFirst { it.kind == kind }
    val isEmpty get() = sources.isEmpty()

    fun start(handle: Long) {
        running = true
        sources.forEachIndexed { index, src ->
            val t = Thread({
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                val buf = ShortArray(1024 * src.channels * 2)
                runCatching { src.record.startRecording() }.onFailure { Log.w(TAG, "start ${src.kind}", it) }
                while (running) {
                    val n = src.record.read(buf, 0, buf.size)
                    if (n > 0) NativeCore.recorderPushAudio(handle, index, buf, n)
                    else if (n < 0) Thread.sleep(10)
                }
            }, "qrec-audio-${src.kind}")
            t.start()
            threads += t
        }
    }

    fun stop() {
        running = false
        sources.forEach { runCatching { it.record.stop() } }
        threads.forEach { it.join(1000) }
        threads.clear()
        sources.forEach { runCatching { it.record.release() } }
    }

    companion object {
        private const val TAG = "AudioCapture"
        const val SAMPLE_RATE = 48000

        @SuppressLint("MissingPermission") // checked by the caller
        fun create(projection: MediaProjection?, internal: Boolean, mic: Boolean): AudioCapture {
            val list = mutableListOf<Source>()
            if (internal && projection != null && Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()
                    val fmt = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build()
                    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                    AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 8192) * 4)
                        .setAudioPlaybackCaptureConfig(cfg).build()
                }.onSuccess { r ->
                    if (r.state == AudioRecord.STATE_INITIALIZED) list += Source(Kind.INTERNAL, r, 2) else r.release()
                }.onFailure { Log.w(TAG, "internal audio unavailable", it) }
            }
            if (mic) {
                runCatching {
                    val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 4096) * 4)
                }.onSuccess { r ->
                    if (r.state == AudioRecord.STATE_INITIALIZED) list += Source(Kind.MIC, r, 1) else r.release()
                }.onFailure { Log.w(TAG, "microphone unavailable", it) }
            }
            return AudioCapture(list)
        }
    }
}
