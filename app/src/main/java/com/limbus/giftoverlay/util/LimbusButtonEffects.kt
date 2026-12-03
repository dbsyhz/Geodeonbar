package com.limbus.giftoverlay.util

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.google.android.material.button.MaterialButton

object LimbusButtonEffects {

    /**
     * 뷰 트리 안의 모든 MaterialButton에 불타오르는 엠버 글로우 + 탄성 바운스 애니메이션을 일괄 적용합니다.
     */
    fun applyToAllButtons(root: View) {
        if (root is MaterialButton) {
            attachFlameEffect(root)
        } else if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                applyToAllButtons(root.getChildAt(i))
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachFlameEffect(button: MaterialButton) {
        button.rippleColor = ColorStateList.valueOf(Color.parseColor("#66FF6A1A"))
        val radiusPx = button.cornerRadius.toFloat().coerceAtLeast(8f)
        attachFlameEffectToView(button, radiusPx)
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachFlameEffectToView(view: View, cornerRadiusPx: Float = 12f) {
        val flameGlow = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                Color.parseColor("#CCFF3D00"),
                Color.parseColor("#99FF8F00"),
                Color.parseColor("#00FFD54F")
            )
        ).apply {
            cornerRadius = cornerRadiusPx
            alpha = 0
        }
        view.foreground = flameGlow

        var flareAnimator: ValueAnimator? = null

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    flareAnimator?.cancel()
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.94f)
                        .scaleY(0.94f)
                        .setDuration(75L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    flameGlow.alpha = 110
                    v.invalidate()
                }
                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(260L)
                        .setInterpolator(OvershootInterpolator(2.4f))
                        .start()

                    flareAnimator?.cancel()
                    flareAnimator = ValueAnimator.ofInt(185, 230, 0).apply {
                        duration = 300L
                        addUpdateListener { anim ->
                            flameGlow.alpha = anim.animatedValue as Int
                            v.invalidate()
                        }
                        start()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    flareAnimator?.cancel()
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .setInterpolator(OvershootInterpolator(1.8f))
                        .start()
                    flameGlow.alpha = 0
                    v.invalidate()
                }
            }
            false
        }
    }
}
