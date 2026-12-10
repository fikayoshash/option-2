package com.sidekick.chess

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Board square in screen pixels: left, top, side length. */
data class BoardRect(val x: Int, val y: Int, val s: Int)

/** Draws the suggested move as an arrow on top of the real board. Never touchable. */
class ArrowView(ctx: Context) : View(ctx) {
    var rect: BoardRect? = null
    /** r1, c1, r2, c2 in display coordinates (row 0 = top of the board on screen). */
    var arrow: IntArray? = null
    var mine: Boolean = true
    private val loc = IntArray(2)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val head = Path()

    override fun onDraw(canvas: Canvas) {
        val r = rect ?: return
        val a = arrow ?: return
        getLocationOnScreen(loc)
        val cell = r.s / 8f
        val x1 = r.x + (a[1] + 0.5f) * cell - loc[0]
        val y1 = r.y + (a[0] + 0.5f) * cell - loc[1]
        val x2 = r.x + (a[3] + 0.5f) * cell - loc[0]
        val y2 = r.y + (a[2] + 0.5f) * cell - loc[1]
        val color = if (mine) 0xDDFFB938.toInt() else 0xDD8CB4FF.toInt()
        val w = cell * 0.17f
        val hl = w * 2.6f
        val ang = atan2(y2 - y1, x2 - x1)
        val ex = x2 - cos(ang) * hl * 0.6f
        val ey = y2 - sin(ang) * hl * 0.6f
        paint.color = color
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = w
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(x1, y1, ex, ey, paint)
        head.reset()
        head.moveTo(x2, y2)
        head.lineTo(x2 - hl * cos(ang - 0.45f), y2 - hl * sin(ang - 0.45f))
        head.lineTo(x2 - hl * cos(ang + 0.45f), y2 - hl * sin(ang + 0.45f))
        head.close()
        paint.style = Paint.Style.FILL
        canvas.drawPath(head, paint)
    }
}

/** Full-screen helper where the user drags a square over the board. */
class FrameView(
    ctx: Context,
    initial: BoardRect?,
    screenW: Int,
    screenH: Int,
    private val done: (BoardRect?) -> Unit
) : FrameLayout(ctx) {

    private var bx: Float
    private var by: Float
    private var bs: Float
    private var sx = 0f
    private var sy = 0f
    private val loc = IntArray(2)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFB938.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f
    }
    private val grid = Paint().apply { color = 0x99FFB938.toInt(); strokeWidth = 1.5f }
    private val dim = Paint().apply { color = 0x22000000 }

    init {
        setWillNotDraw(false)
        if (initial != null) {
            bx = initial.x.toFloat(); by = initial.y.toFloat(); bs = initial.s.toFloat()
        } else {
            bs = screenW * 0.9f
            bx = (screenW - bs) / 2f
            by = (screenH - bs) / 2f
        }
        val d = resources.displayMetrics.density

        val hint = TextView(ctx).apply {
            text = "Drag a square so it sits exactly on the 8x8 board, then tap Done."
            setTextColor(Color.WHITE)
            setBackgroundColor(0xDD143638.toInt())
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), (8 * d).toInt())
            textSize = 14f
        }
        addView(
            hint,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP)
                .apply { topMargin = (48 * d).toInt() }
        )

        fun btn(label: String, f: () -> Unit): Button {
            val b = Button(ctx)
            b.text = label
            b.isAllCaps = false
            b.minWidth = 0
            b.minimumWidth = 0
            b.setOnClickListener { f(); invalidate() }
            return b
        }

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row1.addView(btn("\u25C0") { bx -= 3f })
        row1.addView(btn("\u25B6") { bx += 3f })
        row1.addView(btn("\u25B2") { by -= 3f })
        row1.addView(btn("\u25BC") { by += 3f })
        row1.addView(btn("\u2212") { bs -= 4f })
        row1.addView(btn("+") { bs += 4f })
        val row2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        row2.addView(btn("Cancel") { done(null) })
        row2.addView(btn("Done") { done(BoardRect(bx.roundToInt(), by.roundToInt(), bs.roundToInt())) })
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xDD143638.toInt())
        }
        bar.addView(row1)
        bar.addView(row2)
        addView(
            bar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
                .apply { bottomMargin = (40 * d).toInt() }
        )
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.drawPaint(dim)
        val l = bx - loc[0]
        val t = by - loc[1]
        for (i in 1 until 8) {
            canvas.drawLine(l + bs * i / 8, t, l + bs * i / 8, t + bs, grid)
            canvas.drawLine(l, t + bs * i / 8, l + bs, t + bs * i / 8, grid)
        }
        canvas.drawRect(l, t, l + bs, t + bs, line)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - sx
                val dy = e.rawY - sy
                val side = max(abs(dx), abs(dy))
                if (side > 20f) {
                    bs = side
                    bx = if (dx < 0) sx - side else sx
                    by = if (dy < 0) sy - side else sy
                    invalidate()
                }
            }
        }
        return true
    }
}
