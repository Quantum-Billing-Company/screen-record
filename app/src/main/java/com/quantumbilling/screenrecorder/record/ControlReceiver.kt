package com.quantumbilling.screenrecorder.record

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.quantumbilling.screenrecorder.data.Recordings

/** Actions from the "saved" notification. */
class ControlReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == ACTION_DELETE) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_URI, Uri::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_URI)
            uri?.let { Recordings.delete(ctx, it) }
            ctx.getSystemService(NotificationManager::class.java).cancel(intent.getIntExtra(EXTRA_NOTIF, 0))
        }
    }

    companion object {
        const val ACTION_DELETE = "com.quantumbilling.screenrecorder.DELETE_SAVED"
        const val EXTRA_URI = "uri"
        const val EXTRA_NOTIF = "notif"
    }
}
