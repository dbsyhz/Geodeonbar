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
 * 기프트 틀 오른쪽 아래에 붙이는 키워드 마크(화상·출혈 …). 공통 기프트는 붙이지 않는다.
 *
 * 마크는 칸 크기의 [SIZE_RATIO] 만큼, 금테 안쪽 모서리에 맞춰 그린다. 칸의 foreground
 * 맨 위에 겹치므로 불꽃 효과나 금테에 가려지지 않는다.
 */
object KeywordMark {

    /** 칸 한 변에 대한 마크 한 변의 비율 */
    private const val SIZE_RATIO = 0.36f
    /** 칸 가장자리에서 띄우는 비율(금테 안쪽에 걸치게) */
    private const val INSET_RATIO = 0.03f

    private val RES = mapOf(
        "화상" to R.drawable.kw_burn,
        "출혈" to R.drawable.kw_bleed,
        "진동" to R.drawable.kw_tremor,
        "파열" to R.drawable.kw_rupture,
        "침잠" to R.drawable.kw_sinking,
        "호흡" to R.drawable.kw_poise,
        "충전" to R.drawable.kw_charge,
        "참격" to R.drawable.kw_slash,
        "관통" to R.drawable.kw_pierce,
        "타격" to R.drawable.kw_blunt,
    )

    private val cache = HashMap<String, Bitmap>()

    fun bitmap(context: Context, keyword: String?): Bitmap? {
        val res = RES[keyword ?: return null] ?: return null
        synchronized(cache) {
            cache[keyword]?.let { return it }
            val bmp = runCatching { BitmapFactory.decodeResource(context.resources, res) }.getOrNull() ?: return null
            cache[keyword] = bmp
            return bmp
        }
    }

    /** 칸의 foreground 위에 마크를 겹친다. 키워드가 없으면(공통·모름) 아무것도 안 한다. */
    fun attach(view: View, keyword: String?) {
        val bmp = bitmap(view.context, keyword) ?: return
        val mark = MarkDrawable(bmp)
        view.foreground = view.foreground?.let { LayerDrawable(arrayOf(it, mark)) } ?: mark
    }

    /** 오버레이처럼 직접 그리는 곳에서 쓴다. [cell] 안 오른쪽 아래에 그린다. */
    fun draw(canvas: Canvas, cell: Rect, bmp: Bitmap, paint: Paint) {
        canvas.drawBitmap(bmp, null, markRect(cell), paint)
    }

    fun markRect(cell: Rect): Rect {
        val side = (minOf(cell.width(), cell.height()) * SIZE_RATIO).toInt().coerceAtLeast(1)
        val inset = (minOf(cell.width(), cell.height()) * INSET_RATIO).toInt()
        val right = cell.right - inset
        val bottom = cell.bottom - inset
        return Rect(right - side, bottom - side, right, bottom)
    }

    private class MarkDrawable(private val bmp: Bitmap) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            KeywordMark.draw(canvas, bounds, bmp, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
