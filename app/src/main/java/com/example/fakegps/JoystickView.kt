package com.example.fakegps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * 简易摇杆：向上推 = 向北（纬度增加），向右推 = 向东（经度增加）。
 * onMove 回调归一化方向 (nx, ny ∈ [-1,1]) 与是否处于激活状态。
 */
class JoystickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    var onMove: ((nx: Float, ny: Float, active: Boolean) -> Unit)? = null

    private val basePaint = Paint().apply {
        color = Color.argb(110, 60, 60, 60)
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint().apply {
        color = Color.argb(180, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val knobPaint = Paint().apply {
        color = Color.argb(220, 33, 150, 243)
        style = Paint.Style.FILL
    }

    private var cx = 0f
    private var cy = 0f
    private var radius = 0f
    private var kx = 0f
    private var ky = 0f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cx = w / 2f
        cy = h / 2f
        radius = (kotlin.math.min(w, h) / 2f) * 0.92f
        kx = cx
        ky = cy
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawCircle(cx, cy, radius, basePaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
        canvas.drawCircle(kx, ky, radius * 0.34f, knobPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                val dx = event.x - cx
                val dy = event.y - cy
                val dist = hypot(dx, dy)
                val clamped = if (dist > radius) radius else dist
                val ang = kotlin.math.atan2(dy.toDouble(), dx.toDouble())
                kx = cx + cos(ang).toFloat() * clamped
                ky = cy + sin(ang).toFloat() * clamped
                val nx = (kx - cx) / radius
                val ny = -((ky - cy) / radius) // 向上为正（北）
                onMove?.invoke(nx, ny, true)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                kx = cx
                ky = cy
                onMove?.invoke(0f, 0f, false)
                invalidate()
            }
        }
        return true
    }
}
