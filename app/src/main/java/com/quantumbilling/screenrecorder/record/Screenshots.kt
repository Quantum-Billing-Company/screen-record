package com.quantumbilling.screenrecorder.record

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.net.Uri
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.Recordings
import java.util.TimeZone

object Screenshots {
    fun imageToBitmap(image: Image, width: Int, height: Int): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * width
        val padded = Bitmap.createBitmap(width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        return if (padded.width == width) padded else Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
    }

    fun save(ctx: Context, bitmap: Bitmap): Uri? {
        val name = fileStem("Screenshot") + ".png"
        val uri = Recordings.createImage(ctx, name, "image/png") ?: return null
        val ok = runCatching {
            ctx.contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: false
        }.getOrDefault(false)
        return if (ok) {
            Recordings.publish(ctx, uri)
            uri
        } else {
            Recordings.delete(ctx, uri)
            null
        }
    }

    fun fileStem(prefix: String): String {
        val now = System.currentTimeMillis()
        val offset = TimeZone.getDefault().getOffset(now) / 1000
        return NativeCore.fileStem(prefix, now / 1000, offset)
    }
}
