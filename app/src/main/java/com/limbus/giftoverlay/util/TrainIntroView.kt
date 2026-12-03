package com.limbus.giftoverlay.util

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import com.limbus.giftoverlay.R
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * 앱 실행 시 검은 배경 중앙에서 메피스토펠레스 기차 아이콘이 굴뚝 연기와 불티를 내뿜으며
 * 엔진 진동처럼 살짝씩 덜덜 떨리다가 메인 화면으로 부드럽게 전환되는 인트로 뷰.
 */
class TrainIntroView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class SmokePuff(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var radius: Float,
        var maxRadius: Float,
        var life: Float,
        var maxLife: Float,
        val warmTint: Boolean
    )

    private data class RisingEmber(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var size: Float,
        var life: Float,
        var maxLife: Float
    )

    private val trainBitmap: Bitmap? = runCatching {
        BitmapFactory.decodeResource(resources, R.drawable.ic_mephi_train)
    }.getOrNull()

    private val smokePuffs = mutableListOf<SmokePuff>()
    private val embers = mutableListOf<RisingEmber>()

    private val bgPaint = Paint().apply { color = Color.BLACK }
    private val smokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val trainPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val destRect = RectF()

    private var progress: Float = 0f
    private var lastFrameMs: Long = 0L
    private var smokeAccum: Float = 0f
    private var emberAccum: Float = 0f
    private var animator: ValueAnimator? = null

    fun playIntro(onFinished: () -> Unit) {
        visibility = VISIBLE
        alpha = 1f
        smokePuffs.clear()
        embers.clear()
        smokeAccum = 0f
        emberAccum = 0f
        progress = 0f

        animator?.cancel()
        post {
            if (!isAttachedToWindow) return@post
            lastFrameMs = System.currentTimeMillis()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1450L
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    val now = System.currentTimeMillis()
                    val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
                    lastFrameMs = now
                    stepParticles(dt)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        visibility = GONE
                        onFinished()
                    }
                })
                start()
            }
        }
    }

    private fun currentTrainSize(w: Float, h: Float): Float {
        val base = minOf(w, h) * 0.44f
        // 처음 0.12 구간만 살짝 부드럽게 나타나고 이후 크기 고정
        val appear = (progress / 0.12f).coerceIn(0f, 1f)
        val scale = 0.94f + 0.06f * (1f - (1f - appear).pow(2f))
        return base * scale
    }

    private fun stepParticles(dt: Float) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val cx = w * 0.5f
        val cy = h * 0.54f
        val drawSize = currentTrainSize(w, h)

        val chimneyX = cx
        val chimneyY = cy - drawSize * 0.36f

        if (progress < 0.80f) {
            smokeAccum += dt * 32f
            while (smokeAccum >= 1f) {
                smokeAccum -= 1f
                val drift = (Random.nextFloat() - 0.5f) * (drawSize * 0.24f)
                smokePuffs.add(
                    SmokePuff(
                        x = chimneyX + (Random.nextFloat() - 0.5f) * (drawSize * 0.06f),
                        y = chimneyY,
                        vx = drift,
                        vy = -(drawSize * (0.55f + Random.nextFloat() * 0.45f)),
                        radius = drawSize * (0.045f + Random.nextFloat() * 0.025f),
                        maxRadius = drawSize * (0.16f + Random.nextFloat() * 0.11f),
                        life = 0f,
                        maxLife = 0.55f + Random.nextFloat() * 0.35f,
                        warmTint = Random.nextFloat() < 0.38f
                    )
                )
            }

            emberAccum += dt * 14f
            while (emberAccum >= 1f) {
                emberAccum -= 1f
                embers.add(
                    RisingEmber(
                        x = chimneyX + (Random.nextFloat() - 0.5f) * (drawSize * 0.10f),
                        y = chimneyY,
                        vx = (Random.nextFloat() - 0.5f) * (drawSize * 0.38f),
                        vy = -(drawSize * (0.75f + Random.nextFloat() * 0.65f)),
                        size = 2.5f + Random.nextFloat() * 3.5f,
                        life = 0f,
                        maxLife = 0.45f + Random.nextFloat() * 0.35f
                    )
                )
            }
        }

        val smokeIt = smokePuffs.iterator()
        while (smokeIt.hasNext()) {
            val p = smokeIt.next()
            p.life += dt
            if (p.life >= p.maxLife) {
                smokeIt.remove()
                continue
            }
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.vx *= (1f + dt * 0.35f)
            p.vy *= (1f - dt * 0.35f).coerceAtLeast(0.5f)
            p.radius += (p.maxRadius - p.radius) * (dt * 3.6f)
        }

        val emberIt = embers.iterator()
        while (emberIt.hasNext()) {
            val e = emberIt.next()
            e.life += dt
            if (e.life >= e.maxLife) {
                emberIt.remove()
                continue
            }
            e.x += e.vx * dt
            e.y += e.vy * dt
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 마지막 0.78 ~ 1.00 구간에서 부드럽게 페이드아웃되며 메인 UI 등장
        val overallAlpha = if (progress > 0.78f) {
            (1f - (progress - 0.78f) / 0.22f).coerceIn(0f, 1f)
        } else 1f
        val masterAlphaInt = (overallAlpha * 255).toInt()

        // 1) 완전 검은 배경
        bgPaint.alpha = masterAlphaInt
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w * 0.5f
        val cy = h * 0.54f
        val drawSize = currentTrainSize(w, h)

        // 2) 기차 뒤 은은한 엔진 후광 (진동에 맞춰 미세하게 맥동)
        val pulse = 0.94f + 0.06f * sin(progress * 38f)
        val glowRadius = (drawSize * 0.68f * pulse).coerceAtLeast(30f)
        glowPaint.shader = RadialGradient(
            cx, cy, glowRadius,
            intArrayOf(
                Color.argb((masterAlphaInt * 0.40f).toInt(), 255, 162, 46),
                Color.argb((masterAlphaInt * 0.18f).toInt(), 170, 28, 22),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.48f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, glowRadius, glowPaint)

        // 3) 굴뚝에서 피어오르는 연기
        for (p in smokePuffs) {
            val lifeRatio = (p.life / p.maxLife).coerceIn(0f, 1f)
            val a = ((1f - lifeRatio).pow(1.35f) * overallAlpha * (if (p.warmTint) 150f else 120f)).toInt()
            if (a <= 2) continue
            smokePaint.color = if (p.warmTint) {
                Color.argb(a, 245, 195, 68)
            } else {
                Color.argb(a, 102, 92, 86)
            }
            canvas.drawCircle(p.x, p.y, p.radius, smokePaint)
        }

        // 4) 굴뚝 주변으로 흩날리는 작은 불티
        for (e in embers) {
            val lifeRatio = (e.life / e.maxLife).coerceIn(0f, 1f)
            val ea = ((1f - lifeRatio) * overallAlpha * 225f).toInt()
            if (ea <= 2) continue
            emberPaint.color = Color.argb(ea, 255, 204, 78)
            canvas.drawCircle(e.x, e.y, e.size * (1f - lifeRatio * 0.4f), emberPaint)
        }

        // 5) 중앙 고정 기차 아이콘 + 엔진이 덜덜 떨리는 미세 진동 및 기울기
        val bmp = trainBitmap
        if (bmp != null) {
            val dpUnit = resources.displayMetrics.density
            val tremorX = (sin(progress * 78f) * 2.2f + cos(progress * 117f) * 1.1f) * dpUnit
            val tremorY = (cos(progress * 94f) * 1.8f - abs(sin(progress * 26f)) * 2.4f) * dpUnit
            val tiltDeg = sin(progress * 66f) * 1.35f

            val half = drawSize * 0.5f
            destRect.set(
                cx - half + tremorX,
                cy - half + tremorY,
                cx + half + tremorX,
                cy + half + tremorY
            )
            trainPaint.alpha = masterAlphaInt
            canvas.save()
            canvas.rotate(tiltDeg, cx + tremorX, cy + tremorY)
            canvas.drawBitmap(bmp, null, destRect, trainPaint)
            canvas.restore()
        }
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
