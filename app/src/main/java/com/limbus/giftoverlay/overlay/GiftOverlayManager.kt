package com.limbus.giftoverlay.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.TextView
import com.limbus.giftoverlay.data.PackRepository
import com.limbus.giftoverlay.model.GiftData
import com.limbus.giftoverlay.model.PackData
import com.limbus.giftoverlay.util.ScreenLayoutCalculator

/**
 * 클릭 투과(FLAG_NOT_TOUCHABLE) + 해상도/펀치홀 자동 대응 반투명 오버레이 렌더러.
 * 미획득 기프트는 반투명 원본, 획득 기프트는 빨간 틴트 + 빨간 테두리로 표시합니다.
 */
class GiftOverlayManager(
    private val context: Context,
    private val repository: PackRepository
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootView: FrameLayout? = null
    private var gridLayout: GridLayout? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var currentAlpha: Float = 0.65f
    private var lastPack: PackData? = null
    private var lastAcquiredIds: Set<String> = emptySet()
    private var lastShowEmptyMessage: Boolean = false

    fun isVisible(): Boolean = rootView != null

    fun setAlpha(alpha: Float) {
        currentAlpha = alpha.coerceIn(0.25f, 0.95f)
        rootView?.alpha = currentAlpha
    }

    fun showOrUpdate(pack: PackData?, acquiredGiftIds: Set<String>, showEmptyMessage: Boolean = false) {
        lastPack = pack
        lastAcquiredIds = acquiredGiftIds
        lastShowEmptyMessage = showEmptyMessage

        val gifts = pack?.gifts.orEmpty()
        val shouldShowEmpty = (pack != null && gifts.isEmpty()) || (pack == null && showEmptyMessage)
        if (gifts.isEmpty() && !shouldShowEmpty) {
            hide()
            return
        }

        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        val spec = ScreenLayoutCalculator.computeOverlayLayout(metrics)

        if (rootView == null) {
            createOverlayWindow(spec)
        } else {
            updateWindowPosition(spec)
        }

        if (shouldShowEmpty) {
            renderEmptyState(spec)
        } else {
            renderGifts(gifts, acquiredGiftIds, spec)
        }
    }

    fun refreshLayoutForOrientationChange() {
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            showOrUpdate(lastPack, lastAcquiredIds, lastShowEmptyMessage)
        }
    }

    fun hide() {
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        gridLayout = null
        layoutParams = null
    }

    private fun createOverlayWindow(spec: ScreenLayoutCalculator.OverlayLayoutSpec) {
        val container = FrameLayout(context).apply {
            alpha = currentAlpha
            setPadding(spec.paddingPx, spec.paddingPx, spec.paddingPx, spec.paddingPx)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#66121216"))
                cornerRadius = spec.paddingPx * 1.4f
            }
        }

        val grid = GridLayout(context).apply {
            columnCount = spec.maxColumns
        }
        container.addView(grid)

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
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
        gridLayout = grid
        layoutParams = params
    }

    private fun updateWindowPosition(spec: ScreenLayoutCalculator.OverlayLayoutSpec) {
        val params = layoutParams ?: return
        val container = rootView ?: return
        params.x = spec.x
        params.y = spec.y
        gridLayout?.columnCount = spec.maxColumns
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun renderEmptyState(spec: ScreenLayoutCalculator.OverlayLayoutSpec) {
        val grid = gridLayout ?: return
        grid.removeAllViews()
        grid.columnCount = 1

        val tv = TextView(context).apply {
            text = "고유에깊 없음"
            textSize = 11f
            setTextColor(Color.parseColor("#E6DDD0"))
            setPadding(spec.paddingPx, spec.paddingPx / 2, spec.paddingPx, spec.paddingPx / 2)
        }
        grid.addView(tv)
    }

    private fun renderGifts(
        gifts: List<GiftData>,
        acquiredGiftIds: Set<String>,
        spec: ScreenLayoutCalculator.OverlayLayoutSpec
    ) {
        val grid = gridLayout ?: return
        grid.removeAllViews()
        val maxRowsPerCol = 8
        val cols = if (gifts.size > maxRowsPerCol) 2 else 1
        grid.columnCount = cols
        grid.rowCount = minOf(gifts.size, maxRowsPerCol).coerceAtLeast(1)

        gifts.forEachIndexed { idx, gift ->
            val row = idx % maxRowsPerCol
            val col = idx / maxRowsPerCol
            val isAcquired = acquiredGiftIds.contains(gift.id)
            val cell = FrameLayout(context).apply {
                val lp = GridLayout.LayoutParams(
                    GridLayout.spec(row),
                    GridLayout.spec(col)
                ).apply {
                    width = spec.iconSizePx
                    height = spec.iconSizePx
                    setMargins(spec.iconGapPx / 2, spec.iconGapPx / 2, spec.iconGapPx / 2, spec.iconGapPx / 2)
                }
                layoutParams = lp
                background = GradientDrawable().apply {
                    setColor(if (isAcquired) Color.parseColor("#AA8B1111") else Color.parseColor("#881E1E26"))
                    setStroke(
                        spec.borderWidthPx,
                        if (isAcquired) Color.parseColor("#FFFF3B30") else Color.parseColor("#66C9A96E")
                    )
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
                        val inset = spec.borderWidthPx
                        setMargins(inset, inset, inset, inset)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setImageBitmap(bmp)
                    if (isAcquired) {
                        setColorFilter(Color.parseColor("#88FF1E1E"), PorterDuff.Mode.SRC_ATOP)
                    } else {
                        clearColorFilter()
                    }
                }
                cell.addView(iv)
            } else {
                // 아이콘 PNG를 아직 넣지 않은 경우에도 깨지지 않도록 짧은 이름 배지 표시
                val tv = TextView(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    gravity = Gravity.CENTER
                    text = gift.name.take(3)
                    textSize = 9f
                    setTextColor(if (isAcquired) Color.WHITE else Color.parseColor("#F0E6D2"))
                    maxLines = 2
                }
                cell.addView(tv)
            }

            grid.addView(cell)
        }
    }
}
