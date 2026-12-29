package com.quantumbilling.screenrecorder

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_RECORDING, getString(R.string.notif_channel_rec), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_SAVED, getString(R.string.notif_channel_saved), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    companion object {
        const val CH_RECORDING = "recording"
        const val CH_SAVED = "saved"
    }
}
