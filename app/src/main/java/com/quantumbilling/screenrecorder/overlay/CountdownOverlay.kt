package com.quantumbilling.screenrecorder.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.quantumbilling.screenrecorder.R

/** Full-screen countdown before recording. Tap anywhere to start now. */
class CountdownOverlay(private val ctx: Context, private val onSkip: () -> Unit, private val onCancel: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    private var number: TextView? = null

    fun show(seconds: Int) {
        if (root != null) return
        val label = TextView(ctx).apply {
            text = ctx.getString(R.string.countdown_starting)
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
        }
        val num = TextView(ctx).apply {
            text = seconds.toString()
            setTextColor(Color.WHITE)
            textSize = 120f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        val hint = TextView(ctx).apply {
            text = ctx.getString(R.string.countdown_tap)
            setTextColor(0xCCFFFFFF.toInt())
            textSize = 16f
            gravity = Gravity.CENTER
        }
        val cancel = Button(ctx).apply {
            text = ctx.getString(R.string.cancel)
            setOnClickListener { onCancel() }
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(label)
            addView(num)
            addView(hint)
            addView(cancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ctx.dp(32)
                gravity = Gravity.CENTER_HORIZONTAL
            })
        }
        val frame = FrameLayout(ctx).apply {
            setBackgroundColor(0x99000000.toInt())
            addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            setOnClickListener { onSkip() }
        }
        val p = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        runCatching { wm.addView(frame, p) }.onSuccess {
            root = frame
            number = num
        }
    }

    fun update(seconds: Int) {
        val n = number ?: return
        n.text = seconds.toString()
        n.scaleX = 1.4f; n.scaleY = 1.4f; n.alpha = 0.4f
        n.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(350).start()
    }

    fun hide() {
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
        number = null
    }
}
