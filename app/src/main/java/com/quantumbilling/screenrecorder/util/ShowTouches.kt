package com.quantumbilling.screenrecorder.util

import android.content.Context
import android.provider.Settings

/**
 * Switches Android's own "Show taps" on for the recording and back after.
 * Works only when the app was granted WRITE_SECURE_SETTINGS once with adb.
 */
class ShowTouches(private val ctx: Context) {
    private var previous: Int? = null

    fun enable(): Boolean = runCatching {
        val cr = ctx.contentResolver
        previous = Settings.System.getInt(cr, KEY, 0)
        Settings.System.putInt(cr, KEY, 1)
    }.getOrDefault(false)

    fun restore() {
        val p = previous ?: return
        runCatching { Settings.System.putInt(ctx.contentResolver, KEY, p) }
        previous = null
    }

    companion object {
        private const val KEY = "show_touches"
        const val ADB_COMMAND = "adb shell pm grant com.quantumbilling.screenrecorder android.permission.WRITE_SECURE_SETTINGS"
    }
}
