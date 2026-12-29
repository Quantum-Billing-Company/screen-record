package com.quantumbilling.screenrecorder.data

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class AudioSource { NONE, MIC, INTERNAL, BOTH;
    val usesMic get() = this == MIC || this == BOTH
    val usesInternal get() = this == INTERNAL || this == BOTH
}

data class Settings(
    /** Shorter edge in pixels; 0 = screen size. */
    val resolution: Int = 0,
    val fps: Int = 30,
    /** 0 = automatic. */
    val bitrateKbps: Int = 0,
    val hevc: Boolean = false,
    /** 0 auto, 1 portrait, 2 landscape. */
    val orientation: Int = 0,
    val audio: AudioSource = if (Build.VERSION.SDK_INT >= 29) AudioSource.INTERNAL else AudioSource.MIC,
    val audioBitrateKbps: Int = 128,
    val micGain: Float = 1.0f,
    val countdown: Int = 3,
    val showBubble: Boolean = true,
    val hideAppOnStart: Boolean = true,
    val shakeToStop: Boolean = false,
    val stopOnScreenOff: Boolean = true,
    val showTouches: Boolean = false,
    val facecam: Boolean = false,
    /** "", "en" or "ar". */
    val language: String = "",
    /** The Quick Settings tile was added, or the user hid the prompt. */
    val tileAdded: Boolean = false,
)

/** Settings stored in SharedPreferences and shared as a StateFlow. */
object Prefs {
    private const val FILE = "settings"
    private val state = MutableStateFlow(Settings())
    private var loaded = false

    fun flow(ctx: Context): StateFlow<Settings> {
        get(ctx)
        return state
    }

    fun get(ctx: Context): Settings {
        if (!loaded) {
            val p = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            val d = Settings()
            state.value = Settings(
                resolution = p.getInt("resolution", d.resolution),
                fps = p.getInt("fps", d.fps),
                bitrateKbps = p.getInt("bitrate", d.bitrateKbps),
                hevc = p.getBoolean("hevc", d.hevc),
                orientation = p.getInt("orientation", d.orientation),
                audio = runCatching { AudioSource.valueOf(p.getString("audio", d.audio.name)!!) }.getOrDefault(d.audio)
                    .let { if (Build.VERSION.SDK_INT < 29 && it.usesInternal) AudioSource.MIC else it },
                audioBitrateKbps = p.getInt("audio_bitrate", d.audioBitrateKbps),
                micGain = p.getFloat("mic_gain", d.micGain),
                countdown = p.getInt("countdown", d.countdown),
                showBubble = p.getBoolean("bubble", d.showBubble),
                hideAppOnStart = p.getBoolean("hide_app", d.hideAppOnStart),
                shakeToStop = p.getBoolean("shake", d.shakeToStop),
                stopOnScreenOff = p.getBoolean("screen_off", d.stopOnScreenOff),
                showTouches = p.getBoolean("touches", d.showTouches),
                facecam = p.getBoolean("facecam", d.facecam),
                language = p.getString("language", d.language) ?: "",
                tileAdded = p.getBoolean("tile_added", d.tileAdded),
            )
            loaded = true
        }
        return state.value
    }

    fun update(ctx: Context, change: (Settings) -> Settings) {
        val s = change(get(ctx))
        state.value = s
        ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putInt("resolution", s.resolution)
            .putInt("fps", s.fps)
            .putInt("bitrate", s.bitrateKbps)
            .putBoolean("hevc", s.hevc)
            .putInt("orientation", s.orientation)
            .putString("audio", s.audio.name)
            .putInt("audio_bitrate", s.audioBitrateKbps)
            .putFloat("mic_gain", s.micGain)
            .putInt("countdown", s.countdown)
            .putBoolean("bubble", s.showBubble)
            .putBoolean("hide_app", s.hideAppOnStart)
            .putBoolean("shake", s.shakeToStop)
            .putBoolean("screen_off", s.stopOnScreenOff)
            .putBoolean("touches", s.showTouches)
            .putBoolean("facecam", s.facecam)
            .putString("language", s.language)
            .putBoolean("tile_added", s.tileAdded)
            .apply()
    }
}
