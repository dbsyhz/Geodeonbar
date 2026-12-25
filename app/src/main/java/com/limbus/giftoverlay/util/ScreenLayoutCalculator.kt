package com.limbus.giftoverlay.util

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 갤럭시 S26 울트라(고해상도 QHD+ · 펀치홀)부터 일반 16:9 / 20:9 / 21:9 스마트폰,
 * 태블릿, 폴더블 기기까지 UI 오류 없이 동일한 비율로 좌표를 계산합니다.
 *
 * Limbus Company(Unity)의 화면 스케일링 기준 ([GameFrame] 참고, H 는 게임 UI 높이):
 * - 중앙 팝업(기프트 획득 창 등): 화면 높이(H)에 비례하는 16:9 참조 폭을 중앙 정렬
 * - 좌측 HUD(층수·테마팩 이름): 좌측 안전 영역(컷아웃 제외) 기준으로 H 비율 배치
 * - 우측 패널(기프트 관측 3슬롯): 우측 안전 영역 기준으로 H 비율 배치
 */
object ScreenLayoutCalculator {

    /** 게임이 세로에 맞춰 그리는 가장 좁은 화면 비율. 이보다 좁으면 가로에 맞춘다. */
    private const val GAME_REF_W = 2340f
    private const val GAME_REF_H = 1080f

    /**
     * 게임 UI 가 실제로 그려지는 틀.
     *
     * 림버스는 2340x1080(19.5:9) 이상으로 넓은 화면에서는 세로에 맞춰 그린다. 그보다
     * 좁은 화면(폴드 안쪽 화면, 16:9·16:10 태블릿)에서는 가로에 맞춰 그리고 위아래가
     * 남는다. 이때 UI 는 통째로 줄어들 뿐 가로 배치는 그대로고, 세로는 요소마다
     * 붙는 자리가 다르다.
     *
     * 폴드7 안쪽 화면(2184x1968) 실측: 2340x1080 스크린샷을 2184/2340 배로 줄이면
     * 가로는 어긋남 0 으로 겹친다. 세로는 팝업·상점·팩 선택·관측 창이 전부 +480
     * (가운데), 좌상단 층 표시와 우상단 버튼은 +0(위), 아래 인격 바와 '나가기' 는
     * +960(아래) 내려가 있다. 1968 - 2184·1080/2340 = 960 이라 셋이 정확히 맞는다.
     *
     * [h] 는 UI 가 들어가는 높이다. 넓은 화면에서는 실제 높이와 같고 밀림은 모두 0 이라,
     * 지금까지의 계산이 그대로 나온다.
     */
    class GameFrame(val width: Int, val height: Int) {
        val h: Float =
            if (width * GAME_REF_H >= GAME_REF_W * height) height.toFloat()
            else width * GAME_REF_H / GAME_REF_W
        /** 세로 가운데 정렬 요소가 내려오는 양 */
        val center: Float = (height - h) / 2f
        /** 아래에 붙는 요소가 내려오는 양 */
        val bottom: Float = height - h
        /** 가로에 맞춰 그리는 좁은 화면(폴드 안쪽 화면, 태블릿)인지 */
        val isNarrow: Boolean = h < height
    }

    /** 좁은 화면에서 왼쪽 기프트 아이콘 기본 크기를 키우는 배율 */
    private const val NARROW_ICON_SCALE = 1.3f

    /** 가로 화면 기준 틀. 세로로 들어온 크기도 긴 변을 가로로 본다. */
    fun landscapeFrame(width: Int, height: Int): GameFrame =
        GameFrame(maxOf(width, height), minOf(width, height))

    /** 덱 바에 들어가는 인격 수 */
    const val PARTY_SLOT_COUNT = 12

    /**
     * 저장된 덱 바 이미지 안에서 인격 그림만 잘라내기 위한 비율.
     *
     * 1080p 스크린샷 실측: 칸 간격이 141.18px, 첫 칸 중심이 x=393, 12칸의 가운데가
     * 화면 중앙과 일치한다. 육각 틀을 12칸 겹쳐 공통 픽셀만 남기면 틀 모양이
     * 정확히 나오는데, 그 안쪽에 들어가는 최대 사각형이 칸 기준 x 44~97, y 38~86 이다.
     * 틀도 체력 숫자도 레벨 동전도 닿지 않는다.
     */
    private const val PARTY_SLOT_STEP = 0.08170f      // 이미지 가로 대비 칸 간격
    private const val PARTY_FACE_HALF_W = 0.01534f    // 이미지 가로 대비 얼굴 반폭
    private const val PARTY_FACE_TOP = 0.26923f       // 이미지 세로 대비
    private const val PARTY_FACE_BOTTOM = 0.61111f

    /**
     * 덱 바 이미지에서 index 번째 인격 그림의 사각형.
     * 범위를 벗어나면 null 을 돌려준다.
     */
    fun partyFaceRect(index: Int, imageWidth: Int, imageHeight: Int): Rect? {
        if (index !in 0 until PARTY_SLOT_COUNT) return null
        val centerX = (0.5f + (index - (PARTY_SLOT_COUNT - 1) / 2f) * PARTY_SLOT_STEP) * imageWidth
        val halfW = PARTY_FACE_HALF_W * imageWidth
        val left = (centerX - halfW).roundToInt().coerceIn(0, imageWidth - 1)
        val right = (centerX + halfW).roundToInt().coerceIn(left + 1, imageWidth)
        val top = (PARTY_FACE_TOP * imageHeight).roundToInt().coerceIn(0, imageHeight - 1)
        val bottom = (PARTY_FACE_BOTTOM * imageHeight).roundToInt().coerceIn(top + 1, imageHeight)
        return Rect(left, top, right, bottom)
    }

    /**
     * 테마팩 선택 화면의 칸 나누기.
     *
     * 2340x1080 실측: 다섯 장이 뜰 때 칸 경계가 x=209.5, 588.5, 974.5, 1359.5,
     * 1746.5, 2125.5 다. 양 끝 사이가 1916px 로 16:9 참조 폭(1920)과 같고
     * 가운데도 화면 중앙과 맞는다. 즉 간격은 참조 폭의 5분의 1이다.
     *
     * 그런데 뜨는 장수는 다섯이 아닐 수 있다. 시지프 가호 중 '테마팩 목록 +1'
     * 을 주는 것이 둘 있어서, 하나만 켜면 네 장, 둘 다 켜면 다섯 장이 뜬다.
     * 네 장짜리 화면을 실측하니 카드 중심이 595.5, 978.5, 1361.5, 1744.5 로,
     * 간격은 그대로인데 자리가 반 칸씩 밀려 있었다.
     *
     * 그래서 칸 수를 세지 않는다. 카드가 놓일 수 있는 자리는 두 가지뿐이다.
     * 홀수 장이면 한 장이 화면 한가운데에 오고, 짝수 장이면 가운데를 비우고
     * 반 칸씩 좌우로 벌어진다. 읽은 글자 중심들이 어느 쪽에 잘 맞는지만
     * 보고 고르면, 세 장이든 여섯 장이든 같은 식으로 맞는다.
     */
    const val PACK_COLUMN_COUNT = 5

    /** 칸의 윗변과 높이. 실측 y 197~858 (1080 기준). */
    const val PACK_FRAME_TOP_RATIO = 0.182f
    const val PACK_FRAME_HEIGHT_RATIO = 0.613f

    /** 칸 하나의 가로 폭. 카드가 몇 장이든 이 값은 변하지 않는다. */
    fun packColumnPitchPx(width: Int, height: Int): Float = packColumnWidthPx(width, height)

    private fun packColumnWidthPx(width: Int, height: Int): Float =
        GameFrame(width, height).h * 16f / 9f / PACK_COLUMN_COUNT

    /**
     * 읽은 글자 중심(px)을 격자에 맞춰 칸 한가운데로 옮긴다.
     * halfPhase 가 true 면 짝수 장 배치, false 면 홀수 장 배치다.
     */
    fun packSnapCenterPx(centerXPx: Float, width: Int, height: Int, halfPhase: Boolean): Float {
        val pitch = packColumnWidthPx(width, height)
        val mid = width / 2f
        if (pitch <= 0f) return mid
        val phase = if (halfPhase) 0.5f else 0f
        val k = ((centerXPx - mid) / pitch - phase).roundToInt()
        return mid + (k + phase) * pitch
    }

    /** 위와 같되 화면 가로 대비 비율로 돌려준다. */
    fun packSnapCenterRatio(centerXPx: Float, width: Int, height: Int, halfPhase: Boolean): Float =
        (packSnapCenterPx(centerXPx, width, height, halfPhase) / width.coerceAtLeast(1))
            .coerceIn(0f, 1f)

    /** 칸 한가운데에서 얼마나 벗어나 있는지. 칸 너비를 1 로 본 값. */
    fun packSnapOffset(centerXPx: Float, width: Int, height: Int, halfPhase: Boolean): Float {
        val pitch = packColumnWidthPx(width, height)
        if (pitch <= 0f) return 1f
        return abs(centerXPx - packSnapCenterPx(centerXPx, width, height, halfPhase)) / pitch
    }

    /**
     * 카드가 놓여 있을 칸들의 가운데 x(px). 카드는 좌우 대칭이므로 글자가 보인 가장 바깥
     * 칸까지를 카드 자리로 본다. 다섯 장 자리 밖의 글자는 카드가 아니다. 왼쪽 끝 '드래그'
     * 를 칸으로 세어, 다섯 장을 다 읽고도 양 끝에 두 칸이 비었다며 띠를 세 번 더 읽었다
     * (12/25 진단: 멈춘 화면 224장 중 152장, 0.32초면 될 것이 0.57초).
     */
    fun packCardCentersPx(seenXPx: List<Float>, width: Int, height: Int, halfPhase: Boolean): List<Float> {
        val pitch = packColumnWidthPx(width, height)
        if (pitch <= 0f) return emptyList()
        val mid = width / 2f
        val phase = if (halfPhase) 0.5f else 0f
        val edge = PACK_COLUMN_COUNT / 2f
        val outermost = seenXPx.map { (it - mid) / pitch }
            .filter { abs(it) <= edge }
            .maxOfOrNull { abs((it - phase).roundToInt() + phase) } ?: return emptyList()
        return (-PACK_COLUMN_COUNT..PACK_COLUMN_COUNT).map { it + phase }
            .filter { abs(it) <= outermost + 0.01f }
            .map { mid + it * pitch }
            .filter { it > 0 && it < width }
    }

    /**
     * 읽은 글자 중심들을 보고 짝수 장 배치인지 가린다.
     * 두 배치의 어긋난 거리를 각각 더해 작은 쪽을 고른다. 한쪽이 맞으면
     * 다른 쪽은 반 칸씩 어긋나므로 장수가 섞여도 흔들리지 않는다.
     */
    fun packGridHalfPhase(centersXPx: List<Float>, width: Int, height: Int): Boolean {
        if (centersXPx.isEmpty()) return false
        var even = 0f
        var odd = 0f
        for (c in centersXPx) {
            odd += abs(c - packSnapCenterPx(c, width, height, false))
            even += abs(c - packSnapCenterPx(c, width, height, true))
        }
        return even < odd
    }

    /**
     * 상점 아래 수감자 초상화 12개 바로 밑의 띠. 칸 하나가 수감자 한 명이다.
     *
     * 게임은 내비게이션 바 자리까지 덮어 그리므로 안전 영역이 아니라 화면 왼쪽
     * 끝을 기준으로 잰다. 안전 영역 끝에 맞췄더니 바 폭(약 100px)만큼 오른쪽으로
     * 밀렸다. 게임은 늘 가로이므로 짧은 변을 높이로 쓴다.
     * 2340x1080 실측: 초상화 중심 x = 182 + 140·i, 초상화 아래 끝 y ≈ 1020, 그 밑은
     * 화면 끝까지 비어 있다. 예전에는 초상화 위(y 859~892)에 두었는데 게임의 공명
     * 표시(1·1·4) 자리와 겹쳐 아래로 옮겼다(2026-12-16).
     */
    fun shopSinnerBarRect(width: Int, height: Int): Rect {
        val f = landscapeFrame(width, height)
        val h = f.h
        val w = f.width
        val left = h * SHOP_SINNER_FIRST_LEFT
        // 인격 바는 화면 아래에 붙는다.
        return Rect(
            left.roundToInt(),
            // 초상화 아래 끝(0.944)에서 조금 띄우고, 글씨가 안 잘리게 예전보다 높게(33 -> 44px)
            (h * 0.950f + f.bottom).roundToInt(),
            (left + h * SHOP_SINNER_PITCH * 12).roundToInt().coerceAtMost(w),
            (h * 0.991f + f.bottom).roundToInt()
        )
    }

    /** 상점 초상화 사이 간격(높이 비율). 140 / 1080 */
    const val SHOP_SINNER_PITCH = 0.1296f
    /** 첫 초상화 칸의 왼쪽 끝(높이 비율). (182 - 70) / 1080 */
    private const val SHOP_SINNER_FIRST_LEFT = 0.1037f

    /**
     * 테마팩 선택 화면 왼쪽 위, '테마팩 관측' 버튼과 'N층 테마팩 선택' 제목 사이의 빈자리.
     * 루트에서 고른 팩 이름을 띄운다.
     *
     * 2340x1080 실측: 관측 버튼 오른쪽 끝 x≈465, 제목 왼쪽 끝 x≈985(가운데 정렬),
     * 버튼 줄 y 45~115. 그 사이 x 502~943 을 쓴다. 왼쪽은 상점 수감자 띠처럼 화면
     * 왼쪽 끝에서 잰다. 폴드(2184x1968) 실측: 버튼 줄은 위에 붙고(+0) 제목만 가운데로
     * 내려가므로 버튼 줄에 맞춘다. 가로는 UI 높이 배율 그대로 줄어든다.
     */
    fun packRouteLabelRect(width: Int, height: Int): Rect {
        val f = landscapeFrame(width, height)
        val h = f.h
        val cx = f.width / 2f
        return Rect(
            (h * 0.465f).roundToInt(),
            (h * 0.042f).roundToInt(),
            (cx - h * 0.21f).roundToInt(),
            (h * 0.106f).roundToInt()
        )
    }

    /** 칸 하나를 덮는 사각형. 가로는 격자 간격 그대로, 세로는 실측 비율. */
    fun packRectAt(centerXRatio: Float, width: Int, height: Int): Rect {
        val f = GameFrame(width, height)
        val pitch = packColumnWidthPx(width, height)
        val cx = centerXRatio * width
        val top = (f.h * PACK_FRAME_TOP_RATIO + f.center).roundToInt()
        val h = (f.h * PACK_FRAME_HEIGHT_RATIO).roundToInt()
        return Rect(
            (cx - pitch / 2f).roundToInt(),
            top,
            (cx + pitch / 2f).roundToInt(),
            top + h
        )
    }

    /**
     * 덱 카드 한 장에서 인격 그림만 남기는 창. 카드 폭·높이 대비 비율이다.
     *
     * 2340x1080 실측. 카드 한 장이 229x340 이고, 그 안에 게임이 자기 UI 를
     * 그려 둔다. 금색 장식 테두리가 사방 최대 20px, 왼쪽 위 동기화 갈매기가
     * y 52px 까지, 아래쪽 Lv 과 인격 이름이 y 210px 부터다. 오른쪽 위
     * 별 배지는 열두 장 중 가장 왼쪽으로 나온 것이 x 163px(0.712)이지만
     * 세로로는 0.18 까지만 내려오고, 그 아래 +0 과 검은 네모는
     * x 191px(0.834)부터다. 그래서 위를 0.160 으로 내려 별 배지를 피하고
     * 오른쪽은 검은 네모 앞 0.800 까지 당겨, 인물이 가운데 오게 했다.
     * 오른쪽 여유는 0.034(약 8px) 라 여기가 거의 한계다.
     *
     * 세로도 더 넓히기 어렵다. 위는 왼쪽 위 갈매기가 y 0.155 까지 내려와
     * 0.160 이 한계고, 아래는 'Lv.' 글자가 막는다. 이름이 세 줄인 인격은
     * 그 글자가 y 0.605 까지 올라와서, 열두 장 모두 깨끗한 선은 0.615 다.
     * 더 내리려면 가로를 0.600 까지 줄여 'Lv.' 를 피해야 하는데, 그러면
     * 폭이 37% 깎여 인물 얼굴이 잘린다.
     *
     * 테두리 안에 테두리가 생기지 않도록, 저장은 카드 전체로 해 두고
     * 보여 줄 때만 이 창으로 좁힌다. 나중에 창을 다시 잡아도 기록을
     * 새로 찍을 필요가 없다.
     */
    const val DECK_FACE_LEFT = 0.255f
    const val DECK_FACE_TOP = 0.160f
    const val DECK_FACE_RIGHT = 0.800f
    const val DECK_FACE_BOTTOM = 0.615f

    /** 덱 편성 화면의 카드 배치. 6칸씩 두 줄. */
    const val DECK_CARD_COLUMNS = 6

    /**
     * 덱 편성 화면에서 인격 카드 그림만 잘라내기 위한 비율.
     *
     * 2340x1080 실측: 카드 한 칸의 가로 간격이 241.5px, 1번 카드 왼쪽이 x=427,
     * 화면 가운데가 x=1170 이므로 1번 카드 왼쪽은 중앙에서 -743px 떨어져 있다.
     * 16:9 참조 폭(1920) 으로 환산하면 -0.387. 윗줄 카드는 y=152 부터 340px,
     * 아랫줄은 y=515 부터 같은 높이다.
     *
     * 카드 안에서는 좌우 테두리를 조금 물리고, 아래쪽은 'Lv. 60' 글자가
     * 들어오지 않도록 카드 높이의 60% 에서 끊는다.
     *
     * 하단 인격 바의 53x48 과 달리 여기서는 212x207 이 나온다. 가로 4배다.
     */
    private const val DECK_FIRST_LEFT = -0.387f     // 참조 폭 대비, 화면 중앙 기준
    private const val DECK_CARD_STEP = 0.12578f     // 참조 폭 대비 칸 간격
    private const val DECK_CARD_WIDTH = 0.11927f    // 참조 폭 대비 칸 너비
    private const val DECK_ROW_TOP_1 = 0.14074f     // 화면 높이 대비
    private const val DECK_ROW_TOP_2 = 0.47685f
    private const val DECK_CARD_HEIGHT = 0.31481f
    // 카드를 통째로 뜬다. 예전에는 위쪽 57% 만 떠 왔는데(IN_BOTTOM 0.60),
    // 그 잘린 칸에 아래 DECK_FACE_* 창을 다시 들이대는 바람에 이마와 눈만
    // 남고 얼굴이 잘렸다. 창은 카드 한 장 전체를 기준으로 잰 값이므로,
    // 저장도 카드 전체로 해야 둘이 맞는다.
    private const val DECK_IN_LEFT = 0f             // 카드 너비 대비
    private const val DECK_IN_RIGHT = 1f
    private const val DECK_IN_TOP = 0f              // 카드 높이 대비
    private const val DECK_IN_BOTTOM = 1f

    /**
     * 덱 편성 화면에서 index 번째 인격 그림의 사각형.
     * 화면 가운데를 기준으로 재므로 가로로 넓은 기기에서도 그대로 맞는다.
     */
    fun deckCardRect(index: Int, width: Int, height: Int): Rect? {
        if (index !in 0 until PARTY_SLOT_COUNT) return null
        val f = GameFrame(width, height)
        val refW = f.h * 16f / 9f
        val cx = width / 2f
        val col = index % DECK_CARD_COLUMNS
        val row = index / DECK_CARD_COLUMNS
        val cardLeft = cx + (DECK_FIRST_LEFT + DECK_CARD_STEP * col) * refW
        val cardW = DECK_CARD_WIDTH * refW
        val cardTop = (if (row == 0) DECK_ROW_TOP_1 else DECK_ROW_TOP_2) * f.h + f.center
        val cardH = DECK_CARD_HEIGHT * f.h

        val left = (cardLeft + cardW * DECK_IN_LEFT).roundToInt().coerceIn(0, width - 1)
        val right = (cardLeft + cardW * DECK_IN_RIGHT).roundToInt().coerceIn(left + 1, width)
        val top = (cardTop + cardH * DECK_IN_TOP).roundToInt().coerceIn(0, height - 1)
        val bottom = (cardTop + cardH * DECK_IN_BOTTOM).roundToInt().coerceIn(top + 1, height)
        if (right - left < 24 || bottom - top < 24) return null
        return Rect(left, top, right, bottom)
    }

    /**
     * 하단 인격 아이콘 바의 윗변 비율. 1080p 스크린샷에서 육각 초상화 테두리가
     * y=922 부터 시작하는 것을 실측해 얻었다(922/1080 = 0.853).
     */
    private const val PORTRAIT_BAR_TOP_RATIO = 0.853f

    /** 인격 바와 오버레이 사이에 남겨 둘 여백 */
    private const val PORTRAIT_BAR_MARGIN_RATIO = 0.012f

    /** 세로 한 줄 개수 상한. 기하 계산이 터무니없는 값을 내놓지 않도록 하는 안전장치. */
    private const val MAX_PER_COLUMN = 20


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
        val borderWidthPx: Int,
        /** 인격 아이콘 바 위까지 들어가는 세로 한 줄 개수. 아이콘 크기에서 자동 계산된다. */
        val perColumn: Int
    )

    data class OcrRois(
        val mapFloorPack: Rect,
        val acquireHeader: Rect,
        val acquireTitle: Rect,
        val acquireName: Rect,
        /** 획득 팝업의 이름 플레이트(단색 배경 + 흰 굵은 글씨). 확정된 기프트만 들어 있다. */
        val acquireNamePlate: Rect,
        /** 획득 팝업의 큰 기프트 아이콘. 이름이 읽히지 않을 때 직접 대조한다. */
        val acquireIcon: Rect,
        /** 획득 팝업에서 아이콘 그림이 그려지는 정사각형. 아이콘 파일을 그대로 겹쳐 볼 때 쓴다. */
        val acquireIconArt: Rect,
        val obsHeader: Rect,
        val obsSlots: List<Rect>,
        val giftListHeader: Rect,
        val giftListBody: Rect,
        val themeGiftSlots: List<Rect>,
        val ownedTabBox: Rect,
        val otherGiftTabsBox: Rect,
        val packSelectHeader: Rect,
        val shopHeader: Rect,
        /** 상점 좌측 '기프트 강화/합성/판매·수감자 회복' 버튼 군집. 밝은 글씨라 가장 잘 읽힌다. */
        val shopPanel: Rect,
        val enterButton: Rect,
        val victoryHeader: Rect,
        /** 하단 인격(덱) 바. OCR 용이 아니라 그대로 잘라 저장하는 영역이다. */
        val partyBar: Rect,
        /** 덱 편성 화면 좌측의 '편성' 머리글. 이 화면을 가려내는 데만 쓴다. */
        val deckHeader: Rect,
        /** 이벤트 결과 보상 카드의 빨간 이름판. 픽셀 검사용이라 OCR 하지 않는다. */
        val eventRewardPlate: Rect,
        /** 이벤트 결과 보상 카드의 제목줄과 이름판. '기프트 ○○ 획득!' 이 들어 있다. */
        val eventRewardCard: Rect,
        /**
         * 이벤트 화면 왼쪽 이야기 글. 판정 결과 화면은 보상 카드 없이 여기에만
         * 'E.G.O 기프트 ○○ 획득!' 을 적는다.
         */
        val eventStory: Rect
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
        // 좁은 화면에서는 게임 UI 가 실제 높이보다 작게 그려진다. 아이콘 크기와
        // 자리는 그 UI 에 맞춘다(층 표시는 위에, 인격 바는 아래에 붙는다).
        val frame = landscapeFrame(metrics.widthPx, metrics.heightPx)
        val h = frame.h
        val d = metrics.density
        val clampedScale = sizeScale.coerceIn(0.55f, 2.1f)

        fun dp(value: Float): Int = (value * d).roundToInt()

        // 기본 아이콘 크기. 0.060 -> 0.066 (+10%). 상·하한도 같은 비율로 올려
        // 클램프에 걸리는 기기(세로로 긴 태블릿 등)에서도 +10% 가 그대로 유지되게 한다.
        // 폴드 안쪽 화면처럼 좁은 화면은 화면이 커서 아이콘이 작아 보이므로 기본을 1.3배로 한다.
        val narrowScale = if (frame.isNarrow) NARROW_ICON_SCALE else 1f
        val baseIconSize = ((h * 0.066f).roundToInt().coerceIn(dp(26.4f), dp(44f)) * narrowScale).roundToInt()
        val iconSize = (baseIconSize * clampedScale).roundToInt().coerceIn(dp(16f), dp(84f))
        val iconGap = (iconSize * 0.12f).roundToInt().coerceIn(dp(2f), dp(10f))
        val padding = (iconSize * 0.16f).roundToInt().coerceIn(dp(3f), dp(14f))
        val borderWidth = (dp(1.5f) * clampedScale.coerceIn(0.85f, 1.5f)).roundToInt().coerceAtLeast(2)

        val maxColumns = 1

        // 왼쪽 벽(펀치홀 안전 영역 바로 옆)에 밀착 배치
        val x = metrics.safeLeft
        // 던전 맵 상단 기프트 바 + 'N층 탐사 중 / 팩 이름' 아래(높이의 25%)에서
        // 아래로 내려가며 나열한다.
        val y = (h * 0.25f).roundToInt()

        // 아래로 내려갈 수 있는 한계는 하단 인격 아이콘 바의 윗변이다.
        // n 개를 쌓으면 높이가 n*icon + (n-1)*gap 이므로, 이를 가용 높이에 맞춘다.
        val usableBottom = h * (PORTRAIT_BAR_TOP_RATIO - PORTRAIT_BAR_MARGIN_RATIO) + frame.bottom
        val availableHeight = (usableBottom - y).coerceAtLeast(iconSize.toFloat())
        val perColumn = ((availableHeight + iconGap) / (iconSize + iconGap))
            .toInt()
            .coerceIn(1, MAX_PER_COLUMN)

        return OverlayLayoutSpec(
            x = x,
            y = y,
            iconSizePx = iconSize,
            iconGapPx = iconGap,
            paddingPx = padding,
            maxColumns = maxColumns,
            borderWidthPx = borderWidth,
            perColumn = perColumn
        )
    }

    /**
     * 캡처된 비트맵(w x h)에서 기기 비율과 무관하게 정확한 OCR 영역을 계산합니다.
     */
    fun computeOcrRois(width: Int, height: Int, safeLeft: Int = 0, safeRight: Int = 0): OcrRois {
        val w = width.toFloat()
        val frame = GameFrame(width, height)
        // 아래 비율은 모두 게임 UI 높이 기준이다. 넓은 화면에서는 실제 높이와 같다.
        val h = frame.h
        val cx = w / 2f
        val refW = h * (16f / 9f) // Unity 16:9 높이 기준 참조 폭

        // y 값은 UI 높이 기준으로 받고, 요소가 붙는 자리만큼 내린다.
        // 기본은 가운데 정렬(팝업·상점·관측 창 등 대부분).
        // 위·아래 중 어디에 붙는지 실측하지 못한 요소는 topShift 와 bottomShift 를
        // 따로 줘서 두 자리를 다 덮는다. 넓은 화면에서는 밀림이 0 이라 똑같다.
        fun clampRect(
            x1: Float, y1: Float, x2: Float, y2: Float,
            topShift: Float = frame.center, bottomShift: Float = topShift
        ): Rect {
            val left = x1.roundToInt().coerceIn(0, (width - 1).coerceAtLeast(0))
            val top = (y1 + topShift).roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))
            val right = x2.roundToInt().coerceIn(left + 1, width.coerceAtLeast(left + 1))
            val bottom = (y2 + bottomShift).roundToInt().coerceIn(top + 1, height.coerceAtLeast(top + 1))
            return Rect(left, top, right, bottom)
        }

        // 1) 던전 맵 좌측 상단: 'N층 탐사 중' + '테마팩 이름'
        val leftAnchor = safeLeft.toFloat()
        //    화면 위에 붙는다.
        val mapFloorPack = clampRect(
            0f,
            h * 0.10f,
            leftAnchor + h * 0.65f,
            h * 0.36f,
            topShift = 0f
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

        // 3-1) 이름 플레이트만 좁게 따로 읽는다.
        //      넓은 acquireName 에는 뒤에 깔린 선택 카드의 글자까지 섞여 들어와
        //      고르지 않은 기프트가 등록될 수 있다. 플레이트에는 확정된 것만 있다.
        val acquireNamePlate = clampRect(
            cx - refW * 0.32f,
            h * 0.565f,
            cx - refW * 0.12f,
            h * 0.725f
        )

        // 3-2) 팝업 중앙 아이콘. 이름 OCR 이 실패해도 아이콘으로 한 번 더 시도한다.
        //      2340x1080 실측: 경고 테두리 타일이 x 607~882, y 314~569 다.
        //      예전 값은 위쪽과 왼쪽을 조금씩 잘라 먹어, 등급 막대가 빠지고
        //      아래로는 빈 패널이 들어왔다.
        val acquireIcon = clampRect(
            cx - refW * 0.294f,
            h * 0.289f,
            cx - refW * 0.149f,
            h * 0.529f
        )

        // 3-3) 타일 안에 아이콘 그림이 놓이는 자리. 팝업 160여 장에서 아이콘 파일을 겹쳐 재 보면
        //      항상 같은 자리, 같은 크기(높이의 18.5%)다.
        val artCx = cx - refW * 0.2193f
        val acquireIconArt = clampRect(
            artCx - h * 0.0925f, h * (0.388f - 0.0925f),
            artCx + h * 0.0925f, h * (0.388f + 0.0925f)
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
            for (r in 0..2) {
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

        // '보유' 오른쪽의 클리어 보상 / 현재 팩 한정 / 등장 가능 세 탭을 한 덩이로.
        // 이 중 하나라도 켜져 있으면 지금 보이는 목록은 보유 목록이 아니다.
        // 실측: 보유 탭이 켜진 화면에서 이 영역의 주황 표본은 0 이었다.
        val otherGiftTabsBox = clampRect(
            cx + refW * 0.101f,
            h * 0.175f,
            cx + refW * 0.434f,
            h * 0.258f
        )

        return OcrRois(
            mapFloorPack = mapFloorPack,
            acquireHeader = acquireHeader,
            // 팝업 제목 띠만. 2340x1080 실측으로 글자가 x -0.169~+0.159,
            // y 0.160~0.222 라 거기에 여유만 붙였다. 넓은 acquireHeader 에는
            // 뒤에 깔린 보상 선택 카드의 '획득 E.G.O 기프트' 라벨이 같이
            // 들어오는데, 그게 팝업 판정을 흔든다.
            acquireTitle = clampRect(
                cx - refW * 0.21f, h * 0.145f,
                cx + refW * 0.20f, h * 0.240f
            ),
            acquireName = acquireName,
            acquireNamePlate = acquireNamePlate,
            acquireIcon = acquireIcon,
            acquireIconArt = acquireIconArt,
            obsHeader = obsHeader,
            obsSlots = obsSlots,
            giftListHeader = giftListHeader,
            giftListBody = giftListBody,
            themeGiftSlots = themeGiftSlots,
            ownedTabBox = ownedTabBox,
            otherGiftTabsBox = otherGiftTabsBox,
            packSelectHeader = clampRect(cx - refW * 0.24f, h * 0.01f, cx + refW * 0.24f, h * 0.18f),
            // 기존 0.135h 에서 제목('특별한 상점')이 아래쪽에서 잘려 OCR 이 실패했다
            shopHeader = clampRect(0f, h * 0.01f, leftAnchor + h * 0.70f, h * 0.20f),
            shopPanel = clampRect(leftAnchor + h * 0.12f, h * 0.40f, leftAnchor + h * 0.72f, h * 0.68f),
            // 노드 '입장' 은 폴드 실측으로 가운데에 붙는다. '전투 시작'(전투 배치 화면)은
            // 아직 실측하지 못해 아래 자리까지 함께 덮는다.
            enterButton = clampRect(
                rightAnchor - h * 0.46f, h * 0.72f, rightAnchor, h * 0.94f,
                topShift = frame.center, bottomShift = frame.bottom
            ),
            // 전투 승리·패배 오른쪽 패널은 폴드 실측으로 가운데에 붙는다.
            victoryHeader = clampRect(cx + refW * 0.05f, h * 0.05f, rightAnchor, h * 0.27f),
            // 1080p 실측: 인격 육각 테두리가 y=921~1039, x=333~2006.
            // 체력·레벨 숫자까지 들어오도록 아래위를 조금 넉넉히 잡는다.
            // 인격 바는 화면 아래에 붙는다.
            partyBar = clampRect(
                cx - refW * 0.45f, h * 0.840f, cx + refW * 0.45f, h * 0.970f,
                topShift = frame.bottom
            ),
            // 덱 편성 화면 좌측 목록의 머리글 '편성'. 좌측 패널은 화면 왼쪽 끝에
            // 붙으므로 층 HUD 와 같이 safeLeft 기준으로 잡는다.
            // 2340x1080 실측: 글자 상자가 x 150~345, y 388~428.
            // 덱 편성 화면도 폴드 실측으로 가운데에 붙는다.
            deckHeader = clampRect(
                safeLeft + h * 0.10f, h * 0.330f,
                safeLeft + h * 0.36f, h * 0.412f
            ),
            // 이벤트 결과 화면의 보상 카드. 우측 패널에 'E.G.O 기프트 ○○ 획득!' 과
            // 빨간 이름판이 같이 뜬다. 1080p 실측: 제목줄 y≈465, 이름판 x 1630~1895 y 528~582.
            eventRewardPlate = clampRect(cx + refW * 0.235f, h * 0.485f, cx + refW * 0.382f, h * 0.542f),
            eventRewardCard = clampRect(cx + refW * 0.065f, h * 0.400f, cx + refW * 0.415f, h * 0.555f),
            // 이벤트 왼쪽 이야기 창의 글. 창은 화면 왼쪽에 붙고 가운데 조금 못 미쳐 끝난다.
            // 2340x1080 실측: 글 x 140~1150, 판정 결과의 'E.G.O 기프트 ○○ 획득!' 줄 y≈515,
            // 이야기 글 y 490~800. 맨 아래 줄까지 들어오게 잡는다.
            eventStory = clampRect(leftAnchor + h * 0.10f, h * 0.42f, cx, h * 0.76f)
        )
    }
}
