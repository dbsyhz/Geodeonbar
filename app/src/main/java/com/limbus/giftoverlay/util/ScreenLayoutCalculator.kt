package com.limbus.giftoverlay.util

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * 갤럭시 S26 울트라(고해상도 QHD+ · 펀치홀)부터 일반 16:9 / 20:9 / 21:9 스마트폰,
 * 태블릿, 폴더블 기기까지 UI 오류 없이 동일한 비율로 좌표를 계산합니다.
 *
 * Limbus Company(Unity)의 화면 스케일링 기준:
 * - 중앙 팝업(기프트 획득 창 등): 화면 높이(H)에 비례하는 16:9 참조 폭을 중앙 정렬
 * - 좌측 HUD(층수·테마팩 이름): 좌측 안전 영역(컷아웃 제외) 기준으로 H 비율 배치
 * - 우측 패널(기프트 관측 3슬롯): 우측 안전 영역 기준으로 H 비율 배치
 */
object ScreenLayoutCalculator {

    data class SafeMetrics(
        val widthPx: Int,
        val heightPx: Int,
        val density: Float,
        val safeLeft: Int,
        val safeTop: Int,
        val safeRight: Int,
        val safeBottom: Int
    ) {
        val usableWidth: Int get() = (widthPx - safeLeft - safeRight).coerceAtLeast(1)
        val usableHeight: Int get() = (heightPx - safeTop - safeBottom).coerceAtLeast(1)
    }

    data class OverlayLayoutSpec(
        val x: Int,
        val y: Int,
        val iconSizePx: Int,
        val iconGapPx: Int,
        val paddingPx: Int,
        val maxColumns: Int,
        val borderWidthPx: Int
    )

    data class OcrRois(
        val mapFloorPack: Rect,
        val acquireHeader: Rect,
        val acquireName: Rect,
        val obsHeader: Rect,
        val obsSlots: List<Rect>,
        val giftListHeader: Rect,
        val giftListBody: Rect,
        val themeGiftSlots: List<Rect>,
        val ownedTabBox: Rect,
        val packSelectHeader: Rect,
        val shopHeader: Rect,
        val enterButton: Rect,
        val victoryHeader: Rect
    )

    fun getSafeMetrics(context: Context): SafeMetrics {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val density = context.resources.displayMetrics.density

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = runCatching { wm.maximumWindowMetrics }.getOrElse { wm.currentWindowMetrics }
            val bounds = metrics.bounds
            val insets = runCatching {
                metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.systemBars()
                )
            }.getOrNull()
            SafeMetrics(
                widthPx = bounds.width(),
                heightPx = bounds.height(),
                density = density,
                safeLeft = insets?.left ?: 0,
                safeTop = insets?.top ?: 0,
                safeRight = insets?.right ?: 0,
                safeBottom = insets?.bottom ?: 0
            )
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            SafeMetrics(
                widthPx = dm.widthPixels,
                heightPx = dm.heightPixels,
                density = density,
                safeLeft = 0,
                safeTop = 0,
                safeRight = 0,
                safeBottom = 0
            )
        }
    }

    /**
     * 어떤 기기·해상도에서도 화면을 과도하게 가리지 않도록 높이 비율로 아이콘 크기를 자동 계산하고,
     * 펀치홀(DisplayCutout)과 게임 좌측 상단 UI('1층 탐사 중 / 팩 이름') 바로 아래에 배치합니다.
     */
    /**
     * 오버레이 크기 슬라이더(0~100, 기준점 30 = 1.0배)를 배율로 변환합니다.
     * 0 -> 0.65배, 30 -> 1.00배(기본), 100 -> 1.90배
     */
    fun sizeProgressToScale(progress: Int): Float {
        val p = progress.coerceIn(0, 100)
        return if (p <= 30) {
            0.65f + (p / 30f) * 0.35f
        } else {
            1.0f + ((p - 30f) / 70f) * 0.90f
        }
    }

    fun computeOverlayLayout(metrics: SafeMetrics, sizeScale: Float = 1.0f): OverlayLayoutSpec {
        val h = metrics.heightPx.toFloat()
        val d = metrics.density
        val clampedScale = sizeScale.coerceIn(0.55f, 2.1f)

        fun dp(value: Float): Int = (value * d).roundToInt()

        val baseIconSize = (h * 0.060f).roundToInt().coerceIn(dp(24f), dp(40f))
        val iconSize = (baseIconSize * clampedScale).roundToInt().coerceIn(dp(16f), dp(84f))
        val iconGap = (iconSize * 0.12f).roundToInt().coerceIn(dp(2f), dp(10f))
        val padding = (iconSize * 0.16f).roundToInt().coerceIn(dp(3f), dp(14f))
        val borderWidth = (dp(1.5f) * clampedScale.coerceIn(0.85f, 1.5f)).roundToInt().coerceAtLeast(2)

        // 왼쪽 벽에 딱 붙여 세로 1열로 나열 (중앙 맵 노드와 겹침 최소화)
        val maxColumns = 1

        // 왼쪽 벽(펀치홀 안전 영역 바로 옆)에 밀착 배치
        val x = metrics.safeLeft
        // 던전 맵 상단 기프트 바 + '1층 탐사 중 / 팩 이름' 아래(높이의 25%)
        val y = (h * 0.25f).roundToInt()

        return OverlayLayoutSpec(
            x = x,
            y = y,
            iconSizePx = iconSize,
            iconGapPx = iconGap,
            paddingPx = padding,
            maxColumns = maxColumns,
            borderWidthPx = borderWidth
        )
    }

    /**
     * 캡처된 비트맵(w x h)에서 기기 비율과 무관하게 정확한 OCR 영역을 계산합니다.
     */
    fun computeOcrRois(width: Int, height: Int, safeLeft: Int = 0, safeRight: Int = 0): OcrRois {
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val refW = h * (16f / 9f) // Unity 16:9 높이 기준 참조 폭

        fun clampRect(x1: Float, y1: Float, x2: Float, y2: Float): Rect {
            val left = x1.roundToInt().coerceIn(0, (width - 1).coerceAtLeast(0))
            val top = y1.roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))
            val right = x2.roundToInt().coerceIn(left + 1, width.coerceAtLeast(left + 1))
            val bottom = y2.roundToInt().coerceIn(top + 1, height.coerceAtLeast(top + 1))
            return Rect(left, top, right, bottom)
        }

        // 1) 던전 맵 좌측 상단: 'N층 탐사 중' + '테마팩 이름'
        val leftAnchor = safeLeft.toFloat()
        val mapFloorPack = clampRect(
            0f,
            h * 0.10f,
            leftAnchor + h * 0.65f,
            h * 0.36f
        )

        // 2) 기프트 획득 팝업 헤더 ('E.G.O 기프트를 획득했습니다.') - 중앙 기준
        val acquireHeader = clampRect(
            cx - refW * 0.30f,
            h * 0.10f,
            cx + refW * 0.30f,
            h * 0.28f
        )

        // 3) 기프트 획득 팝업 이름 영역 (단일 중앙 카드 + 다중 카드 전체 커버)
        val acquireName = clampRect(
            cx - refW * 0.38f,
            h * 0.44f,
            cx + refW * 0.38f,
            h * 0.78f
        )

        // 4) 시작 기프트 관측 화면 우측 패널 ('선택한 E.G.O 기프트' 및 3슬롯) - 우측 기준
        val rightAnchor = w - safeRight.toFloat()
        val obsHeader = clampRect(
            rightAnchor - h * 0.84f,
            h * 0.135f,
            rightAnchor - h * 0.30f,
            h * 0.225f
        )

        val obsSlots = listOf(
            clampRect(rightAnchor - h * 0.63f, h * 0.235f, rightAnchor - h * 0.12f, h * 0.305f),
            clampRect(rightAnchor - h * 0.63f, h * 0.425f, rightAnchor - h * 0.12f, h * 0.495f),
            clampRect(rightAnchor - h * 0.63f, h * 0.615f, rightAnchor - h * 0.12f, h * 0.685f)
        )

        // 5) E.G.O 기프트(보유) 화면 헤더 및 좌측 선택 기프트 파란 배너
        val giftListHeader = clampRect(
            cx - refW * 0.20f,
            h * 0.05f,
            cx + refW * 0.35f,
            h * 0.25f
        )
        val giftListBody = clampRect(
            cx - refW * 0.305f,
            h * 0.220f,
            cx - refW * 0.055f,
            h * 0.345f
        )

        val slotStartX = cx - refW * 0.006f
        val slotStartY = h * 0.375f
        val slotSize = h * 0.128f
        val slotStepX = h * 0.154f
        val slotStepY = h * 0.154f
        val themeGiftSlots = buildList {
            for (r in 0..1) {
                for (c in 0..4) {
                    val sx = slotStartX + c * slotStepX
                    val sy = slotStartY + r * slotStepY
                    add(clampRect(sx, sy, sx + slotSize, sy + slotSize))
                }
            }
        }

        val ownedTabBox = clampRect(
            cx - refW * 0.020f,
            h * 0.175f,
            cx + refW * 0.095f,
            h * 0.258f
        )

        return OcrRois(
            mapFloorPack = mapFloorPack,
            acquireHeader = acquireHeader,
            acquireName = acquireName,
            obsHeader = obsHeader,
            obsSlots = obsSlots,
            giftListHeader = giftListHeader,
            giftListBody = giftListBody,
            themeGiftSlots = themeGiftSlots,
            ownedTabBox = ownedTabBox,
            packSelectHeader = clampRect(cx - refW * 0.24f, h * 0.01f, cx + refW * 0.24f, h * 0.145f),
            shopHeader = clampRect(0f, h * 0.01f, leftAnchor + h * 0.65f, h * 0.135f),
            enterButton = clampRect(rightAnchor - h * 0.46f, h * 0.72f, rightAnchor, h * 0.90f),
            victoryHeader = clampRect(cx + refW * 0.05f, h * 0.05f, cx + refW * 0.48f, h * 0.25f)
        )
    }
}
