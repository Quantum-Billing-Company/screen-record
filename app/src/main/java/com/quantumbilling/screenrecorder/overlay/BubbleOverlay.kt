package com.quantumbilling.screenrecorder.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.quantumbilling.screenrecorder.R

/**
 * Floating control while recording: a small chip with the timer that opens
 * into a row of buttons. Drag it anywhere; it snaps to the nearest side.
 */
class BubbleOverlay(private val ctx: Context, private val listener: Listener) {
    interface Listener {
        fun onStop()
        fun onTogglePause()
        fun onScreenshot()
        fun onDraw()
        fun onFacecam()
        fun onToggleMic()
    }

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private lateinit var time: TextView
    private lateinit var dot: View
    private lateinit var menu: LinearLayout
    private lateinit var pauseBtn: ImageButton
    private lateinit var micBtn: ImageButton
    private var expanded = false
    var hasMic = false

    fun show() {
        if (root != null) return
        dot = View(ctx).apply { setBackgroundResource(R.drawable.bg_dot) }
        time = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.MONOSPACE
            text = "0:00"
        }
        val chip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = ctx.dp(10)
            setPadding(p, ctx.dp(8), p, ctx.dp(8))
            addView(dot, LinearLayout.LayoutParams(ctx.dp(12), ctx.dp(12)).apply { marginEnd = ctx.dp(6) })
            addView(time)
        }
        pauseBtn = ctx.iconButton(R.drawable.ic_pause, R.string.pause) { listener.onTogglePause() }
        micBtn = ctx.iconButton(R.drawable.ic_mic, R.string.mic_on) { listener.onToggleMic() }
        menu = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            addView(ctx.iconButton(R.drawable.ic_stop, R.string.stop, 0xFFFF6B6B.toInt()) { listener.onStop() })
            addView(pauseBtn)
            addView(ctx.iconButton(R.drawable.ic_screenshot, R.string.screenshot) { collapse(); listener.onScreenshot() })
            addView(ctx.iconButton(R.drawable.ic_brush, R.string.draw) { collapse(); listener.onDraw() })
            addView(ctx.iconButton(R.drawable.ic_face, R.string.facecam) { listener.onFacecam() })
            addView(micBtn)
        }
        micBtn.visibility = if (hasMic) View.VISIBLE else View.GONE
        val layout = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_bubble)
            alpha = 0.85f
            addView(chip)
            addView(menu)
        }
        val p = overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT).apply {
            x = 0
            y = ctx.resources.displayMetrics.heightPixels / 3
        }
        runCatching { wm.addView(layout, p) }.onSuccess {
            root = layout
            params = p
            makeDraggable(chip, layout, wm, p, onTap = { toggle() }, onDrop = { snap() })
        }
    }

    private fun toggle() {
        expanded = !expanded
        menu.visibility = if (expanded) View.VISIBLE else View.GONE
        root?.alpha = if (expanded) 1f else 0.85f
    }

    private fun collapse() {
        if (expanded) toggle()
    }

    private fun snap() {
        val r = root ?: return
        val p = params ?: return
        val screenW = ctx.resources.displayMetrics.widthPixels
        p.x = if (p.x + r.width / 2 < screenW / 2) 0 else screenW - r.width
        p.y = p.y.coerceIn(0, ctx.resources.displayMetrics.heightPixels - r.height)
        runCatching { wm.updateViewLayout(r, p) }
    }

    fun update(text: String, paused: Boolean, micMuted: Boolean) {
        if (root == null) return
        time.text = text
        dot.alpha = if (paused) 0.3f else 1f
        pauseBtn.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseBtn.contentDescription = ctx.getString(if (paused) R.string.resume else R.string.pause)
        micBtn.setImageResource(if (micMuted) R.drawable.ic_mic_off else R.drawable.ic_mic)
        micBtn.contentDescription = ctx.getString(if (micMuted) R.string.mic_off else R.string.mic_on)
    }

    /** Hides the bubble for a moment (for screenshots). */
    fun setVisible(visible: Boolean) {
        root?.visibility = if (visible) View.VISIBLE else View.INVISIBLE
    }

    fun hide() {
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
        expanded = false
    }
}
