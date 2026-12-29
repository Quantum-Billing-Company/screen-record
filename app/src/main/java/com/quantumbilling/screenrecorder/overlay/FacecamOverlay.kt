package com.quantumbilling.screenrecorder.overlay

import android.content.Context
import android.graphics.Outline
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner

/** Round camera bubble (front camera by default) that shows in the video. */
class FacecamOverlay(private val ctx: Context, private val owner: LifecycleOwner) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var provider: ProcessCameraProvider? = null
    private var front = true
    private val sizes = intArrayOf(120, 170, 230)
    private var sizeIndex = 1
    val isShowing get() = root != null

    fun show() {
        if (root != null) return
        val preview = PreviewView(ctx).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        val frame = FrameLayout(ctx).apply {
            addView(preview)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
            }
            clipToOutline = true
            elevation = ctx.dp(4).toFloat()
        }
        val s = ctx.dp(sizes[sizeIndex])
        val p = overlayParams(s, s).apply {
            x = ctx.resources.displayMetrics.widthPixels - s - ctx.dp(16)
            y = ctx.resources.displayMetrics.heightPixels - s - ctx.dp(120)
        }
        runCatching { wm.addView(frame, p) }.onSuccess {
            root = frame
            params = p
            makeDraggable(frame, frame, wm, p, onTap = { resize() }, onLongPress = { front = !front; bind(preview) })
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                provider = runCatching { future.get() }.getOrNull()
                bind(preview)
            }, ContextCompat.getMainExecutor(ctx))
        }
    }

    private fun bind(view: PreviewView) {
        val cp = provider ?: return
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
        runCatching {
            cp.unbindAll()
            cp.bindToLifecycle(owner, selector, preview)
        }.onFailure {
            if (front) { // no front camera: try the back one
                front = false
                runCatching { cp.unbindAll(); cp.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview) }
            }
        }
    }

    private fun resize() {
        val r = root ?: return
        val p = params ?: return
        sizeIndex = (sizeIndex + 1) % sizes.size
        val s = ctx.dp(sizes[sizeIndex])
        p.width = s
        p.height = s
        runCatching { wm.updateViewLayout(r, p) }
        r.invalidateOutline()
    }

    fun hide() {
        runCatching { provider?.unbindAll() }
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
    }
}
