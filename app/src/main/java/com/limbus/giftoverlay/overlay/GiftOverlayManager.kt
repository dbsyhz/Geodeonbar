package com.limbus.giftoverlay.overlay

import com.limbus.giftoverlay.records.GiftCellColor
import com.limbus.giftoverlay.records.KeywordMark
import com.limbus.giftoverlay.records.TierMark
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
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
    private companion object {
        const val OBSERVE_PACK_ID = "__observed__"
    }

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
    private var lastTargetIds: Set<String> = emptySet()
    private var lastShowEmptyMessage: Boolean = false

    /** 관측 아이콘을 띄우고 있으면 그 루트의 관측 기프트 id 목록, 아니면 null */
    private var observeKey: List<String>? = null

    fun isVisible(): Boolean = rootView != null

    fun isObservedIconsVisible(): Boolean = rootView != null && observeKey != null

    fun isObservedIconsShowing(key: List<String>): Boolean = isObservedIconsVisible() && key == observeKey

    fun isPackSelectRouteVisible(): Boolean = packHighlightViews.isNotEmpty() || packLabelView != null

    fun setAlpha(alpha: Float) {
        currentAlpha = alpha.coerceIn(0.30f, 1.0f)
        rootView?.alpha = currentAlpha
        packHighlightViews.forEach { it.alpha = currentAlpha }
        skillView?.alpha = currentAlpha
        packLabelView?.alpha = currentAlpha
    }

    fun setSizeProgress(progress: Int) {
        currentSizeProgress = progress.coerceIn(0, 100)
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            // 다시 그려도 관측 아이콘이었다는 표시는 남긴다
            val key = observeKey
            showOrUpdate(lastPack, lastAcquiredIds, lastTargetIds, lastShowEmptyMessage)
            observeKey = key?.takeIf { rootView != null }
        }
    }

    private fun currentSizeScale(): Float = ScreenLayoutCalculator.sizeProgressToScale(currentSizeProgress)

    fun showOrUpdate(
        pack: PackData?,
        acquiredGiftIds: Set<String>,
        targetGiftIds: Set<String> = emptySet(),
        showEmptyMessage: Boolean = false
    ) {
        hidePackHighlights()
        observeKey = null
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

        renderGifts(gifts, acquiredGiftIds, targetGiftIds, spec)
        updateWindowPosition(spec, gifts.size)
    }

    fun showPackHighlightFrames(centerXRatios: List<Float>) {
        hide()
        if (centerXRatios.isEmpty()) {
            removePackFrames()
            return
        }
        val rounded = centerXRatios.map { (it * 50f).toInt() / 50f }.sorted()
        if (packHighlightViews.size == rounded.size && rounded == lastHighlightXRatios) {
            return
        }
        removePackFrames()
        lastHighlightXRatios = rounded

        val metrics = ScreenLayoutCalculator.getSafeMetrics(context)
        // 테두리는 카드 그림이 아니라 칸에 맞춘다. 칸 간격은 16:9 참조 폭의
        // 5분의 1 이고 세로는 실측 y 197~858 이다. 받은 가로 비율은 분석기가
        // 이미 칸 한가운데로 맞춰 둔 값이라, 여기서는 그 자리에 칸만 그린다.
        val typeFlag = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

        for (cxRatio in centerXRatios) {
            val rect = ScreenLayoutCalculator.packRectAt(
                cxRatio, metrics.widthPx, metrics.heightPx
            )
            val cardW = rect.width().coerceAtLeast(80)
            val cardH = rect.height().coerceAtLeast(160)
            val cardTop = rect.top
            val frameView = GoldenPackFrameView(context).apply {
                alpha = currentAlpha
            }
            val leftPx = rect.left.coerceIn(0, (metrics.widthPx - cardW).coerceAtLeast(0))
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

    /** 팩 선택 화면에 띄운 것(강조 테두리, 루트 팩 이름)을 거둔다. 기프트 오버레이는 건드리지 않는다. */
    fun hidePackHighlights() {
        removePackFrames()
        hidePackLabel()
    }

    /**
     * 팩 선택 화면에서 기프트 오버레이·스킬 띠·테두리를 거두되 루트 팩 이름은 남긴다.
     * 계획한 팩이 화면에 없을 때 쓴다. 이름까지 거뒀다 다시 띄우면 프레임마다 깜빡인다.
     */
    fun hideAllButPackLabel() {
        hide()
        removePackFrames()
        hideSkillCounts()
    }

    /** 팩 강조 테두리만 거둔다. 루트 팩 이름표는 남긴다. */
    fun hidePackFrames() = removePackFrames()

    private fun removePackFrames() {
        for (v in packHighlightViews) {
            v.stopShimmer()
            runCatching { windowManager.removeView(v) }
        }
        packHighlightViews.clear()
        lastHighlightXRatios = emptyList()
    }

    fun refreshLayoutForOrientationChange() {
        if (rootView != null && (lastPack != null || lastShowEmptyMessage)) {
            // 다시 그려도 관측 아이콘이었다는 표시는 남긴다
            val key = observeKey
            showOrUpdate(lastPack, lastAcquiredIds, lastTargetIds, lastShowEmptyMessage)
            observeKey = key?.takeIf { rootView != null }
        }
    }

    fun hide() {
        rootView?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        rootView = null
        columnsLayout = null
        layoutParams = null
        observeKey = null
    }

    fun hideAll() {
        hide()
        hidePackHighlights()
        hideSkillCounts()
    }

    /**
     * 관측 화면에서 루트에서 고른 관측 기프트를 띄운다.
     * 따로 창을 만들지 않고 평소 오버레이(왼쪽 벽, 위에서 아래로 쌓고 넘치면
     * 다음 줄)를 그대로 쓴다. 루트에서 고른 것이므로 목표 칸 모양으로 그린다.
     */
    fun showObservedIcons(key: List<String>, gifts: List<GiftData>) {
        if (isObservedIconsShowing(key)) return
        if (gifts.isEmpty()) {
            hideObservedIcons()
            return
        }
        val pack = PackData(packId = OBSERVE_PACK_ID, packName = "관측", gifts = gifts)
        showOrUpdate(pack, emptySet(), gifts.map { it.id }.toSet())
        observeKey = if (rootView != null) key else null
    }

    fun hideObservedIcons() {
        if (observeKey != null) hide()
    }

    private var packLabelView: TextView? = null
    private var packLabelKey: Pair<String, Rect>? = null

    /**
     * 테마팩 선택 화면 왼쪽 위 빈자리('테마팩 관측' 버튼과 제목 사이)에 루트에서 고른
     * 팩 이름을 띄운다. 이름이 길면 두 줄까지 글씨를 줄여 넣는다.
     * 색과 글꼴은 상점 스킬 띠와 같다. null 이나 빈 글자면 거둔다. 터치는 게임으로 넘긴다.
     */
    fun showPackLabel(text: String?) {
        if (text.isNullOrBlank()) {
            hidePackLabel()
            return
        }
        val m = ScreenLayoutCalculator.getSafeMetrics(context)
        val rect = ScreenLayoutCalculator.packRouteLabelRect(m.widthPx, m.heightPx)
        if (packLabelView != null && packLabelKey == (text to rect)) return
        hidePackLabel()
        if (rect.width() <= 0 || rect.height() <= 0) return

        val font = runCatching { ResourcesCompat.getFont(context, R.font.limbus_title) }.getOrNull()
        val padH = (rect.height() * 0.25f).toInt()
        val padV = (rect.height() * 0.08f).toInt()
        val view = TextView(context).apply {
            gravity = Gravity.CENTER
            includeFontPadding = false
            maxLines = 2
            this.text = text
            alpha = currentAlpha
            background = GradientDrawable().apply {
                cornerRadius = rect.height() / 2f
                setColor(Color.parseColor("#CC140F09"))
                setStroke(1, Color.parseColor("#99B07C28"))
            }
            setPadding(padH, padV, padH, padV)
            typeface = font ?: Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#FFF4CC"))
            // 띠 높이의 절반 크기. 긴 이름은 두 줄까지 들어가게 줄인다
            val maxPx = (rect.height() * 0.50f).toInt().coerceAtLeast(2)
            val minPx = (rect.height() * 0.22f).toInt().coerceIn(1, maxPx - 1)
            setAutoSizeTextTypeUniformWithConfiguration(minPx, maxPx, 1, TypedValue.COMPLEX_UNIT_PX)
        }
        val params = WindowManager.LayoutParams(
            rect.width(),
            rect.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            windowManager.addView(view, params)
            packLabelView = view
            packLabelKey = text to rect
        }
    }

    fun hidePackLabel() {
        packLabelView?.let { runCatching { windowManager.removeView(it) } }
        packLabelView = null
        packLabelKey = null
    }

    private var skillView: View? = null
    private var skillKey: Pair<List<List<Int>?>, Rect>? = null

    fun isSkillCountsVisible(): Boolean = skillView != null

    fun isSkillCountsShowing(counts: List<List<Int>?>): Boolean =
        skillView != null && skillKey?.first == counts && skillKey?.second == skillBarRect()

    private fun skillBarRect(): Rect {
        val m = ScreenLayoutCalculator.getSafeMetrics(context)
        return ScreenLayoutCalculator.shopSinnerBarRect(m.widthPx, m.heightPx)
    }

    /**
     * 상점에서 수감자 초상화 바로 밑에 루트에서 정한 1·2·3스킬 갯수를 띄운다.
     * 수감자마다 초상화 폭만 한 가는 바를 따로 깔고 작은 글씨로 '3·2·1' 을 둔다.
     * 정하지 않은 수감자 자리에는 바도 두지 않는다. 터치는 게임으로 넘긴다.
     */
    fun showSkillCounts(counts: List<List<Int>?>) {
        val rect = skillBarRect()
        if (skillView != null && skillKey?.first == counts && skillKey?.second == rect) return
        hideSkillCounts()
        if (counts.none { it != null }) return
        if (rect.width() <= 0 || rect.height() <= 0) return

        val pitch = rect.width() / 12f
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            alpha = currentAlpha
        }
        // 수감자마다 바를 따로 둔다. 칸 폭의 양옆을 조금씩 비워 바 사이를 띄운다.
        val sideInset = (pitch * 0.05f).toInt()
        // 글씨는 예전(띠 33px 의 0.68배)보다 2sp 크게. 띠 높이를 넘지 않게 막는다.
        val textPx = (rect.height() * 0.5f + 2f * context.resources.displayMetrics.scaledDensity)
            .coerceAtMost(rect.height() * 0.82f)
        val font = runCatching { ResourcesCompat.getFont(context, R.font.limbus_title) }.getOrNull()
        counts.take(12).forEachIndexed { i, c ->
            row.addView(TextView(context).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                maxLines = 1
                text = c?.joinToString("·") ?: ""
                if (c != null) {
                    background = InsetDrawable(GradientDrawable().apply {
                        cornerRadius = rect.height() / 2f
                        setColor(Color.parseColor("#CC140F09"))
                        setStroke(1, Color.parseColor("#99B07C28"))
                    }, sideInset, 0, sideInset, 0)
                }
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textPx)
                typeface = font ?: Typeface.DEFAULT_BOLD
                setTextColor(Color.parseColor("#FFF4CC"))
                layoutParams = LinearLayout.LayoutParams(
                    (pitch * (i + 1)).toInt() - (pitch * i).toInt(),
                    LinearLayout.LayoutParams.MATCH_PARENT
                )
            })
        }
        val params = WindowManager.LayoutParams(
            rect.width(),
            rect.height(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = rect.left
            y = rect.top
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            windowManager.addView(row, params)
            skillView = row
            skillKey = counts to rect
        }
    }

    fun hideSkillCounts() {
        skillView?.let { runCatching { windowManager.removeView(it) } }
        skillView = null
        skillKey = null
    }

    private fun createOverlayWindow(spec: ScreenLayoutCalculator.OverlayLayoutSpec) {
        val container = FrameLayout(context).apply {
            alpha = currentAlpha
            minimumWidth = 0
            minimumHeight = 0
            // 묶음을 감싸던 황동색 독 프레임(bg_rivet_gift_dock)을 쓰지 않는다.
            // 배경이 없으므로 안쪽 여백도 두지 않아 창이 아이콘에 딱 맞는다.
            setPadding(0, 0, 0, 0)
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
        container.setPadding(0, 0, 0, 0)
        val perColumn = spec.perColumn
        val rows = minOf(giftCount, perColumn).coerceAtLeast(1)
        val cols = ((giftCount + perColumn - 1) / perColumn).coerceAtLeast(1)
        params.width = cols * spec.iconSizePx + (cols - 1) * spec.iconGapPx
        params.height = rows * spec.iconSizePx + (rows - 1) * spec.iconGapPx
        params.x = spec.x
        params.y = spec.y
        container.requestLayout()
        runCatching { windowManager.updateViewLayout(container, params) }
    }

    private fun renderGifts(
        gifts: List<GiftData>,
        acquiredGiftIds: Set<String>,
        targetGiftIds: Set<String>,
        spec: ScreenLayoutCalculator.OverlayLayoutSpec
    ) {
        val container = columnsLayout ?: return
        container.removeAllViews()
        val perColumn = spec.perColumn
        val colCount = ((gifts.size + perColumn - 1) / perColumn).coerceAtLeast(1)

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
            }.also { container.addView(it) }
        }

        gifts.forEachIndexed { idx, gift ->
            val col = (idx / perColumn).coerceAtMost(colCount - 1)
            val row = idx % perColumn
            val isAcquired = acquiredGiftIds.contains(gift.id)
            val isTarget = !isAcquired && targetGiftIds.contains(gift.id)

            // 색에 투명도를 섞지 않는다. 반투명하게 보이는 정도는 투명도 슬라이더
            // (rootView.alpha) 하나로만 정한다. 예전에는 여기에 0x66~0xAA 가 박혀 있어서
            // 슬라이더를 100% 로 올려도 실제로는 40~67% 까지밖에 진해지지 않았다.
            val bgColor = when {
                // 획득: 어두운 이끼색. 아이콘이 채움 영역을 거의 덮으므로 둥근 모서리에만 비친다.
                isAcquired -> Color.parseColor("#FF1C3320")
                isTarget -> GiftCellColor.PICKED
                else -> GiftCellColor.NORMAL
            }
            val borderColor = when {
                isAcquired -> Color.parseColor("#FF8C6F3F")
                isTarget -> Color.parseColor("#FFF7D070")
                else -> Color.parseColor("#FFC9A96E")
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

            // 키워드 마크(오른쪽 아래). 공통 기프트는 붙지 않는다.
            KeywordMark.attach(cell, repository.keywordOf(gift))
            TierMark.attach(cell, repository.tierOf(gift))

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
                        // 순수 검정(#99000000)으로 어둡게만 하던 것을 아주 옅은 초록으로 바꾼다.
                        // 아이콘 전체를 덮는 필터라 색 변화가 실제로 보이는 건 여기다.
                        // 체크 표시에 더해 색으로도 획득 여부가 구분된다.
                        setColorFilter(Color.parseColor("#990E2B16"), PorterDuff.Mode.SRC_ATOP)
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
                    typeface = runCatching { ResourcesCompat.getFont(context, R.font.limbus_title) }.getOrNull() ?: Typeface.DEFAULT
                    setTextColor(
                        when {
                            isAcquired -> Color.parseColor("#FFA8C2A4")
                            isTarget -> Color.parseColor("#FFF4CC")
                            else -> Color.parseColor("#F0E6D2")
                        }
                    )
                    maxLines = 2
                }
                cell.addView(tv)
            }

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
