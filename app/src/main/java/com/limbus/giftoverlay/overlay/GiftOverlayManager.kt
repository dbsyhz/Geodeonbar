package com.limbus.giftoverlay.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.WindowManager
import androidx.core.content.res.ResourcesCompat
import com.limbus.giftoverlay.R
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackData
import com.limbus.giftoverlay.util.ScreenLayoutCalculator

class GiftOverlayManager(
    private val context: Context,
    private val repository: PackRepository
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: FrameLayout? = null
    private var columnsLayout: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val packHighlightViews = mutableListOf<GoldenPackFrameView>()
    private var lastHighlightXRatios: List<Float> = emptyList()

    private var currentAlpha: Float = 1.0f
    private var currentSizeProgress: Int = 30
    private var lastPack: PackData? = null
    private var lastAcquiredIds: Set<String> = emptySet()
    private var seenAnimatedIds: Set<String> = emptySet()
    private var lastTargetIds: Set<String> = emptySet()
    private var lastShowEmptyMessage: Boolean = false

    fun isVisible(): Boolean = rootView != null

    fun isPackSelectRouteVisible(): Boolean = packHighlightViews.isNotEmpty()

    fun setAlpha(alpha: Float) {
        currentAlpha = alpha.coerceIn(0.30f, 1.0f)
        rootView?.alpha = currentAlpha
        packHighlightViews.forEach { it.alpha = currentAlpha }
    }

    fun setSizeProgress(progress: Int) {
        currentSizeProgress = progress.coerceIn(0, 100)
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            showOrUpdate(lastPack, lastAcquiredIds, lastTargetIds, lastShowEmptyMessage)
        }
    }

    private fun currentSizeScale(): Float = ScreenLayoutCalculator.sizeProgressToScale(currentSizeProgress)

    fun showOrUpdate(
        pack: PackData?,
        acquiredGiftIds: Set<String>,
        targetGiftIds: Set<String> = emptySet(),
        showEmptyMessage: Boolean = false,
        justAcquiredGiftIds: Set<String> = emptySet()
    ) {
        hidePackHighlights()
        if (acquiredGiftIds.isEmpty()) {
            seenAnimatedIds = emptySet()
        }
        // 획득 시각은 서비스가 판단한다. 여기서는 같은 기프트가 두 번 튀지 않도록만 막는다.
        val newlyAcquiredIds = justAcquiredGiftIds - seenAnimatedIds
        seenAnimatedIds = seenAnimatedIds + justAcquiredGiftIds
        lastPack = pack
        lastAcquiredIds = acquiredGiftIds
        lastTargetIds = targetGiftIds
        lastShowEmptyMessage = showEmptyMessage

        val gifts = pack?.gifts.orEmpty()
        if (gifts.isEmpty()) {
            hide()
            return
        }

        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val spec = ScreenLayoutCalculator.computeOverlayLayout(metrics, currentSizeScale())

        if (rootView == null) {
            createOverlayWindow(spec)
        }

        renderGifts(gifts, acquiredGiftIds, newlyAcquiredIds, targetGiftIds, spec)
        updateWindowPosition(spec, gifts.size)
    }

    fun showPackHighlightFrames(centerXRatios: List<Float>) {
        hide()
        if (centerXRatios.isEmpty()) {
            hidePackHighlights()
            return
        }
        val rounded = centerXRatios.map { (it * 50f).toInt() / 50f }.sorted()
        if (packHighlightViews.size == rounded.size && rounded == lastHighlightXRatios) {
            return
        }
        hidePackHighlights()
        lastHighlightXRatios = rounded

        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val h = metrics.heightPx.toFloat()
        val cardW = (h * 0.258f).toInt().coerceAtLeast(80)
        val cardH = (h * 0.585f).toInt().coerceAtLeast(160)
        val cardTop = (h * 0.205f).toInt()
        val typeFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        for (cxRatio in centerXRatios) {
            val frameView = GoldenPackFrameView(context).apply {
                alpha = currentAlpha
            }
            val cxPx = (metrics.widthPx * cxRatio).toInt()
            val leftPx = (cxPx - cardW / 2).coerceIn(0, (metrics.widthPx - cardW).coerceAtLeast(0))
            val params = WindowManager.LayoutParams(
                cardW,
                cardH,
                typeFlag,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = leftPx
                y = cardTop
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            runCatching {
                windowManager.addView(frameView, params)
                frameView.startShimmer()
                packHighlightViews.add(frameView)
            }
        }
    }

    private fun hidePackHighlights() {
        for (v in packHighlightViews) {
            v.stopShimmer()
            runCatching { windowManager.removeView(v) }
        }
        packHighlightViews.clear()
        lastHighlightXRatios = emptyList()
    }

    fun refreshLayoutForOrientationChange() {
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            showOrUpdate(lastPack, lastAcquiredIds, lastTargetIds, lastShowEmptyMessage)
        }
    }

    fun hide() {
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        columnsLayout = null
        layoutParams = null
    }

    fun hideAll() {
        hide()
        hidePackHighlights()
    }

    private fun createOverlayWindow(spec: ScreenLayoutCalculator.OverlayLayoutSpec) {
        val dockPadH = (spec.paddingPx * 1.3f).toInt().coerceAtLeast(6)
        val dockPadV = (spec.paddingPx * 1.3f).toInt().coerceAtLeast(6)
        val container = FrameLayout(context).apply {
            alpha = currentAlpha
            minimumWidth = 0
            minimumHeight = 0
            setBackgroundResource(R.drawable.bg_rivet_gift_dock)
            setPadding(dockPadH, dockPadV, dockPadH, dockPadV)
            // 획득 시 1.18배로 커지는 셀이 잘리지 않도록. 독 패딩(아이콘 크기의 약 20%)이
            // 확대분(약 9%)을 흡수하므로 창 크기는 그대로 두어도 된다.
            clipChildren = false
            clipToPadding = false
        }

        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        container.addView(columns)

        val typeFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = spec.x
            y = spec.y
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        windowManager.addView(container, params)
        rootView = container
        columnsLayout = columns
        layoutParams = params
    }

    private fun updateWindowPosition(spec: ScreenLayoutCalculator.OverlayLayoutSpec, giftCount: Int) {
        val params = layoutParams ?: return
        val container = rootView ?: return
        val dockPadH = (spec.paddingPx * 1.3f).toInt().coerceAtLeast(6)
        val dockPadV = (spec.paddingPx * 1.3f).toInt().coerceAtLeast(6)
        container.setPadding(dockPadH, dockPadV, dockPadH, dockPadV)
        val maxRowsPerCol = 5
        val cols = if (giftCount > maxRowsPerCol) 2 else 1
        val rows = minOf(giftCount, maxRowsPerCol).coerceAtLeast(1)
        params.width = dockPadH * 2 + cols * spec.iconSizePx + (cols - 1) * spec.iconGapPx
        params.height = dockPadV * 2 + rows * spec.iconSizePx + (rows - 1) * spec.iconGapPx
        params.x = spec.x
        params.y = spec.y
        container.requestLayout()
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun renderGifts(
        gifts: List<GiftData>,
        acquiredGiftIds: Set<String>,
        newlyAcquiredIds: Set<String>,
        targetGiftIds: Set<String>,
        spec: ScreenLayoutCalculator.OverlayLayoutSpec
    ) {
        val columns = columnsLayout ?: return
        columns.removeAllViews()
        val maxRowsPerCol = 5
        val colCount = if (gifts.size > maxRowsPerCol) 2 else 1

        val colViews = List(colCount) { colIdx ->
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (colIdx > 0) marginStart = spec.iconGapPx
                }
            }.also { columns.addView(it) }
        }

        gifts.forEachIndexed { idx, gift ->
            val col = (idx / maxRowsPerCol).coerceAtMost(colCount - 1)
            val row = idx % maxRowsPerCol
            val isAcquired = acquiredGiftIds.contains(gift.id)
            val isJustAcquired = isAcquired && newlyAcquiredIds.contains(gift.id)
            val isTarget = !isAcquired && targetGiftIds.contains(gift.id)

            val bgColor = when {
                isAcquired -> Color.parseColor("#AA161210")
                isTarget -> Color.parseColor("#66523912")
                else -> Color.parseColor("#881E1E26")
            }
            val borderColor = when {
                isAcquired -> Color.parseColor("#888C6F3F")
                isTarget -> Color.parseColor("#FFF7D070")
                else -> Color.parseColor("#66C9A96E")
            }
            val strokePx = if (isTarget) (spec.borderWidthPx * 1.4f).toInt().coerceAtLeast(3) else spec.borderWidthPx

            val cell = FrameLayout(context).apply {
                // 체크 아이콘이 1.85배에서 줄어드는 연출이 셀 경계에서 잘리지 않도록
                clipChildren = false
                clipToPadding = false
                layoutParams = LinearLayout.LayoutParams(spec.iconSizePx, spec.iconSizePx).apply {
                    if (row > 0) topMargin = spec.iconGapPx
                }
                background = GradientDrawable().apply {
                    setColor(bgColor)
                    setStroke(strokePx, borderColor)
                    cornerRadius = spec.iconSizePx * 0.14f
                }
            }

            val bmp = repository.loadGiftIcon(gift)
            if (bmp != null) {
                val iv = ImageView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    ).apply {
                        val inset = strokePx
                        setMargins(inset, inset, inset, inset)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                    if (isAcquired) {
                        setColorFilter(Color.parseColor("#99000000"), PorterDuff.Mode.SRC_ATOP)
                    } else {
                        clearColorFilter()
                    }
                }
                cell.addView(iv)
            } else {
                val tv = TextView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    gravity = Gravity.CENTER
                    text = gift.name.take(3)
                    textSize = 12f
                    typeface = runCatching { ResourcesCompat.getFont(context, R.font.limbus_body) }.getOrNull() ?: Typeface.DEFAULT
                    setTextColor(
                        when {
                            isAcquired -> Color.parseColor("#88C8BCA6")
                            isTarget -> Color.parseColor("#FFF4CC")
                            else -> Color.parseColor("#F0E6D2")
                        }
                    )
                    maxLines = 2
                }
                cell.addView(tv)
            }

            // 애니메이션을 시작하기 전에 셀을 창에 붙인다 (ViewPropertyAnimator 가 즉시 동작하도록)
            colViews[col].addView(cell)

            if (isTarget) {
                val starSize = (spec.iconSizePx * 0.34f).toInt().coerceAtLeast(10)
                val starBadge = ImageView(context).apply {
                    setImageResource(R.drawable.ic_gift_target_star)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = FrameLayout.LayoutParams(starSize, starSize, Gravity.TOP or Gravity.END).apply {
                        val m = (spec.borderWidthPx * 0.8f).toInt().coerceAtLeast(1)
                        topMargin = m
                        marginEnd = m
                    }
                }
                cell.addView(starBadge)
            }

            if (isAcquired) {
                val checkSize = (spec.iconSizePx * 0.62f).toInt().coerceAtLeast(14)
                val checkView = ImageView(context).apply {
                    setImageResource(R.drawable.ic_gift_acquired_check)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = FrameLayout.LayoutParams(checkSize, checkSize, Gravity.CENTER)
                }
                cell.addView(checkView)

                if (isJustAcquired) {
                    val flashOverlay = View(context).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                        background = GradientDrawable().apply {
                            setColor(Color.parseColor("#B8FFD86B"))
                            cornerRadius = spec.iconSizePx * 0.14f
                        }
                    }
                    cell.addView(flashOverlay)

                    cell.scaleX = 0.88f
                    cell.scaleY = 0.88f
                    cell.animate()
                        .scaleX(1.18f)
                        .scaleY(1.18f)
                        .setDuration(110L)
                        .withEndAction {
                            cell.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setDuration(260L)
                                .setInterpolator(OvershootInterpolator(2.6f))
                                .start()
                        }
                        .start()

                    checkView.scaleX = 1.85f
                    checkView.scaleY = 1.85f
                    checkView.alpha = 0f
                    checkView.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(280L)
                        .setInterpolator(OvershootInterpolator(2.4f))
                        .start()

                    flashOverlay.animate()
                        .alpha(0f)
                        .setDuration(420L)
                        .withEndAction { cell.removeView(flashOverlay) }
                        .start()
                }
            }

        }
    }
}

private class GoldenPackFrameView(context: Context) : View(context) {
    private var pulse: Float = 0f
    private var animator: ValueAnimator? = null

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFD978")
    }
    private val midGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFE48F")
    }
    private val coreBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#FFF8D4")
    }
    private val rect = RectF()

    fun startShimmer() {
        stopShimmer()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener {
                pulse = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stopShimmer() {
        animator?.cancel()
        animator = null
    }

    override fun onDetachedFromWindow() {
        stopShimmer()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val pad = 7f * d
        val corner = 8f * d
        rect.set(pad, pad, width - pad, height - pad)

        // Outer breathing golden aura
        outerGlowPaint.strokeWidth = (8f + 5f * pulse) * d
        outerGlowPaint.alpha = (55 + (75 * pulse).toInt()).coerceIn(0, 255)
        canvas.drawRoundRect(rect, corner, corner, outerGlowPaint)

        // Mid golden rim
        midGlowPaint.strokeWidth = (4.5f + 2f * pulse) * d
        midGlowPaint.alpha = (130 + (90 * pulse).toInt()).coerceIn(0, 255)
        canvas.drawRoundRect(rect, corner, corner, midGlowPaint)

        // Crisp shimmering bright gold core line
        coreBorderPaint.strokeWidth = (2.2f + 0.8f * pulse) * d
        coreBorderPaint.alpha = (205 + (50 * pulse).toInt()).coerceIn(0, 255)
        canvas.drawRoundRect(rect, corner, corner, coreBorderPaint)
    }
}
