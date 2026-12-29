package com.quantumbilling.screenrecorder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.AudioSource
import com.quantumbilling.screenrecorder.data.Prefs
import com.quantumbilling.screenrecorder.overlay.canDrawOverlays
import com.quantumbilling.screenrecorder.record.Actions
import com.quantumbilling.screenrecorder.record.CaptureRequestActivity
import com.quantumbilling.screenrecorder.record.RecState
import com.quantumbilling.screenrecorder.record.RecorderService
import com.quantumbilling.screenrecorder.record.RecorderState

fun startCapture(ctx: Context, action: String) {
    ctx.startActivity(Intent(ctx, CaptureRequestActivity::class.java).setAction(action).putExtra(Actions.EXTRA_FROM_APP, true))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(modifier: Modifier, onOpenLibrary: () -> Unit) {
    val ctx = LocalContext.current
    val state by RecorderState.state.collectAsState()
    val s by Prefs.flow(ctx).collectAsState()
    // Re-read permissions whenever the screen comes back.
    val refresh = remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh.intValue++
        onPauseOrDispose { }
    }
    @Suppress("UNUSED_VARIABLE") val tick = refresh.intValue
    val overlayOk = canDrawOverlays(ctx)
    fun granted(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    val notifOk = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
    val micOk = s.audio == AudioSource.NONE || granted(Manifest.permission.RECORD_AUDIO)
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh.intValue++ }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        when (val st = state) {
            is RecState.Recording -> RecordingCard(st)
            is RecState.Countdown -> BigStatus(st.secondsLeft.toString(), stringResource(R.string.countdown_starting))
            RecState.Starting -> BigStatus("…", stringResource(R.string.preparing))
            RecState.Saving -> BigStatus("…", stringResource(R.string.saving))
            RecState.Idle -> IdleCard(ctx)
        }

        if (!s.tileAdded && state is RecState.Idle) TileCard(ctx)

        SummaryCard(ctx)

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.set_audio), style = MaterialTheme.typography.titleSmall)
                val sources = buildList {
                    add(AudioSource.NONE to R.string.audio_none)
                    add(AudioSource.MIC to R.string.audio_mic)
                    if (Build.VERSION.SDK_INT >= 29) {
                        add(AudioSource.INTERNAL to R.string.audio_internal)
                        add(AudioSource.BOTH to R.string.audio_both)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    sources.chunked(2).forEach { row ->
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            row.forEachIndexed { i, (src, label) ->
                                SegmentedButton(
                                    selected = s.audio == src,
                                    onClick = { Prefs.update(ctx) { it.copy(audio = src) } },
                                    shape = SegmentedButtonDefaults.itemShape(i, row.size),
                                ) { Text(stringResource(label), maxLines = 1, fontSize = 13.sp) }
                            }
                        }
                    }
                }
                Text(stringResource(R.string.set_countdown), style = MaterialTheme.typography.titleSmall)
                val counts = listOf(0, 3, 5, 10)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    counts.forEachIndexed { i, c ->
                        SegmentedButton(
                            selected = s.countdown == c,
                            onClick = { Prefs.update(ctx) { it.copy(countdown = c) } },
                            shape = SegmentedButtonDefaults.itemShape(i, counts.size),
                        ) { Text(if (c == 0) stringResource(R.string.off) else stringResource(R.string.seconds_value, c)) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.set_facecam), Modifier.weight(1f))
                    Switch(s.facecam, onCheckedChange = { v -> Prefs.update(ctx) { it.copy(facecam = v) } })
                }
            }
        }

        if (!overlayOk) PermissionCard(R.string.perm_overlay_title, R.string.perm_overlay_text) {
            ctx.startActivity(Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
        }
        if (!notifOk) PermissionCard(R.string.perm_notif_title, R.string.perm_notif_text) {
            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        if (!micOk) PermissionCard(R.string.perm_mic_title, R.string.perm_mic_text) {
            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }

        Text(
            stringResource(R.string.home_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable { onOpenLibrary() },
        )
    }
}

@Composable
private fun IdleCard(ctx: Context) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.size(168.dp).clip(CircleShape).background(BrandRed.copy(alpha = 0.15f)).clickable { startCapture(ctx, Actions.RECORD) },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(128.dp).clip(CircleShape).background(BrandRed), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.FiberManualRecord, stringResource(R.string.start_recording), tint = Color.White, modifier = Modifier.size(56.dp))
            }
        }
        Text(stringResource(R.string.start_recording), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { startCapture(ctx, Actions.RECORD_NOW) }) {
                Icon(Icons.Filled.Timer, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.sc_record_now))
            }
            OutlinedButton(onClick = { startCapture(ctx, Actions.SCREENSHOT) }) {
                Icon(Icons.Filled.PhotoCamera, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.screenshot))
            }
        }
    }
}

@Composable
private fun BigStatus(big: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(big, fontSize = 72.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun RecordingCard(st: RecState.Recording) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(if (st.paused) Color.Gray else BrandRed))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (st.paused) R.string.paused else R.string.recording_now), style = MaterialTheme.typography.titleMedium)
            }
            Text(NativeCore.formatDuration(st.elapsedMs), fontSize = 56.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            Text(formatSize(st.sizeBytes), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = { RecorderService.send(ctx, Actions.TOGGLE_PAUSE) }) {
                    Icon(if (st.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (st.paused) R.string.resume else R.string.pause))
                }
                Button(onClick = { RecorderService.send(ctx, Actions.STOP) }, colors = ButtonDefaults.buttonColors(containerColor = BrandRed)) {
                    Icon(Icons.Filled.Stop, null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.stop))
                }
            }
            OutlinedButton(onClick = { RecorderService.send(ctx, Actions.TAKE_SHOT) }) {
                Icon(Icons.Filled.PhotoCamera, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.screenshot))
            }
        }
    }
}

@Composable
private fun SummaryCard(ctx: Context) {
    val s by Prefs.flow(ctx).collectAsState()
    val dm = ctx.resources.displayMetrics
    val cfg = remember(s) { NativeCore.computeConfig(dm.widthPixels, dm.heightPixels, s.resolution, s.fps, s.bitrateKbps, s.orientation) }
    val audioBps = if (s.audio == AudioSource.NONE) 0 else s.audioBitrateKbps * 1000
    val mb = NativeCore.mbPerMinute(cfg[3], audioBps)
    val audioLabel = stringResource(
        when (s.audio) {
            AudioSource.NONE -> R.string.audio_none
            AudioSource.MIC -> R.string.audio_mic
            AudioSource.INTERNAL -> R.string.audio_internal
            AudioSource.BOTH -> R.string.audio_both
        },
    )
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "${cfg[0]}×${cfg[1]} · ${stringResource(R.string.fps_value, cfg[2])} · ${stringResource(R.string.mbps_value, "%.1f".format(cfg[3] / 1_000_000.0))}",
                style = MaterialTheme.typography.titleSmall,
            )
            Text("${if (s.hevc) "H.265" else "H.264"} · $audioLabel", style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.est_size, "%.0f".format(mb)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * Asks Android to add the Screen record tile to Quick Settings (Android 13+:
 * one system prompt), or shows how to add it by hand on older versions.
 */
@Composable
private fun TileCard(ctx: Context) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.tile_card_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(if (Build.VERSION.SDK_INT >= 33) R.string.tile_card_text else R.string.tile_card_manual),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (Build.VERSION.SDK_INT >= 33) {
                    Button(onClick = { requestAddTile(ctx) }) { Text(stringResource(R.string.tile_card_add)) }
                }
                OutlinedButton(onClick = { Prefs.update(ctx) { it.copy(tileAdded = true) } }) {
                    Text(stringResource(if (Build.VERSION.SDK_INT >= 33) R.string.tile_card_hide else R.string.ok))
                }
            }
        }
    }
}

fun requestAddTile(ctx: Context) {
    if (Build.VERSION.SDK_INT < 33) return
    val sbm = ctx.getSystemService(android.app.StatusBarManager::class.java) ?: return
    val component = android.content.ComponentName(ctx, com.quantumbilling.screenrecorder.record.RecordTileService::class.java)
    val icon = android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_tile)
    runCatching {
        sbm.requestAddTileService(component, ctx.getString(R.string.tile_label), icon, ContextCompat.getMainExecutor(ctx)) { result ->
            if (result == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                result == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
            ) {
                Prefs.update(ctx) { it.copy(tileAdded = true) }
            }
        }
    }
}

@Composable
private fun PermissionCard(title: Int, text: Int, onAllow: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = onAllow) { Text(stringResource(R.string.allow)) }
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> "%.2f GB".format(bytes / 1e9)
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1e6)
    else -> "%d KB".format(bytes / 1000)
}
