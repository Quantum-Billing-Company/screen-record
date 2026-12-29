package com.quantumbilling.screenrecorder.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import java.io.File

data class MediaItem(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val dateMs: Long,
    val isVideo: Boolean,
    val mime: String,
)

/** Recordings and screenshots saved by this app, through MediaStore. */
object Recordings {
    const val FOLDER = "QuantumRecorder"

    private fun videoCollection(): Uri =
        if (Build.VERSION.SDK_INT >= 29) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    private fun imageCollection(): Uri =
        if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        else MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    /** Creates a pending entry and returns its Uri. */
    fun createVideo(ctx: Context, displayName: String): Uri? = create(ctx, videoCollection(), displayName, "video/mp4", Environment.DIRECTORY_MOVIES)

    fun createImage(ctx: Context, displayName: String, mime: String): Uri? = create(ctx, imageCollection(), displayName, mime, Environment.DIRECTORY_PICTURES)

    private fun create(ctx: Context, collection: Uri, name: String, mime: String, dir: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val folder = File(Environment.getExternalStoragePublicDirectory(dir), FOLDER).apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.MediaColumns.DATA, File(folder, name).absolutePath)
            }
        }
        return runCatching { ctx.contentResolver.insert(collection, values) }.getOrNull()
    }

    /** Marks a pending entry as finished so it shows in the gallery. */
    fun publish(ctx: Context, uri: Uri, durationMs: Long = 0) {
        val values = ContentValues()
        if (Build.VERSION.SDK_INT >= 29) values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (durationMs > 0) values.put(MediaStore.Video.VideoColumns.DURATION, durationMs)
        if (values.size() > 0) runCatching { ctx.contentResolver.update(uri, values, null, null) }
    }

    fun delete(ctx: Context, uri: Uri): Boolean = runCatching { ctx.contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)

    fun rename(ctx: Context, item: MediaItem, newBaseName: String): Boolean {
        val ext = item.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newBaseName + ext) }
        return runCatching { ctx.contentResolver.update(item.uri, values, null, null) > 0 }.getOrDefault(false)
    }

    fun listVideos(ctx: Context): List<MediaItem> = list(ctx, videoCollection(), true)

    fun listImages(ctx: Context): List<MediaItem> = list(ctx, imageCollection(), false)

    private fun list(ctx: Context, collection: Uri, video: Boolean): List<MediaItem> {
        val cols = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        if (video) cols += MediaStore.Video.VideoColumns.DURATION
        val (selection, args) = if (Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf("%/$FOLDER/%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/$FOLDER/%")
        }
        val out = mutableListOf<MediaItem>()
        runCatching {
            ctx.contentResolver.query(collection, cols.toTypedArray(), selection, args, "${MediaStore.MediaColumns.DATE_ADDED} DESC")?.use { c ->
                val id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val date = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val mime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val dur = if (video) c.getColumnIndex(MediaStore.Video.VideoColumns.DURATION) else -1
                while (c.moveToNext()) {
                    out += MediaItem(
                        uri = ContentUris.withAppendedId(collection, c.getLong(id)),
                        name = c.getString(name) ?: "",
                        sizeBytes = c.getLong(size),
                        durationMs = if (dur >= 0) c.getLong(dur) else 0,
                        dateMs = c.getLong(date) * 1000,
                        isVideo = video,
                        mime = c.getString(mime) ?: if (video) "video/mp4" else "image/png",
                    )
                }
            }
        }
        return out
    }

    fun thumbnail(ctx: Context, item: MediaItem, px: Int = 320): Bitmap? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(item.uri, Size(px, px), null)
        } else if (item.isVideo) {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(ctx, item.uri)
                    getFrameAtTime(0)
                } finally {
                    release()
                }
            }
        } else {
            ctx.contentResolver.openInputStream(item.uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = 4 })
            }
        }
    }.getOrNull()
}
