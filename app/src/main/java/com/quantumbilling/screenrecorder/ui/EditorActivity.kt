package com.quantumbilling.screenrecorder.ui

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem as Media3Item
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.Recordings
import com.quantumbilling.screenrecorder.record.Screenshots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/** Plays a recording and saves a trimmed copy or an animated GIF of a part. */
class EditorActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only open our own recordings from MediaStore.
        val uri = intent.data?.takeIf { it.scheme == "content" && it.authority == "media" } ?: return finish()
        setContent { QRecTheme { EditorScreen(uri) { finish() } } }
    }
}

private data class VideoInfo(val durationMs: Long, val width: Int, val height: Int)

private fun readInfo(ctx: android.content.Context, uri: Uri): VideoInfo = runCatching {
    MediaMetadataRetriever().run {
        try {
            setDataSource(ctx, uri)
            val d = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
            var w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            VideoInfo(d, w, h)
        } finally {
            release()
        }
    }
}.getOrDefault(VideoInfo(0, 0, 0))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorScreen(uri: Uri, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val info = remember(uri) { readInfo(ctx, uri) }
    val player = remember {
        ExoPlayer.Builder(ctx).build().apply {
            setMediaItem(Media3Item.fromUri(uri))
            prepare()
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    val dur = info.durationMs.coerceAtLeast(1).toFloat()
    var range by remember { mutableStateOf(0f..dur) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var message by remember { mutableStateOf<String?>(null) }
    var gifWidth by remember { mutableIntStateOf(480) }
    var gifFps by remember { mutableIntStateOf(10) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.editor_title)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) } },
        )
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val aspect = if (info.width > 0 && info.height > 0) info.width.toFloat() / info.height else 9f / 16f
            AndroidView(
                factory = { PlayerView(it).apply { this.player = player } },
                modifier = Modifier.fillMaxWidth().aspectRatio(aspect.coerceIn(0.45f, 2.2f)),
            )
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.trim), style = MaterialTheme.typography.titleMedium)
                    RangeSlider(value = range, onValueChange = {
                        if (it.start != range.start) player.seekTo(it.start.toLong()) else player.seekTo(it.endInclusive.toLong())
                        range = it
                    }, valueRange = 0f..dur, enabled = !busy)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.trim_start, NativeCore.formatDuration(range.start.toLong())))
                        Text(stringResource(R.string.trim_end, NativeCore.formatDuration(range.endInclusive.toLong())))
                    }
                    Text(stringResource(R.string.trim_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(enabled = !busy, onClick = {
                        busy = true
                        message = null
                        scope.launch {
                            val name = withContext(Dispatchers.IO) { saveTrim(ctx, uri, range.start.toLong() * 1000, range.endInclusive.toLong() * 1000) }
                            message = name?.let { ctx.getString(R.string.saved_as, it) } ?: ctx.getString(R.string.op_failed)
                            busy = false
                        }
                    }) { Text(stringResource(R.string.save_trim)) }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.export_gif), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.gif_width))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(320, 480, 640).forEach { w -> FilterChip(gifWidth == w, onClick = { gifWidth = w }, label = { Text("$w px") }) }
                    }
                    Text(stringResource(R.string.gif_fps))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(5, 10, 15).forEach { f -> FilterChip(gifFps == f, onClick = { gifFps = f }, label = { Text(stringResource(R.string.fps_value, f)) }) }
                    }
                    if (range.endInclusive - range.start > 20_000) {
                        Text(stringResource(R.string.gif_long), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedButton(enabled = !busy && info.width > 0, onClick = {
                        busy = true
                        message = null
                        progress = 0f
                        scope.launch {
                            val name = withContext(Dispatchers.IO) {
                                exportGif(ctx, uri, info, range.start.toLong(), range.endInclusive.toLong(), gifWidth, gifFps) { progress = it }
                            }
                            message = name?.let { ctx.getString(R.string.saved_as, it) } ?: ctx.getString(R.string.op_failed)
                            busy = false
                        }
                    }) { Text(stringResource(R.string.export_gif)) }
                }
            }
            if (busy) {
                Text(stringResource(R.string.working))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }
    }
}

private fun saveTrim(ctx: android.content.Context, src: Uri, startUs: Long, endUs: Long): String? {
    val name = Screenshots.fileStem("Trim") + ".mp4"
    val out = Recordings.createVideo(ctx, name) ?: return null
    var ok = false
    var durUs = -1L
    runCatching {
        ctx.contentResolver.openFileDescriptor(src, "r")?.use { input ->
            ctx.contentResolver.openFileDescriptor(out, "rw")?.use { output ->
                durUs = NativeCore.trim(input.fd, output.fd, startUs, endUs, true)
                ok = durUs > 0
            }
        }
    }
    return if (ok) {
        Recordings.publish(ctx, out, durUs / 1000)
        name
    } else {
        Recordings.delete(ctx, out)
        null
    }
}

private fun exportGif(
    ctx: android.content.Context, src: Uri, info: VideoInfo, startMs: Long, endMs: Long, width: Int, fps: Int, onProgress: (Float) -> Unit,
): String? {
    val w = minOf(width, info.width).let { it / 2 * 2 }
    val h = (w.toLong() * info.height / info.width).toInt().let { it / 2 * 2 }.coerceAtLeast(2)
    val name = Screenshots.fileStem("GIF") + ".gif"
    val out = Recordings.createImage(ctx, name, "image/gif") ?: return null
    val retriever = MediaMetadataRetriever()
    var ok = false
    runCatching {
        retriever.setDataSource(ctx, src)
        ctx.contentResolver.openFileDescriptor(out, "w")?.use { pfd ->
            val gif = NativeCore.gifBegin(pfd.fd, w, h, 100 / fps, true)
            if (gif != 0L) {
                val stepUs = 1_000_000L / fps
                val startUs = startMs * 1000
                val endUs = endMs * 1000
                val buf = ByteBuffer.allocate(w * h * 4)
                var t = startUs
                var frames = 0
                while (t <= endUs) {
                    val frame: Bitmap? = if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
                    } else {
                        retriever.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST)
                    }
                    if (frame != null) {
                        val scaled = if (frame.width == w && frame.height == h && frame.config == Bitmap.Config.ARGB_8888) frame
                        else Bitmap.createScaledBitmap(frame.copy(Bitmap.Config.ARGB_8888, false), w, h, true)
                        buf.clear()
                        scaled.copyPixelsToBuffer(buf)
                        if (NativeCore.gifAddFrame(gif, buf.array())) frames++
                        if (scaled !== frame) scaled.recycle()
                        frame.recycle()
                    }
                    onProgress(((t - startUs).toFloat() / (endUs - startUs).coerceAtLeast(1)).coerceIn(0f, 1f))
                    t += stepUs
                }
                ok = NativeCore.gifEnd(gif) > 0 && frames > 0
            }
        }
    }
    retriever.release()
    return if (ok) {
        Recordings.publish(ctx, out)
        name
    } else {
        Recordings.delete(ctx, out)
        null
    }
}
