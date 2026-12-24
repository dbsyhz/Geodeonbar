package com.limbus.giftoverlay.records

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import com.limbus.giftoverlay.R

/**
 * 기프트 틀 왼쪽 위에 붙이는 등급 숫자(Ⅰ~Ⅴ, EX). 게임 화면과 같은 자리다.
 * 높이를 맞추고 폭은 숫자마다 다르다.
 * 오른쪽 아래는 [KeywordMark], 오른쪽 위는 목표 별 자리라 겹치지 않는다.
 */
object TierMark {

    /** 칸 한 변에 대한 숫자 높이의 비율 */
    private const val HEIGHT_RATIO = 0.34f
    /** 칸 가장자리에서 띄우는 비율(금테와 붙어 보이지 않게) */
    private const val INSET_RATIO = 0.05f

    private val RES = mapOf(
        "1" to R.drawable.tier_1,
        "2" to R.drawable.tier_2,
        "3" to R.drawable.tier_3,
        "4" to R.drawable.tier_4,
        "5" to R.drawable.tier_5,
        "EX" to R.drawable.tier_ex,
    )

    private val cache = HashMap<String, Bitmap>()

    private fun bitmap(context: Context, tier: String?): Bitmap? {
        val res = RES[tier ?: return null] ?: return null
        synchronized(cache) {
            cache[tier]?.let { return it }
            val bmp = runCatching { BitmapFactory.decodeResource(context.resources, res) }.getOrNull() ?: return null
            cache[tier] = bmp
            return bmp
        }
    }

    /** 칸의 foreground 위에 숫자를 겹친다. 등급을 모르거나 그림이 없으면 아무것도 안 한다. */
    fun attach(view: View, tier: String?) {
        val mark = TierDrawable(bitmap(view.context, tier) ?: return)
        view.foreground = view.foreground?.let { LayerDrawable(arrayOf(it, mark)) } ?: mark
    }

    private class TierDrawable(private val bmp: Bitmap) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val dst = Rect()
        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            val side = minOf(bounds.width(), bounds.height())
            val h = (side * HEIGHT_RATIO).toInt().coerceAtLeast(1)
            val w = (h * bmp.width / bmp.height).coerceAtLeast(1)
            val inset = (side * INSET_RATIO).toInt()
            dst.set(bounds.left + inset, bounds.top + inset, bounds.left + inset + w, bounds.top + inset + h)
            canvas.drawBitmap(bmp, null, dst, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
