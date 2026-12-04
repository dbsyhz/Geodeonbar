package com.limbus.giftoverlay.overlay

import android.content.Context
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
import com.limbus.giftoverlay.model.RoutePreset
import com.limbus.giftoverlay.util.ScreenLayoutCalculator

class GiftOverlayManager(
    private val context: Context,
    private val repository: PackRepository
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: FrameLayout? = null
    private var columnsLayout: LinearLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var routeOverlayView: LinearLayout? = null
    private var routeOverlayParams: WindowManager.LayoutParams? = null

    private var currentAlpha: Float = 1.0f
    private var currentSizeProgress: Int = 30
    private var lastPack: PackData? = null
    private var lastRoutePreset: RoutePreset? = null
    private var lastRouteFloor: Int? = null
    private var lastAcquiredIds: Set<String> = emptySet()
    private var seenAcquiredIds: Set<String> = emptySet()
    private var lastTargetIds: Set<String> = emptySet()
    private var lastShowEmptyMessage: Boolean = false

    fun isVisible(): Boolean = rootView != null

    fun isPackSelectRouteVisible(): Boolean = routeOverlayView != null

    fun setAlpha(alpha: Float) {
        currentAlpha = alpha.coerceIn(0.30f, 1.0f)
        rootView?.alpha = currentAlpha
        routeOverlayView?.alpha = currentAlpha
    }

    fun setSizeProgress(progress: Int) {
        currentSizeProgress = progress.coerceIn(0, 100)
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            showOrUpdate(lastPack, lastAcquiredIds, lastTargetIds, lastShowEmptyMessage)
        }
        if (routeOverlayView != null && lastRoutePreset != null) {
            showPackSelectRoute(lastRoutePreset, lastRouteFloor)
        }
    }

    private fun currentSizeScale(): Float = ScreenLayoutCalculator.sizeProgressToScale(currentSizeProgress)

    fun showOrUpdate(
        pack: PackData?,
        acquiredGiftIds: Set<String>,
        targetGiftIds: Set<String> = emptySet(),
        showEmptyMessage: Boolean = false
    ) {
        hidePackSelectRoute()
        if (acquiredGiftIds.isEmpty()) {
            seenAcquiredIds = emptySet()
        }
        val newlyAcquiredIds = acquiredGiftIds - seenAcquiredIds
        seenAcquiredIds = seenAcquiredIds + acquiredGiftIds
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

    fun showPackSelectRoute(preset: RoutePreset?, currentFloor: Int?) {
        hide()
        if (currentFloor == null || currentFloor !in 1..4) {
            hidePackSelectRoute()
            return
        }
        val currentPlan = preset?.floors?.firstOrNull { it.floor == currentFloor }
        lastRoutePreset = preset
        lastRouteFloor = currentFloor
        val packName = repository.getPackById(currentPlan?.packId)?.packName
        if (packName.isNullOrBlank()) {
            hidePackSelectRoute()
            return
        }

        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val h = metrics.heightPx.toFloat()
        val scale = currentSizeScale()
        val pad = (h * 0.014f * scale).toInt().coerceAtLeast(6)

        val padH = (pad * 2.1f).toInt().coerceAtLeast(14)
        val padV = (pad * 1.15f).toInt().coerceAtLeast(8)
        val panel = routeOverlayView ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            alpha = currentAlpha
            setBackgroundResource(R.drawable.bg_rivet_status)
        }
        panel.setPadding(padH, padV, padH, padV)
        panel.removeAllViews()

        val tv = TextView(context).apply {
            text = packName
            textSize = (15.2f * scale).coerceIn(11.5f, 27f)
            typeface = runCatching { ResourcesCompat.getFont(context, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
            setTextColor(Color.parseColor("#F7DFA8"))
            setShadowLayer(3f, 0f, 1.5f, Color.BLACK)
            setPadding(4, 1, 4, 1)
            maxLines = 1
        }
        panel.addView(tv)

        if (panel.childCount == 0) {
            hidePackSelectRoute()
            return
        }

        val typeFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        // 좌측 상단 '테마팩 관측' 버튼 바로 오른쪽 빈 공간에 배치
        val xFromLeft = maxOf(metrics.safeLeft + (h * 0.39f).toInt(), (h * 0.45f).toInt())
        val yFromTop = (h * 0.036f).toInt()

        if (routeOverlayView == null) {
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
                x = xFromLeft
                y = yFromTop
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            runCatching { windowManager.addView(panel, params) }
            routeOverlayView = panel
            routeOverlayParams = params
        } else {
            routeOverlayParams?.let { params ->
                params.x = xFromLeft
                params.y = yFromTop
                runCatching { windowManager.updateViewLayout(panel, params) }
            }
        }
    }

    fun hidePackSelectRoute() {
        routeOverlayView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        routeOverlayView = null
        routeOverlayParams = null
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
        hidePackSelectRoute()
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
        }

        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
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
        val maxRowsPerCol = 8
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
        val maxRowsPerCol = 8
        val colCount = if (gifts.size > maxRowsPerCol) 2 else 1

        val colViews = List(colCount) { colIdx ->
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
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

            colViews[col].addView(cell)
        }
    }
}
