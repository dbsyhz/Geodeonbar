package com.limbus.giftoverlay.util

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * 번호 자물쇠 다이얼처럼 위아래로 굴려 숫자를 고르는 칸.
 *
 * 가운데 창에 지금 값이 보이고, 위에 하나 큰 수, 아래에 하나 작은 수가 흐리게
 * 보인다. 아래로 끌면 위의 큰 수가 내려와 값이 오르고, 위로 끌면 내린다.
 * 위·아래 칸을 톡 눌러도 한 칸씩 움직인다. 한 칸 넘어갈 때마다 다른 버튼과
 * 같은 KEYBOARD_TAP 진동을 준다.
 *
 * 값을 바꿔도 되는지는 [canChange] 가 정한다(합 6 제한 등). 막히면 그 방향으로
 * 조금만 밀리고 놓으면 제자리로 돌아온다.
 */
class SkillDialView(context: Context) : View(context) {

    var value: Int = 0
        private set
    var minValue = 0
    var maxValue = 6

    /** false 면 '-' 만 흐리게 보이고 만져도 움직이지 않는다. */
    var active: Boolean = true
        set(v) { field = v; invalidate() }

    /** 숫자 색. 합이 맞지 않으면 붉게 칠하는 데 쓴다. */
    var valueColor: Int = Color.parseColor("#FFF4CC")
        set(v) { field = v; invalidate() }

    var canChange: (from: Int, to: Int) -> Boolean = { _, _ -> true }
    var onValueChanged: (Int) -> Unit = {}

    var typeface: Typeface? = null
        set(v) { field = v; textPaint.typeface = v; invalidate() }

    private val density = resources.displayMetrics.density
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = Color.parseColor("#B07C28")
    }
    private val windowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = Color.parseColor("#88FFD97D")
    }
    private val body = RectF()

    /** 손가락을 따라 밀린 거리(px). 양수면 아래로 밀렸다. */
    private var drag = 0f
    private var downY = 0f
    private var lastY = 0f
    private var moved = false
    private var settle: ValueAnimator? = null

    fun setValue(v: Int) {
        value = v.coerceIn(minValue, maxValue)
        drag = 0f
        invalidate()
    }

    private val rowH: Float get() = height / 3f

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = density / 2f
        body.set(inset, inset, w - inset, h - inset)
        // 둥근 원통처럼 위아래는 어둡고 가운데가 밝다
        bodyPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                Color.parseColor("#FF0B0806"),
                Color.parseColor("#FF3A2A17"),
                Color.parseColor("#FF0B0806")
            ),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        textPaint.textSize = h / 3f * 0.72f
    }

    override fun onDraw(canvas: Canvas) {
        val r = 3f * density
        canvas.drawRoundRect(body, r, r, bodyPaint)

        val cx = width / 2f
        val cy = height / 2f
        val baseline = -(textPaint.ascent() + textPaint.descent()) / 2f
        if (!active) {
            textPaint.color = Color.parseColor("#5C4E38")
            canvas.drawText("-", cx, cy + baseline, textPaint)
        } else {
            canvas.save()
            canvas.clipRect(body)
            for (n in (value - 2)..(value + 2)) {
                if (n < minValue || n > maxValue) continue
                // 큰 수가 위에 있다
                val y = cy - (n - value) * rowH + drag
                val dist = abs(y - cy) / rowH
                if (dist > 1.6f) continue
                textPaint.color = valueColor
                textPaint.alpha = (255 * (1f - dist * 0.62f)).toInt().coerceIn(40, 255)
                canvas.drawText(n.toString(), cx, y + baseline, textPaint)
            }
            canvas.restore()
            textPaint.alpha = 255
        }

        // 가운데 창
        canvas.drawLine(body.left + r, cy - rowH / 2f, body.right - r, cy - rowH / 2f, windowPaint)
        canvas.drawLine(body.left + r, cy + rowH / 2f, body.right - r, cy + rowH / 2f, windowPaint)
        canvas.drawRoundRect(body, r, r, edgePaint)
    }

    private fun step(dir: Int): Boolean {
        val to = value + dir
        if (to < minValue || to > maxValue || !canChange(value, to)) return false
        value = to
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        onValueChanged(value)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!active) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settle?.cancel()
                // 스크롤 목록이 세로 끌기를 가로채지 않게 한다
                parent?.requestDisallowInterceptTouchEvent(true)
                downY = event.y
                lastY = event.y
                moved = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - lastY
                lastY = event.y
                if (abs(event.y - downY) > 4 * density) moved = true
                drag += dy
                val half = rowH / 2f
                while (drag > half) {
                    if (step(+1)) drag -= rowH else { drag = half * 0.5f; break }
                }
                while (drag < -half) {
                    if (step(-1)) drag += rowH else { drag = -half * 0.5f; break }
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!moved && event.actionMasked == MotionEvent.ACTION_UP) {
                    // 위 칸(큰 수)을 누르면 올리고, 아래 칸을 누르면 내린다
                    when {
                        event.y < rowH -> step(+1)
                        event.y > rowH * 2 -> step(-1)
                    }
                    drag = 0f
                    invalidate()
                } else {
                    settleBack()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun settleBack() {
        settle?.cancel()
        settle = ValueAnimator.ofFloat(drag, 0f).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener { drag = it.animatedValue as Float; invalidate() }
            start()
        }
    }
}
