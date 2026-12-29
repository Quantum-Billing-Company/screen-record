package com.quantumbilling.screenrecorder.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.MediaItem
import com.quantumbilling.screenrecorder.data.Recordings
import com.quantumbilling.screenrecorder.record.RecorderState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(modifier: Modifier) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    val reload = remember { mutableIntStateOf(0) }
    val lastSaved by RecorderState.lastSaved.collectAsState()
    LifecycleResumeEffect(Unit) {
        reload.intValue++
        onPauseOrDispose { }
    }
    LaunchedEffect(tab, reload.intValue, lastSaved) {
        items = withContext(Dispatchers.IO) { if (tab == 0) Recordings.listVideos(ctx) else Recordings.listImages(ctx) }
    }
    var renaming by remember { mutableStateOf<MediaItem?>(null) }
    var deleting by remember { mutableStateOf<MediaItem?>(null) }
    val deleteRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) reload.intValue++
    }

    Column(modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            Tab(tab == 0, onClick = { tab = 0 }, text = { Text(stringResource(R.string.library_videos)) })
            Tab(tab == 1, onClick = { tab = 1 }, text = { Text(stringResource(R.string.library_shots)) })
        }
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.library_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(items, key = { it.uri.toString() }) { item ->
                    MediaRow(
                        item,
                        onPlay = { open(ctx, item) },
                        onEdit = { ctx.startActivity(Intent(ctx, EditorActivity::class.java).setData(item.uri)) },
                        onShare = { share(ctx, item) },
                        onRename = { renaming = item },
                        onDelete = { deleting = item },
                    )
                }
            }
        }
    }

    renaming?.let { item ->
        var name by remember(item) { mutableStateOf(item.name.substringBeforeLast('.')) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text(stringResource(R.string.rename_title)) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.name_hint)) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    Recordings.rename(ctx, item, NativeCore.sanitizeName(name))
                    renaming = null
                    reload.intValue++
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text(stringResource(R.string.delete_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    if (!Recordings.delete(ctx, item.uri) && Build.VERSION.SDK_INT >= 30) {
                        // Not ours any more (for example after a reinstall): ask Android.
                        val pi = MediaStore.createDeleteRequest(ctx.contentResolver, listOf(item.uri))
                        deleteRequest.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    }
                    reload.intValue++
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun MediaRow(item: MediaItem, onPlay: () -> Unit, onEdit: () -> Unit, onShare: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val thumb by produceState<Bitmap?>(null, item.uri) { value = withContext(Dispatchers.IO) { Recordings.thumbnail(ctx, item) } }
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().clickable { onPlay() }) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 72.dp, height = 96.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                thumb?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                if (item.isVideo) Icon(Icons.Filled.PlayArrow, null, tint = androidx.compose.ui.graphics.Color.White)
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = if (item.isVideo) stringResource(R.string.size_duration, formatSize(item.sizeBytes), NativeCore.formatDuration(item.durationMs)) else formatSize(item.sizeBytes)
                Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(DateFormat.getMediumDateFormat(ctx).format(item.dateMs) + " " + DateFormat.getTimeFormat(ctx).format(item.dateMs),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, null) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.play)) }, leadingIcon = { Icon(Icons.Filled.PlayArrow, null) }, onClick = { menu = false; onPlay() })
                    if (item.isVideo) DropdownMenuItem(text = { Text(stringResource(R.string.trim) + " / GIF") }, leadingIcon = { Icon(Icons.Filled.ContentCut, null) }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.share)) }, leadingIcon = { Icon(Icons.Filled.Share, null) }, onClick = { menu = false; onShare() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

fun open(ctx: Context, item: MediaItem) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { ctx.startActivity(i) }.onFailure {
        if (item.isVideo) ctx.startActivity(Intent(ctx, EditorActivity::class.java).setData(item.uri))
    }
}

fun share(ctx: Context, item: MediaItem) {
    val send = Intent(Intent.ACTION_SEND).setType(item.mime).putExtra(Intent.EXTRA_STREAM, item.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(send, ctx.getString(R.string.share)))
}
