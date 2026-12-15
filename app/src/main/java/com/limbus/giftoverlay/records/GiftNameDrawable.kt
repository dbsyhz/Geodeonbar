package com.limbus.giftoverlay.records

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

/** 아이콘이 없는 기프트 칸에 이름을 두세 줄로 적는다. */
class GiftNameDrawable(private val name: String, density: Float) : Drawable() {

    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFD8C6A8.toInt()
        textSize = 10f * density
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val pad = (b.width() * 0.08f).toInt()
        val w = (b.width() - pad * 2).coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(name, 0, name.length, paint, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(3)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate((b.left + pad).toFloat(), b.top + (b.height() - layout.height) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
