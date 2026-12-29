package com.quantumbilling.screenrecorder.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import kotlin.math.abs

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

fun canDrawOverlays(ctx: Context) = Settings.canDrawOverlays(ctx)

fun overlayParams(width: Int, height: Int, touchable: Boolean = true): WindowManager.LayoutParams =
    WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

fun Context.iconButton(icon: Int, desc: Int, tint: Int = Color.WHITE, onClick: () -> Unit): ImageButton =
    ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(tint)
        contentDescription = getString(desc)
        background = null
        val p = dp(8)
        setPadding(p, p, p, p)
        setOnClickListener { onClick() }
    }

/**
 * Lets an overlay window be dragged by any view inside it. Calls [onTap] for
 * a short touch that didn't move, and [onLongPress] for a long still touch.
 */
@SuppressLint("ClickableViewAccessibility")
fun makeDraggable(
    handle: View,
    window: View,
    wm: WindowManager,
    params: WindowManager.LayoutParams,
    onTap: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    onDrop: (() -> Unit)? = null,
) {
    var downX = 0f
    var downY = 0f
    var startX = 0
    var startY = 0
    var moved = false
    var downTime = 0L
    val slop = handle.context.dp(8)
    handle.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                startX = params.x; startY = params.y
                moved = false
                downTime = e.eventTime
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val dy = e.rawY - downY
                if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                if (moved) {
                    params.x = startX + dx.toInt()
                    params.y = startY + dy.toInt()
                    runCatching { wm.updateViewLayout(window, params) }
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    if (onLongPress != null && e.eventTime - downTime > 500) onLongPress() else onTap()
                } else onDrop?.invoke()
                true
            }
            else -> false
        }
    }
}
