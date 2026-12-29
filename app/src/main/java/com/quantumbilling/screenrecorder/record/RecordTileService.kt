package com.quantumbilling.screenrecorder.record

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Quick Settings tile: tap to start (with countdown) or stop recording. */
class RecordTileService : TileService() {
    private var job: Job? = null

    override fun onTileAdded() {
        super.onTileAdded()
        com.quantumbilling.screenrecorder.data.Prefs.update(this) { it.copy(tileAdded = true) }
    }

    override fun onStartListening() {
        super.onStartListening()
        if (!com.quantumbilling.screenrecorder.data.Prefs.get(this).tileAdded) {
            com.quantumbilling.screenrecorder.data.Prefs.update(this) { it.copy(tileAdded = true) }
        }
        job = CoroutineScope(Dispatchers.Main).launch {
            RecorderState.state.collect { refresh(it) }
        }
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    private fun refresh(s: RecState) {
        val tile = qsTile ?: return
        tile.state = if (s is RecState.Idle) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = when (s) {
                is RecState.Recording -> runCatching { NativeCore.formatDuration(s.elapsedMs) }.getOrNull()
                is RecState.Countdown -> s.secondsLeft.toString()
                else -> null
            }
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        if (RecorderState.isBusy) {
            RecorderService.send(this, Actions.STOP)
            return
        }
        val intent = Intent(this, CaptureRequestActivity::class.java).setAction(Actions.RECORD).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
