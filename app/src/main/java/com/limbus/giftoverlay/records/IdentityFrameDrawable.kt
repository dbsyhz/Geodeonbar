package com.limbus.giftoverlay.records

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable

/**
 * 인격 그림 테두리.
 *
 * 앱의 다른 틀과 같은 금색 선(#B07C28)을 쓰되, 모서리를 둥글리지 않고
 * 45도로 잘라낸다. 둥근 모서리는 매끈한 쪽으로 가고 리벳은 지저분해지는데,
 * 모따기는 판금을 잘라 붙인 느낌이라 그 사이에 선다.
 *
 * 선 하나를 같은 색으로 두르면 평평해 보이므로, 위·왼쪽은 밝게 아래·오른쪽은
 * 어둡게 나눠 긋는다. 빛이 위에서 온다는 앱의 다른 틀과 같은 규칙이다.
 * 안쪽에는 어두운 선을 한 줄 더 둬서, 밝은 그림이 금색으로 번지지 않게 한다.
 */
class IdentityFrameDrawable(
    private val density: Float,
    /**
     * 잘라낸 모서리를 패널 바닥색으로 메울지. 네모난 그림(인격 그림)을 덮을 때만
     * 켠다. 기프트 아이콘처럼 바닥이 비치는 칸에서는 갈색 틀 위에 검은 귀퉁이가
     * 남으므로 끈다.
     */
    private val fillCorners: Boolean = true
) : Drawable() {

    private companion object {
        /** 모서리를 잘라내는 길이(dp) */
        const val CUT_DP = 4f
        const val LINE_DP = 1f
        /** 빛 받는 쪽 */
        const val LIT = 0xFFC9A86A.toInt()
        /** 그늘 쪽 */
        const val SHADE = 0xFF7A5620.toInt()
        /** 그림과 금색 사이를 떼어 놓는 안쪽 선 */
        const val INNER = 0xA6000000.toInt()
        /** 잘라낸 모서리를 메우는 색. 앱 패널 바닥과 같은 계열이다. */
        const val CORNER = 0xF2100C08.toInt()
    }

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density * LINE_DP
        strokeCap = Paint.Cap.SQUARE
        strokeJoin = Paint.Join.MITER
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = CORNER
    }

    private val litPath = Path()
    private val shadePath = Path()
    private val innerPath = Path()
    private val cornerPath = Path()

    override fun onBoundsChange(bounds: Rect) {
        val cut = density * CUT_DP
        val half = density * LINE_DP / 2f
        val l = bounds.left + half
        val t = bounds.top + half
        val r = bounds.right - half
        val b = bounds.bottom - half

        // 왼쪽 아래 모서리에서 시작해 위를 지나 오른쪽 위 모서리까지
        litPath.reset()
        litPath.moveTo(l, b - cut)
        litPath.lineTo(l, t + cut)
        litPath.lineTo(l + cut, t)
        litPath.lineTo(r - cut, t)
        litPath.lineTo(r, t + cut)

        // 이어서 오른쪽을 지나 아래를 거쳐 처음 자리로
        shadePath.reset()
        shadePath.moveTo(r, t + cut)
        shadePath.lineTo(r, b - cut)
        shadePath.lineTo(r - cut, b)
        shadePath.lineTo(l + cut, b)
        shadePath.lineTo(l, b - cut)

        // 그림은 네모인데 테두리는 모서리를 잘라내므로, 잘려 나간 자리에
        // 그림 귀퉁이가 삐져나온다. 그 네 조각을 패널 바닥색으로 메운다.
        cornerPath.reset()
        val ol = bounds.left.toFloat()
        val ot = bounds.top.toFloat()
        val or = bounds.right.toFloat()
        val ob = bounds.bottom.toFloat()
        cornerPath.moveTo(ol, ot); cornerPath.lineTo(ol + cut, ot); cornerPath.lineTo(ol, ot + cut); cornerPath.close()
        cornerPath.moveTo(or, ot); cornerPath.lineTo(or - cut, ot); cornerPath.lineTo(or, ot + cut); cornerPath.close()
        cornerPath.moveTo(or, ob); cornerPath.lineTo(or - cut, ob); cornerPath.lineTo(or, ob - cut); cornerPath.close()
        cornerPath.moveTo(ol, ob); cornerPath.lineTo(ol + cut, ob); cornerPath.lineTo(ol, ob - cut); cornerPath.close()

        val i = density * (LINE_DP + 0.5f)
        val ic = cut - i
        innerPath.reset()
        if (ic > 0f) {
            innerPath.moveTo(l + i, b - i - ic)
            innerPath.lineTo(l + i, t + i + ic)
            innerPath.lineTo(l + i + ic, t + i)
            innerPath.lineTo(r - i - ic, t + i)
            innerPath.lineTo(r - i, t + i + ic)
            innerPath.lineTo(r - i, b - i - ic)
            innerPath.lineTo(r - i - ic, b - i)
            innerPath.lineTo(l + i + ic, b - i)
            innerPath.close()
        }
    }

    override fun draw(canvas: Canvas) {
        if (fillCorners) canvas.drawPath(cornerPath, fill)
        if (!innerPath.isEmpty) {
            stroke.color = INNER
            canvas.drawPath(innerPath, stroke)
        }
        stroke.color = SHADE
        canvas.drawPath(shadePath, stroke)
        stroke.color = LIT
        canvas.drawPath(litPath, stroke)
    }

    override fun setAlpha(alpha: Int) {
        stroke.alpha = alpha
        fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        stroke.colorFilter = colorFilter
    }

    @Deprecated("Drawable 이 요구하는 재정의")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * 기프트 칸 바닥색. 루트 프리셋·기록·오버레이가 같이 쓴다.
 *
 * 검은 그림(녹슨 시계침, 벼락가지…)이 어두운 바닥에 묻혀 갈색을 깐다. 아이콘 전체를 재
 * 보면 절반 넘게 묻히는 것이 232개에서 4개로 준다. 고른 칸·목표 기프트는 더 밝은
 * 황금빛이다. 빨강은 빨간 기프트가 묻혀서 쓰지 않는다.
 */
object GiftCellColor {
    const val NORMAL = 0xFF4A3525.toInt()
    const val PICKED = 0xFF966E2D.toInt()
}

/**
 * IdentityFrameDrawable 과 같은 모양으로 모서리를 잘라낸 바닥.
 *
 * 금테를 두른 칸의 바닥을 네모로 칠하면 잘라낸 모서리 밖으로 바닥이 삐져나온다.
 * 이 바닥은 테두리 안쪽 모양 그대로 칠하므로 모서리를 메울 필요가 없다.
 * 색이 0 이면 아무것도 칠하지 않아 뒤가 그대로 비친다.
 */
class ChamferFillDrawable(private val density: Float, color: Int = 0) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()

    fun setColor(color: Int) {
        if (paint.color != color) {
            paint.color = color
            invalidateSelf()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        val cut = density * 4f
        val l = bounds.left.toFloat()
        val t = bounds.top.toFloat()
        val r = bounds.right.toFloat()
        val b = bounds.bottom.toFloat()
        path.reset()
        path.moveTo(l, t + cut)
        path.lineTo(l + cut, t)
        path.lineTo(r - cut, t)
        path.lineTo(r, t + cut)
        path.lineTo(r, b - cut)
        path.lineTo(r - cut, b)
        path.lineTo(l + cut, b)
        path.lineTo(l, b - cut)
        path.close()
    }

    override fun draw(canvas: Canvas) {
        if (paint.color != 0) canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Drawable 이 요구하는 재정의")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
