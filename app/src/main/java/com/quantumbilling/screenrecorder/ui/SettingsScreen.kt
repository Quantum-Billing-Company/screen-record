package com.quantumbilling.screenrecorder.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.quantumbilling.screenrecorder.BuildConfig
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.AudioSource
import com.quantumbilling.screenrecorder.data.Prefs
import com.quantumbilling.screenrecorder.data.Settings
import com.quantumbilling.screenrecorder.util.ShowTouches

fun applyLanguage(tag: String) {
    AppCompatDelegate.setApplicationLocales(if (tag.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(tag))
}

@Composable
fun SettingsScreen(modifier: Modifier, onAbout: () -> Unit) {
    val ctx = LocalContext.current
    val s by Prefs.flow(ctx).collectAsState()
    fun set(change: (Settings) -> Settings) = Prefs.update(ctx, change)
    var touchesHelp by remember { mutableStateOf(false) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
        Section(R.string.section_video)
        Choice(R.string.set_resolution, s.resolution, listOf(0 to stringResource(R.string.res_native), 1440 to "1440p", 1080 to "1080p", 720 to "720p", 480 to "480p", 360 to "360p")) { v -> set { it.copy(resolution = v) } }
        Choice(R.string.set_fps, s.fps, listOf(15, 24, 30, 60, 90).map { it to stringResource(R.string.fps_value, it) }) { v -> set { it.copy(fps = v) } }
        Choice(R.string.set_bitrate, s.bitrateKbps, listOf(0 to stringResource(R.string.auto)) + listOf(2000, 4000, 8000, 12000, 16000, 24000, 32000).map { it to stringResource(R.string.mbps_value, (it / 1000).toString()) }) { v -> set { it.copy(bitrateKbps = v) } }
        Choice(R.string.set_codec, if (s.hevc) 1 else 0, listOf(0 to stringResource(R.string.codec_avc), 1 to stringResource(R.string.codec_hevc))) { v -> set { it.copy(hevc = v == 1) } }
        Choice(R.string.set_orientation, s.orientation, listOf(0 to stringResource(R.string.or_auto), 1 to stringResource(R.string.or_portrait), 2 to stringResource(R.string.or_landscape))) { v -> set { it.copy(orientation = v) } }

        Section(R.string.section_audio)
        val sources = buildList {
            add(AudioSource.NONE to stringResource(R.string.audio_none))
            add(AudioSource.MIC to stringResource(R.string.audio_mic))
            if (Build.VERSION.SDK_INT >= 29) {
                add(AudioSource.INTERNAL to stringResource(R.string.audio_internal))
                add(AudioSource.BOTH to stringResource(R.string.audio_both))
            }
        }
        Choice(R.string.set_audio, s.audio, sources, note = if (s.audio.usesInternal) stringResource(R.string.internal_note) else null) { v -> set { it.copy(audio = v) } }
        Choice(R.string.set_audio_bitrate, s.audioBitrateKbps, listOf(64, 96, 128, 192, 256).map { it to stringResource(R.string.kbps_value, it) }) { v -> set { it.copy(audioBitrateKbps = v) } }
        if (s.audio.usesMic) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(stringResource(R.string.set_mic_gain) + "  ×" + "%.1f".format(s.micGain))
                Slider(s.micGain, onValueChange = { v -> set { it.copy(micGain = (v * 10).toInt() / 10f) } }, valueRange = 0.5f..2.5f)
            }
        }

        Section(R.string.section_controls)
        Choice(R.string.set_countdown, s.countdown, listOf(0 to stringResource(R.string.off)) + listOf(3, 5, 10).map { it to stringResource(R.string.seconds_value, it) }) { v -> set { it.copy(countdown = v) } }
        Toggle(R.string.set_bubble, s.showBubble) { v -> set { it.copy(showBubble = v) } }
        Toggle(R.string.set_hide_app, s.hideAppOnStart) { v -> set { it.copy(hideAppOnStart = v) } }
        Toggle(R.string.set_shake, s.shakeToStop, note = stringResource(R.string.shake_hint)) { v -> set { it.copy(shakeToStop = v) } }
        Toggle(R.string.set_screen_off, s.stopOnScreenOff) { v -> set { it.copy(stopOnScreenOff = v) } }
        Toggle(R.string.set_touches, s.showTouches) { v ->
            set { it.copy(showTouches = v) }
            if (v && ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) touchesHelp = true
        }
        Toggle(R.string.set_facecam, s.facecam, note = stringResource(R.string.facecam_hint)) { v -> set { it.copy(facecam = v) } }
        Column(Modifier.fillMaxWidth().clickable {
            if (Build.VERSION.SDK_INT >= 33) requestAddTile(ctx) else set { it.copy(tileAdded = false) }
        }.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Text(stringResource(R.string.tile_card_title), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(if (Build.VERSION.SDK_INT >= 33) R.string.tile_card_text else R.string.tile_card_manual),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Section(R.string.section_app)
        Choice(R.string.set_language, s.language, listOf("" to stringResource(R.string.lang_system), "en" to "English", "ar" to "العربية")) { v ->
            set { it.copy(language = v) }
            applyLanguage(v)
        }
        Row(Modifier.fillMaxWidth().clickable { onAbout() }.padding(16.dp)) {
            Text(stringResource(R.string.about), style = MaterialTheme.typography.bodyLarge)
        }
    }

    if (touchesHelp) {
        AlertDialog(
            onDismissRequest = { touchesHelp = false },
            title = { Text(stringResource(R.string.set_touches)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.touches_help))
                    SelectionContainer { Text(ShowTouches.ADB_COMMAND, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    touchesHelp = false
                    runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                }) { Text(stringResource(R.string.open_dev_options)) }
            },
            dismissButton = { TextButton(onClick = { touchesHelp = false }) { Text(stringResource(R.string.ok)) } },
        )
    }
}

@Composable
private fun Section(title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun Toggle(title: Int, value: Boolean, note: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Switch(value, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> Choice(title: Int, value: T, options: List<Pair<T, String>>, note: String? = null, onChange: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = options.firstOrNull { it.first == value }?.second ?: options.first().second
    Column(Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(title)) },
            text = {
                Column {
                    options.forEach { (v, l) ->
                        Row(
                            Modifier.fillMaxWidth().selectable(v == value) { onChange(v); open = false }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = v == value, onClick = null)
                            Text(l, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
fun AppIcon(size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size / 4).dp))) {
        Image(painterResource(R.drawable.ic_launcher_background), null, Modifier.fillMaxSize())
        Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.fillMaxSize())
    }
}

@Composable
fun AboutScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(112)
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.core_version, runCatching { NativeCore.version() }.getOrDefault("?")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        HorizontalDivider()
        Text(stringResource(R.string.made_by), style = MaterialTheme.typography.titleMedium)
        Button(onClick = { openWebsite(ctx) }) { Text(stringResource(R.string.open_website)) }
        Text(stringResource(R.string.privacy), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun openWebsite(ctx: Context) {
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://quantum-billing.com"))) }
}
