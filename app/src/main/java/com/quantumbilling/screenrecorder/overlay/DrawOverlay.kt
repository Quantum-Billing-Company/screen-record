package com.quantumbilling.screenrecorder.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.quantumbilling.screenrecorder.R

/** Full-screen pen layer drawn on top of everything, so it is recorded. */
class DrawOverlay(private val ctx: Context, private val onClosed: () -> Unit) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var root: FrameLayout? = null
    val isShowing get() = root != null

    private val colors = intArrayOf(0xFFE53935.toInt(), 0xFFF5B942.toInt(), 0xFF43A047.toInt(), 0xFF1E88E5.toInt(), Color.WHITE, Color.BLACK)
    private val widths = floatArrayOf(6f, 12f, 24f)

    fun show() {
        if (root != null) return
        val canvas = DrawView(ctx).apply {
            color = colors[0]
            strokeWidth = ctx.dp(1) * widths[0]
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_bubble)
            val p = ctx.dp(6)
            setPadding(p * 2, p, p * 2, p)
        }
        colors.forEach { c ->
            val swatch = View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    setStroke(ctx.dp(2), Color.WHITE)
                }
                setOnClickListener { canvas.color = c }
            }
            bar.addView(swatch, LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28)).apply { marginEnd = ctx.dp(8) })
        }
        var widthIndex = 0
        bar.addView(ctx.iconButton(R.drawable.ic_brush, R.string.draw) {
            widthIndex = (widthIndex + 1) % widths.size
            canvas.strokeWidth = ctx.dp(1) * widths[widthIndex]
        })
        bar.addView(ctx.iconButton(R.drawable.ic_undo, R.string.cancel) { canvas.undo() })
        bar.addView(ctx.iconButton(R.drawable.ic_delete, R.string.delete) { canvas.clear() })
        bar.addView(ctx.iconButton(R.drawable.ic_close, R.string.close) { hide(); onClosed() })

        val frame = FrameLayout(ctx).apply {
            addView(canvas, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(bar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = ctx.dp(48)
            })
        }
        val p = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        runCatching { wm.addView(frame, p) }.onSuccess { root = frame }
    }

    fun hide() {
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
    }

    private class Stroke(val path: Path, val paint: Paint)

    private class DrawView(ctx: Context) : View(ctx) {
        var color = Color.RED
        var strokeWidth = 12f
        private val strokes = mutableListOf<Stroke>()
        private var current: Stroke? = null

        fun undo() {
            if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
            invalidate()
        }

        fun clear() {
            strokes.clear()
            invalidate()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked != MotionEvent.ACTION_MOVE) android.util.Log.d("QRecDraw", "touch ${e.actionMasked} at ${e.x},${e.y}")
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        this.color = this@DrawView.color
                        this.strokeWidth = this@DrawView.strokeWidth
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                    }
                    val s = Stroke(Path().apply { moveTo(e.x, e.y) }, paint)
                    strokes += s
                    current = s
                }
                MotionEvent.ACTION_MOVE -> {
                    current?.path?.let { p ->
                        for (i in 0 until e.historySize) p.lineTo(e.getHistoricalX(i), e.getHistoricalY(i))
                        p.lineTo(e.x, e.y)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> current = null
            }
            invalidate()
            return true
        }

        override fun onDraw(canvas: Canvas) {
            strokes.forEach { canvas.drawPath(it.path, it.paint) }
        }
    }
}
