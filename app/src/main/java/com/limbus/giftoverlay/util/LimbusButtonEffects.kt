package com.limbus.giftoverlay.util

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import com.google.android.material.button.MaterialButton

object LimbusButtonEffects {

    /** 글로우를 안쪽으로 밀어 넣는 최대치(dp) */
    private const val MAX_GLOW_INSET_DP = 7f

    /** 따로 알려 주지 않으면 쓰는 모서리 반지름(dp). 금색 테두리 버튼에 맞춘 값. */
    private const val DEFAULT_CORNER_DP = 7f

    /**
     * 누름 그림이 따로 있는 뷰(독 탭 등)에 진동만 붙인다.
     * 글로우를 씌우면 셀렉터가 그리는 모양 위에 사각형이 겹친다.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachHapticOnly(view: View) {
        view.setOnTouchListener { v, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
            false
        }
    }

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
        attachFlameEffectToView(button)
    }

    /**
     * 누르는 느낌은 테두리 안쪽에서만 낸다.
     *
     * 리벳 테두리는 배경 9패치에 그려져 있어서, 뷰 자체를 줄이거나 뷰 전체에
     * 글로우를 씌우면 놋쇠 테두리까지 같이 일그러진다. 그래서 눌림 축소는 아예
     * 걷어내고, 글로우는 9패치가 알려 주는 콘텐츠 영역만큼 안으로 밀어 넣는다.
     * 테두리가 없는 배경(알약 등)은 여백이 0 이라 지금까지와 똑같이 꽉 찬다.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attachFlameEffectToView(view: View, cornerRadiusPx: Float = -1f) {
        val density = view.resources.displayMetrics.density
        val radius = if (cornerRadiusPx >= 0f) cornerRadiusPx else DEFAULT_CORNER_DP * density
        val flameGlow = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(
                Color.parseColor("#CCFF3D00"),
                Color.parseColor("#99FF8F00"),
                Color.parseColor("#00FFD54F")
            )
        ).apply {
            cornerRadius = radius
            alpha = 0
        }

        val pad = Rect()
        // 여러 겹을 쌓은 배경은 겹마다의 여백을 더해 알려 줄 수 있어서 상한을 둔다.
        val cap = (MAX_GLOW_INSET_DP * density).toInt()
        val has = view.background?.getPadding(pad) == true &&
            (pad.left > 0 || pad.top > 0 || pad.right > 0 || pad.bottom > 0)
        view.foreground = if (has) {
            InsetDrawable(
                flameGlow,
                pad.left.coerceAtMost(cap),
                pad.top.coerceAtMost(cap),
                pad.right.coerceAtMost(cap),
                pad.bottom.coerceAtMost(cap)
            )
        } else {
            flameGlow
        }

        var flareAnimator: ValueAnimator? = null

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    flareAnimator?.cancel()
                    flameGlow.alpha = 110
                    v.invalidate()
                }
                MotionEvent.ACTION_UP -> {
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
                    flameGlow.alpha = 0
                    v.invalidate()
                }
            }
            false
        }
    }
}
